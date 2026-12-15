// Apple's MusicKit for Android SDK (ADR 0017), included only when the build is given
// the folder that holds its two AARs (see settings.gradle.kts). Apple's licence
// forbids republishing the SDK, so it is never in the repo. This module holds no
// code: it hands the AARs, the libraries they need and their manifest and theme
// fixes to the app, whose src/appleMusic code is the only code that calls the SDK.
plugins {
    alias(libs.plugins.android.library)
}

val sdkDir =
    file(
        providers.gradleProperty("appleMusic.sdkDir").orNull?.takeIf { it.isNotBlank() }
            ?: providers.environmentVariable("APPLE_MUSICKIT_SDK_DIR").get(),
    )
val archives = sdkDir.listFiles { file -> file.isFile && file.name.endsWith(".aar") }.orEmpty().sorted()
for (prefix in listOf("MediaPlayback", "MusicKitAuth")) {
    if (archives.count { it.name.startsWith(prefix) } != 1) {
        throw GradleException("$sdkDir must hold exactly one $prefix-*.aar from Apple's MusicKit for Android download")
    }
}

android {
    namespace = "com.ensignenterprises.audio.applemusic"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    defaultConfig {
        minSdk = 29
        consumerProguardFiles("consumer-rules.pro")
    }
}

// The AARs serve the app in this build only; an AAR of this module couldn't hold them.
tasks.configureEach {
    if (name.matches(Regex("bundle(Debug|Release)Aar"))) enabled = false
}

dependencies {
    // The AARs declare no dependencies: their sign-in screens need AppCompat and their
    // player reads its models with Gson.
    api(files(archives))
    api(libs.androidx.appcompat)
    api(libs.gson)
}
