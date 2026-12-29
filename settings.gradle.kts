pluginManagement {
    repositories {
        // 本地离线缓存（存在时优先，方便无外网构建；不存在则走远程）
        val localMaven = file("${System.getenv("HOME") ?: "/home/hatch"}/workspace/tools/local-maven")
        if (localMaven.isDirectory) maven { url = localMaven.toURI() }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        val localMaven = file("${System.getenv("HOME") ?: "/home/hatch"}/workspace/tools/local-maven")
        if (localMaven.isDirectory) maven { url = localMaven.toURI() }
        google()
        mavenCentral()
    }
}
rootProject.name = "fnstream-tv"
include(":app")
