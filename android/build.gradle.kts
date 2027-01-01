import java.util.Properties

plugins {
    id("com.android.application")
    id("com.google.protobuf")
    id("com.google.devtools.ksp")
    id("com.google.dagger.hilt.android")
}

// 本地签名配置（local.properties 已被 .gitignore 忽略，不会入库）。
// 配置齐全时，debug 变体复用 release 密钥签名，便于覆盖安装正式版。
val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.isFile) {
        file.reader(Charsets.UTF_8).use { load(it) }
    }
}

fun localProperty(key: String): String? =
    localProperties.getProperty(key)?.trim()?.takeIf { it.isNotEmpty() }

// 版本号基准值，发版时改这里。
val baseVersionCode = 41301
val baseVersionName = "4.13.1"

// 版本号覆盖：夜间构建等非发版场景用，例如
//   ./gradlew -Pgkme.versionName=4.13.1-nightly.20261122 -Pgkme.versionCode=41301 assembleRelease
// 未传属性时保持基准值，本地普通构建行为不变。
val versionCodeOverride: Int? = providers.gradleProperty("gkme.versionCode")
    .orNull?.trim()?.takeIf { it.isNotEmpty() }
    ?.let { value ->
        val parsed = value.toIntOrNull()
        require(parsed != null && parsed > 0) { "gradle property gkme.versionCode 必须是正整数，当前为：$value" }
        parsed
    }

val versionNameOverride: String? = providers.gradleProperty("gkme.versionName")
    .orNull?.trim()?.takeIf { it.isNotEmpty() }

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

android {
    namespace = "com.zyz4.gkme"
    //noinspection GradleDependency
    compileSdk = 37

    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "com.zyz4.gkme"
        minSdk = 26
        //noinspection OldTargetApi
        targetSdk = 36
        versionCode = versionCodeOverride ?: baseVersionCode
        versionName = versionNameOverride ?: baseVersionName

        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
        }

        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=c++_shared"
            }
        }
    }

    buildFeatures {
        buildConfig = true
        prefab = true
        aidl = true
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            // 使用 Android SDK 官方仓库可下载的 CMake 版本，保证 CI 可复现
            version = "4.1.2"
        }
    }

    splits {
        abi {
            isEnable = false
        }
    }

    signingConfigs {
        val storePath = localProperty("GKME_RELEASE_STORE_FILE")
        if (storePath != null && rootProject.file(storePath).isFile) {
            create("releaseSigned") {
                storeFile = rootProject.file(storePath)
                storePassword = localProperty("GKME_RELEASE_STORE_PASSWORD")
                keyAlias = localProperty("GKME_RELEASE_KEY_ALIAS")
                keyPassword = localProperty("GKME_RELEASE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            // 与正式版同签名，可直接覆盖安装并保留应用数据 / Shizuku 授权。
            signingConfigs.findByName("releaseSigned")?.let { signingConfig = it }
        }
        release {
            // 存在可用密钥时（本地 local.properties 或 CI 注入）产出可直接安装的签名 APK；
            // 否则保持 unsigned，仅用于构建验证。
            signingConfigs.findByName("releaseSigned")?.let { signingConfig = it }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    androidResources {
        // android/src/main/assets/web 是 GKME-Web 子模块，仓库里的文档、截图
        // 和 .git 元数据不应打进 APK；显式带上 AAPT 默认忽略规则，避免只保留
        // 自定义条目时丢失对点文件/版本控制目录的过滤。
        ignoreAssetsPatterns += listOf(
            "!.svn", "!.git", "!.ds_store", "!*.scc", ".*", "<dir>_*",
            "!CVS", "!thumbs.db", "!picasa.ini", "!*~",
            "!README.md", "!README.zh-CN.md", "!LICENSE", "!screenshots"
        )
    }

    packaging {
        resources {
            // BouncyCastle 1.87 起 bcprov/bcutil/bcpkix 三个 jar 都内嵌 META-INF/LICENSE.md，
            // 合并 APK 时会冲突；保留一份即可。
            pickFirsts += "META-INF/LICENSE.md"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        // Gradle wrapper 版本跟随 CI/Android SDK，升级需单独验证，不作为 lint 告警。
        disable += "AndroidGradlePluginVersion"
    }
}

dependencies {
    // SDL3 输入专用构建：仅启用 Events / Gamepad / Haptic / HIDAPI / Sensor，
    // 以及用于 Android 触控、键鼠事件桥接的 Video 核心。
    implementation(files("libs/SDL3-3.4.22-input.aar"))

    implementation("androidx.activity:activity-ktx:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.1")

    //noinspection NewerVersionAvailable
    implementation("com.google.dagger:hilt-android:2.60.1")
    //noinspection NewerVersionAvailable
    ksp("com.google.dagger:hilt-android-compiler:2.60.1")

    //noinspection NewerVersionAvailable
    implementation("com.google.protobuf:protobuf-javalite:4.36.2")

    // 被控端：通过 Shizuku 在 shell/root 进程创建 uinput 虚拟手柄。
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    implementation("androidx.datastore:datastore-preferences:1.3.0")
    implementation("com.google.code.gson:gson:2.15.0")

    // 被控端网页手柄的 HTTPS：运行时为当前局域网地址生成自签名证书（对齐电脑端
    // SelfSignedCertificate.cs）。仅用到证书构造与编解码，不注册 BC Provider。
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.87")

    // 绕过隐藏 API 限制，访问系统 Bluetooth HID Host profile 直连 DualSense
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.2")

    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.constraintlayout:constraintlayout:2.2.2")

    testImplementation("junit:junit:4.13.2")
    // Android 的 org.json 在 JVM 单测里是 stub；用真实实现测试 HE 解析/序列化。
    //noinspection NewerVersionAvailable
    testImplementation("org.json:json:20260814")
}

protobuf {
    protoc {
        artifact = "com.google.protobuf:protoc:4.36.2"
    }
    generateProtoTasks {
        all().forEach { task ->
            task.builtins {
                create("java") {
                    option("lite")
                }
            }
        }
    }
}
