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

rootProject.name = "GptOverlayBar"
include(":app")
include(":core-overlay")
include(":core-data")
include(":core-capture")
include(":core-gateway")
include(":core-debug")
