plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.aibox.linux"
    compileSdk = 35

    defaultConfig {
        // 独立 APK 包名，与宿主 com.aibox、LiteRT com.aibox.litert.backend 区分。
        // 注意：当前包名不在宿主 AndroidManifest <queries> 白名单内 —— 这正是
        // 「宿主零预留」实验要验证的卡点之一（Android 11+ 包可见性）。
        applicationId = "com.aibox.linux.terminal"
        minSdk = 28
        targetSdk = 35
        versionCode = 3
        versionName = "0.3.0-alpha"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // 用 debug 签名给 release 构建（侧载测试用）：debuggable=false 才能过 release 宿主的
            // PluginSecurityInspector（"release 宿主拒绝 debuggable 插件"），签名有效即可安装。
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
            freeCompilerArgs.addAll(
                "-Xskip-prerelease-check",
                "-Xsuppress-warning:OPT_IN_USAGE",
                "-Xsuppress-warning:UNSUPPORTED_FEATURE"
            )
        }
    }

    buildFeatures {
        // 不再复制 AIDL：契约由 plugin-api AAR 提供（含 AIDL 生成类）。
        // aidl 关闭也让本插件构建更快、无契约漂移风险。
        aidl = false
        buildConfig = true
    }
}

dependencies {
    // 共享机制核心：坐标依赖宿主发布的 plugin-api AAR，一次发布、所有插件共享
    // AIDL 契约 + PluginConstants，取代各工程字节级复制（历史上已漂移）。
    implementation("com.aibox:plugin-api:2.0.0")

    // 刻意不引入 LiteRT / LiteRT-LM 等推理 SDK —— 本插件是沙盒能力插件，不是推理后端。
    // UI 用 Android framework View（非 Compose），避免引入 Compose compiler 与宿主版本耦合。
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // 断点续传下载 + CDP WebSocket（对齐宿主 OkHttp 4.12 范式）
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // 解 tar.xz（Debian rootfs）与 ar（Termux proot .deb）
    implementation("org.apache.commons:commons-compress:1.21")
}
