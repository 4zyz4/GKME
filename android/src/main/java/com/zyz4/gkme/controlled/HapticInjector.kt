package com.zyz4.gkme.controlled

import com.zyz4.gkme.R
import com.zyz4.gkme.i18n.AppStrings
import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import com.zyz4.gkme.log.GkLog as Log
import com.zyz4.gkme.haptic.HapticArbiter
import com.zyz4.gkme.haptic.HapticSource
import com.zyz4.gkme.haptic.PwleEncoder
import com.zyz4.gkme.haptic.RichTapEngine
import com.zyz4.gkme.haptic.RichTapFrequency
import com.zyz4.gkme.haptic.RichTapHe
import com.zyz4.gkme.haptic.RichTapPrebaked

/**
 * App 侧对 HD 震动（RichTap 隐藏 API / Android 16+ PWLE）的封装。
 *
 * 直接在 app 进程内实例化 [RemoteHapticService] 驱动 RichTap；Android 16+ 且
 * RichTap 不可用时，由同一个 service 自动回退到原生 PWLE 包络震动（type 4）。
 * 调用方是前台 app 的 uid，不会被系统的“后台震动”策略丢弃，也不再依赖 Shizuku 授权。
 * 只有本机支持其中一种 backend 时 [isHapticReady] 才为 true；否则调用方应回退到普通
 * Vibrator 通路。
 */
// 进程级单例，service 持有 Application Context，生命周期与进程一致。
@SuppressLint("StaticFieldLeak")
object HapticInjector {

    private const val TAG = "GKME_HapticInjector"

    /**
     * 连续效果的单次时长。
     *
     * 实测本机 DynamicEffect 单次时长上限约 5000ms；另外厂商 HAL 的循环重播（loop=-1）
     * 在每圈衔接处有约 200ms 断点，而连续重投递新的 effect 可无缝衔接。因此这里用一段
     * 较短效果 + PhoneHdHaptics 定时重投递的方式实现持续震动。
     *
     * 取 5000ms（单事件上限）：稳定连续振动不要每 700ms 靠 stop+start 刷新一次，否则
     * 每次重投递都会让 LRA 重新起振造成可感知的断续；重投递由 PhoneHdHaptics.REFRESH_NS
     * 联动保持在其内（稳定态约 4s 才刷新一次）。
     */
    internal const val CONTINUOUS_DURATION_MS = 5_000

    @Volatile
    var service: RemoteHapticService? = null
        private set

    /** 本机是否支持 RichTap 隐藏 API。 */
    @Volatile
    var available: Boolean = false
        private set

    /** RichTap core 版本号。 */
    @Volatile
    var version: String = ""
        private set

    /** 当前 backend 类型（对齐 SDK `PlayerType`）：0 无、1 TencentPerformer、2 RichTapPerformer、4 PWLE。 */
    @Volatile
    var playerType: Int = 0
        private set

    /** 当前 backend 是否为 Android 16+ 原生 PWLE（type 4）。 */
    @Volatile
    var envelopePwle: Boolean = false
        private set

    /** PWLE 设备频率/控制点约束；非 PWLE 为 null。 */
    @Volatile
    var pwleLimits: PwleEncoder.Limits? = null
        private set

    /** 是否支持 type 2 的实时调参（`createHapticParameter`）。 */
    @Volatile
    var realtimeAdjust: Boolean = false
        private set

    /**
     * 是否走原生 HE2.0 raw（type 2 且 core ≥ 24）。
     *
     * 为 true 时 PCM 编码器会用 16 点曲线和 HE2.0 JSON；否则保持 HE1.0/4 点。
     */
    @Volatile
    var nativeHe20: Boolean = false
        private set

    /** HE2.0 `Index` 左右交换开关；无 UI，默认 false。 */
    @Volatile
    var swapVibrationIndex: Boolean = false
        set(value) {
            field = value
            service?.swapVibrationIndex = value
        }

    @Volatile
    private var initialized = false

    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        RichTapPrebaked.load(context)

