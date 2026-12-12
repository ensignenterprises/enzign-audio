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
        versionName = env("ANDROID_VERSION_NAME") ?: "0.0.0-dev"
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
            if (releaseSigning != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    buildFeatures {
        compose = true
    }

    sourceSets.named("main") {
        kotlin.directories.add("src/generated/kotlin")
        kotlin.directories.add(rootProject.file("../../shared/kotlin/src/main/kotlin").absolutePath)
    }

    sourceSets.named("androidTest") {
        assets.directories.add(rootProject.file("../../out/fixtures").absolutePath)
    }
}

detekt {
    buildUponDefaultConfig = true
    config.setFrom(rootProject.file("config/detekt/detekt.yml"))
    source.setFrom("src/main/kotlin", "src/test/kotlin", "src/androidTest/kotlin")
}

ktlint {
    filter {
        exclude { it.file.toPath().startsWith(project.file("src/generated").toPath()) }
    }
}

tasks.withType<Test>().configureEach {
    val mediaFixture = rootProject.file("../../out/fixtures/tagged.wav")
    inputs.file(mediaFixture)
    systemProperty("enzign.fixture.wav", mediaFixture.absolutePath)
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.icons)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.datasource.okhttp)
    implementation(libs.retrofit)
    implementation(libs.retrofit.moshi)
    implementation(libs.retrofit.scalars)
    implementation(libs.moshi.kotlin)
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.scanner)
    implementation(libs.zxing)

    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.okhttp.tls)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(libs.okhttp.tls)
}
