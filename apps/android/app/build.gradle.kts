import org.jlleitschuh.gradle.ktlint.tasks.BaseKtLintCheckTask
import java.net.URI
import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.detekt)
    alias(libs.plugins.ktlint)
}

fun env(name: String): String? = providers.environmentVariable(name).orNull?.takeIf { it.isNotBlank() }

// Release signing reads the upload key from the environment, so anyone can
// build the repo without the owner's keystore. With none of these set, release
// builds are unsigned. With only some set, the build fails.
val signingEnvNames = listOf("ANDROID_KEYSTORE_PATH", "ANDROID_KEYSTORE_PASSWORD", "ANDROID_KEY_ALIAS", "ANDROID_KEY_PASSWORD")
val signingEnv = signingEnvNames.associateWith { env(it) }
val releaseSigning: Map<String, String>? =
    if (signingEnv.values.all { it == null }) {
        null
    } else {
        signingEnv.mapValues { (name, value) ->
            value ?: throw GradleException("$name is missing: set all of $signingEnvNames, or none for an unsigned build")
        }
    }

// Spotify sign-in (ADR 0017) needs the publisher's client ID and the redirect URI
// registered with it. Both come from a Gradle property or the environment, never
// the repo. With neither set, the app builds without Spotify.
fun setting(
    property: String,
    envName: String,
): String? = providers.gradleProperty(property).orNull?.takeIf { it.isNotBlank() } ?: env(envName)

// The redirect defaults to the one URI the publisher registers for both apps; set
// SPOTIFY_REDIRECT_URI only to use another, such as an https App Link.
val spotifyClientId = setting("spotify.clientId", "SPOTIFY_CLIENT_ID")
val spotifyRedirect =
    setting("spotify.redirectUri", "SPOTIFY_REDIRECT_URI")
        ?: spotifyClientId?.let { "com.ensignenterprises.audio://spotify/callback" }
if (spotifyClientId == null && spotifyRedirect != null) {
    throw GradleException("SPOTIFY_REDIRECT_URI is set without SPOTIFY_CLIENT_ID: set the client ID too, or neither")
}
if (spotifyClientId != null && !spotifyClientId.matches(Regex("[0-9a-f]{32}"))) {
    throw GradleException("SPOTIFY_CLIENT_ID must be the 32-character client ID from the Spotify dashboard")
}
val spotifyRedirectUri =
    spotifyRedirect?.let { URI(it) }?.also {
        val custom = it.scheme != null && it.scheme.contains('.') && it.scheme == it.scheme.lowercase()
        if ((it.scheme != "https" && !custom) ||
            it.host.isNullOrEmpty() ||
            it.path.isNullOrEmpty() ||
            it.query != null ||
            it.fragment != null ||
            it.userInfo != null ||
            it.port != -1
        ) {
            throw GradleException(
                "SPOTIFY_REDIRECT_URI must be https://host/path or a reverse-domain scheme such as " +
                    "com.example.app://host/path, with no query, fragment or port",
            )
        }
    }
val spotifySources = if (spotifyRedirectUri != null) "src/spotify/kotlin" else "src/withoutSpotify/kotlin"

// Apple Music (ADR 0017) needs Apple's MusicKit for Android SDK, which settings.gradle.kts
// includes as :applemusic when given its folder, and a MusicKit developer token: a JWT the
// release workflow signs with the publisher's MusicKit key. The key itself never reaches
// the build. With neither, the app builds without Apple Music.
val musicKitSdk = rootProject.findProject(":applemusic") != null
val appleMusicToken = setting("appleMusic.developerToken", "APPLE_MUSIC_DEVELOPER_TOKEN")
if (musicKitSdk != (appleMusicToken != null)) {
    throw GradleException(
        "Set both APPLE_MUSICKIT_SDK_DIR and APPLE_MUSIC_DEVELOPER_TOKEN, or neither to build without Apple Music",
    )
}
if (appleMusicToken != null && !appleMusicToken.matches(Regex("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+"))) {
    throw GradleException("APPLE_MUSIC_DEVELOPER_TOKEN must be a signed MusicKit developer token (a JWT)")
}
val appleMusicSources = if (musicKitSdk) "src/appleMusic" else "src/withoutAppleMusic"

// Enforce the release decision even if a Gradle property overrides an environment value.
if (env("MOBILE_CHANNEL") != null) {
    check(env("MOBILE_CHANNEL") != "production" || spotifyClientId == null) { "Spotify has no public approval" }
    check(spotifyClientId == env("SPOTIFY_CLIENT_ID")) { "Unexpected Spotify client" }
    check(setting("spotify.redirectUri", "SPOTIFY_REDIRECT_URI") == env("SPOTIFY_REDIRECT_URI")) { "Unexpected Spotify redirect" }
    check(musicKitSdk == (env("APPLE_MUSIC_ENABLED") == "YES")) { "Unexpected MusicKit configuration" }
    check(setting("appleMusic.sdkDir", "APPLE_MUSICKIT_SDK_DIR") == env("APPLE_MUSICKIT_SDK_DIR")) { "Unexpected MusicKit SDK" }
    check(appleMusicToken == env("APPLE_MUSIC_DEVELOPER_TOKEN")) { "Unexpected MusicKit token source" }
}

