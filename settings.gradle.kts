// Shared build settings; regenerate rather than hand-edit.
pluginManagement {
    repositories {
        google()
        mavenCentral()
        google()
        mavenCentral()
        maven("https://jitpack.io")
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}

rootProject.name = "GitRehub"
include(":app")