        // 在 app 进程内直接驱动 RichTap：调用方是前台 app 的 uid，不会被系统的
        //“后台震动”策略（ignored_background）丢弃。需要 manifest 声明 richtap-api 共享库。
        val local = try {
            RemoteHapticService(context.applicationContext)
        } catch (t: Throwable) {
            Log.w(TAG, "In-process RichTap initialization error", t)
            null
        }
        if (local != null && local.available) {
            service = local
            local.swapVibrationIndex = swapVibrationIndex
            refreshCapabilities(local)
            Log.i(TAG, "Using in-app HD: playerType=$playerType version=$version")
        }
        initialized = true
    }

    private fun refreshCapabilities(svc: RemoteHapticService) {
        available = try {
            svc.available
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to query available", t)
            false
        }
        version = try {
            svc.version ?: ""
        } catch (_: Throwable) {
            ""
        }
        // 这些能力查询在不同机型/核心版本上可能不可用，逐个兜底。
        playerType = try {
            svc.playerType
        } catch (_: Throwable) {
            0
        }
        realtimeAdjust = try {
            svc.supportsRealtimeAdjustment()
        } catch (_: Throwable) {
            false
        }
        nativeHe20 = try {
            svc.supportsNativeHe20()
        } catch (_: Throwable) {
            false
        }
        envelopePwle = try {
            svc.supportsEnvelopeEffects()
        } catch (_: Throwable) {
            false
        }
        pwleLimits = try {
            svc.envelopeLimits()
        } catch (_: Throwable) {
            null
        }
    }

    /** 是否可下发 HD 效果。 */
    fun isHapticReady(): Boolean = service != null && available

    // ── 效果所有权 / 优先级仲裁 ──
    // 四条通路（自适应扳机 > 音频到震动 > 游戏震动 > 按钮震动）共用同一个 HapticPlayer。
    // 由本对象集中仲裁：同一时刻只有一个来源驱动；高优先级可抢占低优先级，低优先级在更高
    // 来源播放期间不能 start（调用方据此静默而不回退系统震动）。这同时保证一方 stop() 不会
    // 误杀另一方正在播放的效果。

    private val arbiter = HapticArbiter()

    /** 当前是否允许 [source] 驱动 HD：空闲，或优先级不低于当前来源（同级可刷新）。 */
    fun canPlay(source: HapticSource): Boolean = arbiter.canPlay(source)

    /** 抢占当前来源：空闲或优先级不低于当前时成功，并成为当前来源。 */
    fun acquire(source: HapticSource): Boolean = arbiter.acquire(source)

    /** 当前来源；空闲为 null。 */
    fun owner(): HapticSource? = arbiter.current()

    /** 仅当 [source] 为当前来源时清除所有权（不停止正在播放的效果）。 */
    fun release(source: HapticSource) = arbiter.release(source)

    /** 下发一段 HE 1.0 效果。 */
    fun startPattern(json: String, loop: Int, interval: Int, amplitude: Int, freq: Int, source: HapticSource): Boolean {
        val svc = service ?: return false
        if (!available) return false
        if (!acquire(source)) return false
        val ok = try {
            svc.startPattern(json, loop, interval, amplitude, freq)
        } catch (t: Throwable) {
            Log.w(TAG, "startPattern failed", t)
            false
        }
        if (!ok) release(source)
        return ok
    }

    /**
     * 下发一段**使用自身参数**的 HE 1.0 效果（多事件分块，每个事件自带 Frequency 与
     * 4 点 Curve）。用无参 `start()`，不传全局 amplitude/freq，避免覆盖事件参数。
     *
     * 兼容：若本机 RichTap 实现没有 `startEffect` 通路，回退到 [startPattern]，至少能出声。
     */
    fun startEffect(json: String, source: HapticSource): Boolean {
        val svc = service ?: return false
        if (!available) return false
        if (!acquire(source)) return false
        val ok = try {
            svc.startEffect(json)
        } catch (t: Throwable) {
            Log.w(TAG, "startEffect failed; falling back to startPattern", t)
            false
        }
        val started = if (ok) {
            true
        } else {
            try {
                svc.startPattern(json, 1, 0, 255, RichTapFrequency.HE_AT_RESONANCE)
            } catch (t: Throwable) {
                Log.w(TAG, "startPattern fallback failed", t)
                false
            }
        }
        if (!started) release(source)
        return started
    }

    /**
     * 直接下发一组 PWLE 控制点（PCM2PWLE / HE→PWLE 的输出）。
     * 仅当当前 backend 是 type 4 时可用；失败时调用方应回退普通震动。
     */
    fun startEnvelope(
        points: List<PwleEncoder.ControlPoint>,
        source: HapticSource,
        loop: Int = 1,
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return false
        val svc = service ?: return false
        if (!available || !envelopePwle) return false
        if (!acquire(source)) return false
        val ok = try {
            svc.startEnvelope(points, loop)
        } catch (t: Throwable) {
            Log.w(TAG, "startEnvelope failed", t)
            false
        }
        if (!ok) release(source)
        return ok
    }

    /**
     * type 2 专用：实时调整当前效果的全局强度/频率（`createHapticParameter`），无需 stop+start。
     * [amplitude] 0-255 会换算成引擎的 0-100 强度。仅当 [realtimeAdjust] 为 true 时有效。
     */
    fun updateParameter(amplitude: Int, frequency: Int, source: HapticSource? = null): Boolean {
        val svc = service ?: return false
        if (!available || !realtimeAdjust) return false
        // 防止被更高优先级来源抢占后，旧来源的 tick 用同一个 sender group 改到新效果。
        if (source != null && arbiter.current() !== source) return false
        val intensity = (amplitude.coerceIn(0, 255) * 100 / 255)
        return try {
            svc.updateParameter(intensity, frequency.coerceIn(0, 100))
        } catch (t: Throwable) {
            Log.w(TAG, "updateParameter failed", t)
            false
        }
    }

    /** 播放持续震动（游戏 rumble / 自适应扳机 / 音圈）。[amplitude] 0-255，[frequency] 0-100。
     *  [compensate] 为 true 时对幅度做幅度-频率补偿；游戏大小马达启发式通路传 false，直接透传强度。
     *  单次只投递一段效果，持续由 PhoneHdHaptics 定时重投递实现（见 continuous duration 注释）。 */
    fun startContinuous(
        amplitude: Int,
        frequency: Int,
        source: HapticSource,
        compensate: Boolean = true,
    ): Boolean {
        val amp = if (compensate && !envelopePwle) {
            RichTapEngine.compensate255(amplitude, frequency)
        } else {
            amplitude.coerceIn(0, 255)
        }
        return startPattern(
            RichTapHe.continuous(frequency, CONTINUOUS_DURATION_MS),
            // 单次播放；不要用 loop=-1（HAL 循环衔接有 ~200ms 断点）。
            1, 0, amp, frequency.coerceIn(0, 100), source,
        )
    }

    /** 播放短促点击（按键反馈）。[strength] 按频率做幅度-频率补偿后写入事件强度。
     *  PWLE 的振幅是线性输出强度，不做 RichTap 的机型相关补偿。 */
    fun playClick(strength: Int, frequency: Int, source: HapticSource): Boolean {
        val s = if (envelopePwle) strength.coerceIn(0, 255)
        else RichTapEngine.compensate255(strength, frequency)
        return startPattern(
            RichTapHe.click(s, frequency),
            1, 0, 255, frequency.coerceIn(0, 100), source,
        )
    }

    /** 无条件停止当前效果（用户关闭 HD / 硬停止）。 */
    fun stop() {
        try {
            service?.stop()
        } catch (_: Throwable) {
        }
        arbiter.clear()
    }

    /**
     * 仅当当前来源为 [source] 时停止；否则不动，避免误杀别的来源正在播放的效果。
     * @return 是否实际停止。
     */
    fun stopOwnedBy(source: HapticSource): Boolean {
        if (arbiter.current() !== source) return false
        stop()
        return true
    }

    fun statusText(): String {
        if (!available) return AppStrings.get(R.string.i18n_this_device_does_not_support_hd_vibratio)
        val type = when (playerType) {
            4 -> "type4 PWLE"
            2 -> "type2 RichTap"
            1 -> "type1 Tencent"
            else -> "type?"
        }
        return AppStrings.get(R.string.i18n_hd_ready_0, type)
    }

    fun destroy() {
        service = null
        available = false
        playerType = 0
        realtimeAdjust = false
        nativeHe20 = false
        envelopePwle = false
        pwleLimits = null
        initialized = false
    }
}