// The App Remote SDK isn't published to Maven, so the build fetches Spotify's
// release and checks it against a pinned SHA-256 before compiling against it.
val spotifyAppRemoteUrl =
    "https://github.com/spotify/android-sdk/releases/download/v0.8.0-appremote_v2.1.0-auth/" +
        "spotify-app-remote-release-0.8.0.aar"
val spotifyAppRemoteSha256 = "b5a6dd880eaf01f63a871cba9ef7af77c341f8a94ffc8fdf2e9021f9a9d4c198"
val spotifyAppRemote =
    tasks.register("downloadSpotifyAppRemote") {
        val target = layout.buildDirectory.file("spotify/spotify-app-remote-release-0.8.0.aar")
        val url = spotifyAppRemoteUrl
        val expected = spotifyAppRemoteSha256
        inputs.property("url", url)
        inputs.property("sha256", expected)
        outputs.file(target)
        doLast {
            val bytes = URI(url).toURL().openStream().use { it.readBytes() }
            val actual =
                MessageDigest
                    .getInstance("SHA-256")
                    .digest(bytes)
                    .joinToString("") { "%02x".format(it) }
            if (actual != expected) throw GradleException("Spotify App Remote checksum mismatch: $actual")
            target.get().asFile.apply {
                parentFile.mkdirs()
                writeBytes(bytes)
            }
        }
    }

val sharedKotlin = rootProject.file("../../shared/kotlin/src/main/kotlin")
val licenseAssets = layout.buildDirectory.dir("generated/licenses")

