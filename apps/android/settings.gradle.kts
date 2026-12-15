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

rootProject.name = "enzign-audio"
include(":app")

// Apple Music on Android (ADR 0017) needs Apple's MusicKit for Android SDK, which only
// the publisher can download and may not republish. The module that carries it exists
// only in builds given the folder holding its two AARs.
val musicKitSdk =
    providers.gradleProperty("appleMusic.sdkDir").orNull?.takeIf { it.isNotBlank() }
        ?: providers.environmentVariable("APPLE_MUSICKIT_SDK_DIR").orNull?.takeIf { it.isNotBlank() }
if (musicKitSdk != null) include(":applemusic")
