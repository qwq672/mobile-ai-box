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
        versionCode = 6
        versionName = "0.4.2-alpha"
    }

    // 两种分发 flavor：
    //  - lite（默认）：APK ~5MB，proot 工具链已内置，Debian rootfs 首次使用按需下载（90MB）
    //  - offline：把 Debian rootfs 也打进 APK（~95MB），打开即装、免网络
    // Proot 工具链（proot/libtalloc/libandroid-shmem ≈157KB）两种 flavor 都内置在 src/main/assets/sandbox。
    flavorDimensions += "sandbox"
    productFlavors {
        create("lite") {
            dimension = "sandbox"
        }
        create("offline") {
            dimension = "sandbox"
        }
    }

    sourceSets {
        // offline flavor 额外打包 rootfs（约 90MB）：放进 src/offline/assets/sandbox/rootfs.tar.xz
        // 文件不入库（见 .gitignore），用 ./gradlew :app:downloadOfflineRootfs 拉取或手放。
        getByName("offline").assets.srcDir("src/offline/assets")
    }

    // .xz / .deb 本身已压缩，不要再被 aapt 二次压缩（否则 APK 更大、解压更慢）
    androidResources {
        noCompress += listOf("xz", "deb")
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
    implementation("com.aibox:plugin-api:3.0.0")

    // 刻意不引入 LiteRT / LiteRT-LM 等推理 SDK —— 本插件是沙盒能力插件，不是推理后端。
    // UI 用 Android framework View（非 Compose），避免引入 Compose compiler 与宿主版本耦合。
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // 断点续传下载 + CDP WebSocket（对齐宿主 OkHttp 4.12 范式）
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // 解 tar.xz（Debian rootfs）与 ar（Termux proot .deb）
    implementation("org.apache.commons:commons-compress:1.21")
    // commons-compress 的 XZ 解压（XZCompressorInputStream）运行时需要 tukaani xz；
    // 不加会在真机 resolve SingleXZInputStream 失败（v0.4.0 真机 bug）。
    implementation("org.tukaani:xz:1.9")
}

// 拉取 offline flavor 用的 Debian rootfs（~90MB）到 src/offline/assets/sandbox/rootfs.tar.xz。
// 与 SandboxConfig 里 rootfs 的 URL/sha256 必须一致（改源时两处同改）。
tasks.register("downloadOfflineRootfs") {
    val dest = file("src/offline/assets/sandbox/rootfs.tar.xz")
    val url = "https://mirrors.tuna.tsinghua.edu.cn/lxc-images/images/debian/bookworm/arm64/default/20261218_05:24/rootfs.tar.xz"
    val expectSha = "d5fe965b685b9abcb8948395d081260169066c435951cdadd07160cd310ac8b4"
    outputs.upToDateWhen {
        dest.exists() && dest.length() == 94_956_700L
    }
    doLast {
        dest.parentFile.mkdirs()
        if (!dest.exists() || dest.length() != 94_956_700L) {
            logger.lifecycle("Downloading Debian rootfs (~90MB) -> ${dest.absolutePath}")
            val proc = ProcessBuilder(
                "bash", "-c",
                "curl -L -C - --retry 3 -o '${dest.absolutePath}' '$url'"
            ).inheritIO().start()
            val code = proc.waitFor()
            if (code != 0) throw GradleException("curl failed with code $code")
        }
        logger.lifecycle("rootfs ready: ${dest.length()} bytes (expected sha256 $expectSha)")
    }
}
