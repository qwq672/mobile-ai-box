pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // 共享机制：plugin-api AAR（AIDL 生成类 + 公共常量）从本地 maven 坐标依赖，
        // 取代字节级复制 AIDL。构建前需先在宿主工程执行 :plugin-api:publishToMavenLocal。
        // CI 跨 job 应改用 GitHub Packages / artifact 上传下载（mavenLocal 不跨 job）。
        mavenLocal()
    }
}
rootProject.name = "AIBoxLinuxPlugin"
include(":app")
