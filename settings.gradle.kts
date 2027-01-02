pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "drivebeam"

include(":core-protocol")
include(":android-transport")
include(":display-common")
include(":shizuku-display")
include(":ui-dashboard")
include(":ui-car-launcher")
include(":app")
