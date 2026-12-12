import javax.sound.sampled.*
import java.util.HexFormat
import java.security.MessageDigest

plugins {
    kotlin("jvm") version "2.5.0"
    alias(libs.plugins.kotlin.compose)
    application
}

val windows = System.getProperty("os.name").startsWith("Windows")
val target = if (windows) "windows-x86_64" else "linux-x86_64"
val playerFile = "libmpv_$target." + if (windows) "dll" else "so"
val playerDir = layout.buildDirectory.dir("player")

kotlin {
    jvmToolchain(21)
    sourceSets.main {
        kotlin.srcDirs("../../shared/kotlin/src/main/kotlin", "../android/app/src/generated/kotlin")
    }
    sourceSets.test {
        kotlin.srcDir("../android/app/src/test/kotlin/com/ensignenterprises/audio/connection")
    }
}

dependencies {
    val platform = if (windows) "windows" else "linux"
    implementation("org.jetbrains.compose.desktop:desktop-jvm-$platform-x64:1.13.0")
    implementation("org.jetbrains.compose.material3:material3-desktop:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
    implementation("net.java.dev.jna:jna-platform:5.19.1")
    implementation("com.github.hypfvieh:dbus-java-transport-native-unixsocket:5.2.2")
    implementation(libs.retrofit)
    implementation(libs.retrofit.moshi)
    implementation(libs.retrofit.scalars)
    implementation(libs.moshi.kotlin)
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.okhttp.tls)
}

application { mainClass = "com.ensignenterprises.audio.MainKt" }

// ADR 0013. Verify even a previously downloaded copy before staging it.
val preparePlayer = tasks.register("preparePlayer") {
    val downloads = layout.buildDirectory.dir("downloads")
    val playerHash = if (windows) {
        "1b3d4a9711d03bb1e02c4db784acd1b56caec0512282ef8ab50f9a33638c0f66"
    } else {
        "5b974ea687640a545f4c43e89be168bca49a3eda29e2dfd85baf551c34ee4b35"
    }
    doLast {
        fun verified(name: String, hash: String): File {
            val file = downloads.get().file(name).asFile
            file.parentFile.mkdirs()
            if (!file.exists()) {
                val url = "https://github.com/ales-drnz/mpv_audio_kit/releases/download/libmpv-r27/$name"
                uri(url).toURL().openStream().use { input -> file.outputStream().use { input.copyTo(it) } }
            }
            val actual = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
            check(HexFormat.of().formatHex(actual) == hash) { "Wrong SHA-256 for $name" }
            return file
        }
        val player = verified(playerFile, playerHash)
        val licenses = verified("licenses.zip", "7e71b1cdcf6bd13245055352d8fff1820c4eb6117bac13286870623ead95cd9b")
        sync {
            into(playerDir)
            from(player)
            from(zipTree(licenses)) {
                include("$target/**")
                into("licenses/libmpv")
            }
        }
        check(playerDir.get().file("licenses/libmpv/$target/README.txt").asFile.isFile)
    }
}

tasks.test {
    dependsOn(preparePlayer)
    maxHeapSize = "384m"
    systemProperty("enzign.player", playerDir.get().file(playerFile).asFile.absolutePath)
    inputs.dir(playerDir)
    val fixture = layout.buildDirectory.file("fixtures/silence.wav").get().asFile
    systemProperty("enzign.fixture.wav", fixture.absolutePath)
    doFirst {
        fixture.parentFile.mkdirs()
        val format = AudioFormat(48000f, 16, 1, true, false)
        val pcm = ByteArray(192000).inputStream()
        AudioInputStream(pcm, format, 96000).use { AudioSystem.write(it, AudioFileFormat.Type.WAVE, fixture) }
    }
}

tasks.named<JavaExec>("run") {
    dependsOn(preparePlayer)
    systemProperty("enzign.player", playerDir.get().file(playerFile).asFile.absolutePath)
}

val stageApp = tasks.register<Sync>("stageApp") {
    dependsOn(preparePlayer)
    from(tasks.jar, playerDir)
    // AndroidX and JetBrains publish distinct artifacts with the same file name.
    val artifacts = configurations.runtimeClasspath.get().incoming.artifacts
    val groups = artifacts.resolvedArtifacts.map { all -> all.associate { it.file to it.id.componentIdentifier.displayName.substringBefore(":") } }
    from(artifacts.artifactFiles) {
        eachFile { name = groups.get().getValue(file) + "-" + name }
    }
    from("../../LICENSE", "../../NOTICE")
    into(layout.buildDirectory.dir("input"))
}

val packages = layout.buildDirectory.dir("packages")
val nativePackage = tasks.register<Exec>("nativePackage") {
    dependsOn(stageApp)
    val image = layout.buildDirectory.dir("image")
    val dest = if (windows) packages else image
    doFirst { delete(dest) }
    val scratch = layout.buildDirectory.dir("jpackage-tmp").get().asFile
    doFirst { scratch.mkdirs() }
    commandLine(
        File(System.getProperty("java.home"), if (windows) "bin/jpackage.exe" else "bin/jpackage"),
        "-J-Xmx512m", "-J-Djava.io.tmpdir=$scratch", "--type", if (windows) "msi" else "app-image",
        "--dest", dest.get().asFile, "--input", stageApp.get().destinationDir,
        "--name", "Enzign Audio", "--app-version", "0.1.0", "--vendor", "Enzign Enterprises",
        "--icon", if (windows) "audio.ico" else "src/main/resources/audio.png",
        "--main-jar", tasks.jar.get().archiveFileName.get(), "--main-class", application.mainClass.get(),
        "--java-options", "-Xmx512m",
        "--add-modules", "java.se,jdk.security.auth,jdk.crypto.ec,jdk.unsupported,jdk.charsets,jdk.localedata",
    )
    if (windows) {
        args("--win-menu", "--win-shortcut", "--win-per-user-install",
            "--win-upgrade-uuid", "ac95ffae-c0fa-4465-aaf7-95fe91810973")
    }
}

val appImage = tasks.register<Exec>("appImage") {
    dependsOn(nativePackage)
    commandLine("bash", "../../tools/appimage.sh")
}

tasks.register("packageDesktop") {
    dependsOn(if (windows) nativePackage else appImage)
}
