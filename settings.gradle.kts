pluginManagement {
    repositories {
        if (System.getenv("USE_DEPENDENCY_MIRRORS").equals("true", ignoreCase = true)) {
            maven("https://maven.aliyun.com/repository/google")
            maven("https://maven.aliyun.com/repository/gradle-plugin")
            maven("https://maven.aliyun.com/repository/central")
        }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        if (System.getenv("USE_DEPENDENCY_MIRRORS").equals("true", ignoreCase = true)) {
            maven("https://maven.aliyun.com/repository/google")
            maven("https://maven.aliyun.com/repository/central")
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "Home Android"
include(":app", ":core:model", ":core:network", ":data")
include(":feature:dashboard")
include(":domain")
include(":core:designsystem")
include(":feature:media")
include(":feature:music")
include(":feature:insights")
include(":feature:auth")
include(":feature:settings")
include(":feature:notifications")
