// Top-level build file. Plugin versions are declared here (apply false),
// the :app module applies them in its own build.gradle.kts.
//
// linux-plugin 不引用 LiteRT-LM（纯沙盒工具插件），与 plugin-api 3.0.0 及宿主工程
// 统一使用 Kotlin 2.0.20 + AGP 8.5.2，保证 AIDL 契约元数据一致且支持离线构建。
plugins {
    id("com.android.application") version "8.5.2" apply false
    id("org.jetbrains.kotlin.android") version "2.0.20" apply false
}
