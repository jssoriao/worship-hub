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

rootProject.name = "worship-hub-android"

// api: the client generated from contracts/openapi.json. music: chords, charts and the analysis sheet (plain Kotlin,
// no Android). audio: the player's mix rules and mixer (plain Kotlin). kit: the API as the app uses it, saved answers, stem storage (plain Kotlin). app: the Android app.
include(":api", ":music", ":audio", ":kit", ":app")
