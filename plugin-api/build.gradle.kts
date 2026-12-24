plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    // 共享机制：把 AIDL 生成类 + 公共常量打成 AAR 发布，供独立插件工程坐标依赖，
    // 取代「字节级复制 AIDL」。详见 AIBox_迷你Linux沙盒与人机协作技术决策_2026-12-18.md §7.1。
    id("maven-publish")
}

android {
    namespace = "com.aibox.plugin.api"
    compileSdk = 34

    defaultConfig {
        minSdk = 26
    }

    buildFeatures {
        aidl = true
    }

    // 发布单一 release variant 给 maven-publish（AGP 要求）
    publishing {
        singleVariant("release") {
            withSourcesJar()
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
}

// 共享机制的发布配置：本地验证走 mavenLocal；CI 跨 job 应改用 GitHub Packages / artifact。
// 版本随 PluginApi.VERSION（AIDL 契约版本）走，插件依赖同一版本即共享同一套契约。
afterEvaluate {
    publishing {
        publications {
            create<MavenPublication>("pluginApi") {
                groupId = "com.aibox"
                artifactId = "plugin-api"
                version = "3.0.0"
                from(components["release"])
                pom {
                    name.set("AIBox Plugin API")
                    description.set("AIBox 插件通用 AIDL 契约 + 共享常量（AIDL 生成类 + PluginConstants）")
                }
            }
        }
        repositories {
            mavenLocal()
        }
    }
}
