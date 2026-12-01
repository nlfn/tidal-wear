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
        // TrueTime, used internally by the TIDAL Player SDK
        maven { url = uri("https://jitpack.io") }
    }
}
rootProject.name = "tidal-wear"
include(":app")