android {
    namespace = "com.ensignenterprises.audio"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "com.ensignenterprises.audio"
        minSdk = 29
        targetSdk = 37
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // The release workflow sets these; local builds use the defaults.
        versionCode = env("ANDROID_VERSION_CODE")?.toInt() ?: 1
        versionName = env("ANDROID_VERSION_NAME") ?: "0.2.0"
        buildConfigField("String", "SPOTIFY_CLIENT_ID", "\"${spotifyClientId.orEmpty()}\"")
        buildConfigField("String", "SPOTIFY_REDIRECT_URI", "\"${spotifyRedirect.orEmpty()}\"")
        buildConfigField("String", "APPLE_MUSIC_DEVELOPER_TOKEN", "\"${appleMusicToken.orEmpty()}\"")
        // An unconfigured build disables the redirect receiver, so it claims no links.
        manifestPlaceholders +=
            mapOf(
                "spotifyRedirectEnabled" to (spotifyRedirectUri != null).toString(),
                "spotifyRedirectScheme" to (spotifyRedirectUri?.scheme ?: "com.ensignenterprises.audio.unconfigured"),
                "spotifyRedirectHost" to (spotifyRedirectUri?.host ?: "spotify"),
                "spotifyRedirectPath" to (spotifyRedirectUri?.path ?: "/callback"),
            )
    }

    if (releaseSigning != null) {
        signingConfigs {
            create("release") {
                storeFile = file(releaseSigning.getValue("ANDROID_KEYSTORE_PATH"))
                storePassword = releaseSigning.getValue("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = releaseSigning.getValue("ANDROID_KEY_ALIAS")
                keyPassword = releaseSigning.getValue("ANDROID_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // R8 shrinks and obfuscates the store build; keep rules live in proguard-rules.pro.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (releaseSigning != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources.noCompress.add("onnx")

    sourceSets.named("main") {
        assets.directories.add(rootProject.file("../../out/kokoro/resources").absolutePath)
        assets.directories.add(licenseAssets.get().asFile.absolutePath)
        jniLibs.directories.add(rootProject.file("../../out/kokoro/ort-native/android-jni").absolutePath)
        kotlin.directories.add("src/generated/kotlin")
        kotlin.directories.add(sharedKotlin.absolutePath)
        kotlin.directories.add(spotifySources)
        kotlin.directories.add("$appleMusicSources/kotlin")
        if (musicKitSdk) java.directories.add("$appleMusicSources/java")
    }

    sourceSets.named("test") {
        kotlin.directories.add(rootProject.file("../../shared/kotlin/src/test/kotlin").absolutePath)
    }

    sourceSets.named("androidTest") {
        assets.directories.add(rootProject.file("../../out/fixtures").absolutePath)
    }
}

// Keep the moved Android sources under detekt. The original shared
// household and pairing files already contained findings outside this batch.
val sharedDetektSources =
    fileTree(sharedKotlin) {
        include("**/*.kt")
        exclude("**/household/**", "**/pairing/CredentialStore.kt", "**/pairing/PairingRepository.kt")
    }

detekt {
    buildUponDefaultConfig = true
    config.setFrom(rootProject.file("config/detekt/detekt.yml"))
    source.setFrom(
        "src/main/kotlin",
        sharedDetektSources,
        spotifySources,
        "$appleMusicSources/kotlin",
        "src/test/kotlin",
        "src/androidTest/kotlin",
    )
}

ktlint {
    filter {
        exclude { it.file.toPath().startsWith(project.file("src/generated").toPath()) }
    }
}

// Include the shared source root in the Android lint tasks.
tasks.withType<BaseKtLintCheckTask>().configureEach {
    if (name == "runKtlintCheckOverMainSourceSet" || name == "runKtlintFormatOverMainSourceSet") {
        source(fileTree(sharedKotlin) { include("**/*.kt") })
    }
}

// The apps' Go code built for Android with gomobile: the tailcat bridge
// (transport/, ADR 0015) and the on-device library engine (server/, ADR 0020).
// Needs Go from mise.toml; the NDK comes from the SDK Gradle uses.
val repoRoot = rootProject.file("../..")
val transportAar = layout.buildDirectory.file("transport/transport.aar")
val buildTransport by tasks.registering(Exec::class) {
    description = "Builds the tailcat bridge and library engine AAR with gomobile"
    inputs.files(
        fileTree(repoRoot.resolve("server")) {
            include("**/*.go", "**/*.sql", "go.mod", "go.sum")
            exclude("**/*_test.go", "cmd/**")
        },
        fileTree(repoRoot.resolve("transport")) { include("**/*.go", "go.mod", "go.sum") },
        repoRoot.resolve("tools/build-transport.sh"),
    )
    outputs.file(transportAar)
    workingDir = repoRoot
    val sdk = androidComponents.sdkComponents.sdkDirectory
    doFirst { environment("ANDROID_HOME", sdk.get().asFile.absolutePath) }
    commandLine("bash", "tools/build-transport.sh", transportAar.get().asFile.absolutePath)
}

val kokoroTools = fileTree(repoRoot.resolve("tools")) { include("*kokoro*") }
val ortJava = repoRoot.resolve("out/kokoro/runtime/onnxruntime-android.jar")
val prepareOrt by tasks.registering(Exec::class) {
    workingDir = repoRoot
    commandLine("python3", "tools/prepare-kokoro.py", "android")
    inputs.files(kokoroTools)
    outputs.file(ortJava)
}

val prepareOrtNative =
    tasks.register<Exec>("prepareOrtNative") {
        workingDir = repoRoot
        val sdk = androidComponents.sdkComponents.sdkDirectory
        doFirst { environment("ANDROID_HOME", sdk.get().asFile.absolutePath) }
        commandLine("python3", "tools/build-kokoro-ort.py", "android")
        inputs.files(kokoroTools)
        outputs.dir(repoRoot.resolve("out/kokoro/ort-native/android-jni"))
    }

val prepareKokoro by tasks.registering(Exec::class) {
    workingDir = repoRoot
    commandLine("python3", "tools/prepare-kokoro.py", "assets")
    inputs.files(kokoroTools, repoRoot.resolve("LICENSE"))
    outputs.dir(repoRoot.resolve("out/kokoro/resources"))
}

// The texts behind More > Open-source licenses.
val prepareLicenses by tasks.registering(Sync::class) {
    from(repoRoot.resolve("LICENSE"), repoRoot.resolve("NOTICE"), repoRoot.resolve("shared/licenses/go-modules.txt"))
    into(licenseAssets.map { it.dir("licenses") })
}

// Merging and lint (including release lint-vital model tasks) read the generated
// asset and JNI folders, so each of them must run after the tasks that write them.
val kokoroConsumers = Regex("merge\\w*(Assets|JniLibFolders)|\\w*[Ll]int\\w*")
tasks.matching { it.name.matches(kokoroConsumers) }.configureEach {
    dependsOn(prepareKokoro, prepareOrtNative, prepareLicenses)
}

tasks.withType<Test>().configureEach {
    val mediaFixture = rootProject.file("../../out/fixtures/tagged.wav")
    val kokoroFixture = repoRoot.resolve("tests/fixtures/kokoro-pronunciation.tsv")
    inputs.files(mediaFixture, kokoroFixture, repoRoot.resolve("tools/kokoro-english.tsv"))
    systemProperty("enzign.fixture.kokoro", kokoroFixture.absolutePath)
    systemProperty("enzign.fixture.wav", mediaFixture.absolutePath)
}

dependencies {
    implementation(files(transportAar).builtBy(buildTransport))
    implementation(files(ortJava).builtBy(prepareOrt))
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.icons)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.datasource.okhttp)
    implementation(libs.retrofit)
    implementation("org.jsoup:jsoup:1.22.1")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    implementation(libs.retrofit.moshi)
    implementation(libs.retrofit.scalars)
    implementation(libs.moshi.kotlin)
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.scanner)
    implementation(libs.zxing)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.browser)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.play.app.update) // Not open source; accepted in ADR 0027.
    if (spotifyRedirectUri != null) {
        implementation(files(spotifyAppRemote))
        implementation(libs.gson) // App Remote's default JSON mapper.
    }
    if (musicKitSdk) implementation(project(":applemusic"))

    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.okhttp.tls)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(libs.okhttp.tls)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
