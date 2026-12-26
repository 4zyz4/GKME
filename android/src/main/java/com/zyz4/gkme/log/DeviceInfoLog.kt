package com.zyz4.gkme.log

import android.content.Context
import android.os.Build
import com.zyz4.gkme.BuildConfig

/** Logs basic phone and app information as the first entry of each process session. */
fun logDeviceInfo(context: Context) {
    val metrics = context.resources.displayMetrics
    val lines = buildList {
        add("Manufacturer: ${Build.MANUFACTURER}")
        add("Brand: ${Build.BRAND}")
        add("Model: ${Build.MODEL}")
        add("Device: ${Build.DEVICE}")
        add("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        add("ABI: ${Build.SUPPORTED_ABIS.joinToString()}")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add("SoC: ${Build.SOC_MODEL}")
        }
        add("Display: ${metrics.widthPixels}x${metrics.heightPixels} @ ${metrics.densityDpi}dpi")
        add("App: GKME ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
    }
    GkLog.i("GKME_Device", lines.joinToString("\n"))
}
