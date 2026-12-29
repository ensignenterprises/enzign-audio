import javax.sound.sampled.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.DigestInputStream
import java.io.OutputStream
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
        kotlin.srcDirs(
            "../../shared/kotlin/src/main/kotlin",
            "../android/app/src/generated/kotlin",
        )
    }
    sourceSets.test {
        kotlin.srcDir("../android/app/src/test/kotlin/com/ensignenterprises/audio/connection")
        kotlin.srcDir("../../shared/kotlin/src/test/kotlin")
    }
}

// The texts behind More > Open-source licenses.
tasks.processResources {
    from(files("../../LICENSE", "../../NOTICE", "../../shared/licenses/go-modules.txt")) { into("licenses") }
    from("../../shared/assets")
}

val kokoroRoot = rootProject.file("../../out/kokoro")
val kokoroTools = fileTree("../../tools") { include("*kokoro*") }
val kokoroPython = if (windows) "python" else "python3"
val ortJar = kokoroRoot.resolve("runtime/onnxruntime-1.32.0.jar")
val prepareOrt by tasks.registering(Exec::class) {
    workingDir("../..")
    commandLine(kokoroPython, "tools/prepare-kokoro.py", "desktop")
    inputs.files(kokoroTools)
    outputs.file(ortJar)
}
val nativeOrtJar = kokoroRoot.resolve("ort-native/onnxruntime-1.32.0.jar")
val prepareOrtNative = tasks.register<Exec>("prepareOrtNative") {
    workingDir("../..")
    commandLine(kokoroPython, "tools/build-kokoro-ort.py", "desktop")
    inputs.files(kokoroTools)
    outputs.file(nativeOrtJar)
}

val prepareKokoro by tasks.registering(Exec::class) {
    workingDir("../..")
    commandLine(kokoroPython, "tools/prepare-kokoro.py", "assets")
    inputs.files(kokoroTools, file("../../LICENSE"))
    outputs.dir(kokoroRoot.resolve("resources"))
}

dependencies {
    implementation(files(ortJar).builtBy(prepareOrt))
    val platform = if (windows) "windows" else "linux"
    implementation("org.jetbrains.compose.desktop:desktop-jvm-$platform-x64:${libs.versions.compose.desktop.get()}")
    implementation(libs.desktop.material3)
    implementation(libs.desktop.icons)
    implementation(libs.zxing)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
    implementation("net.java.dev.jna:jna-platform:5.19.1")
    implementation("com.github.hypfvieh:dbus-java-transport-native-unixsocket:5.2.2")
    implementation(libs.retrofit)
    implementation("org.jsoup:jsoup:1.22.1")
    implementation("org.apache.pdfbox:pdfbox:3.0.7")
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

// ADR 0016. Verify even a previously downloaded copy before staging it.
val downloads = layout.buildDirectory.dir("downloads")
fun verified(url: String, hash: String, name: String = url.substringAfterLast('/')): File {
    val file = downloads.get().file(name).asFile
    file.parentFile.mkdirs()
    fun verify(candidate: File) {
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(candidate.inputStream(), digest).use { it.transferTo(OutputStream.nullOutputStream()) }
        if (HexFormat.of().formatHex(digest.digest()) != hash) {
            Files.deleteIfExists(candidate.toPath())
            error("Wrong SHA-256 for $name")
        }
    }
    if (file.exists()) {
        verify(file)
    } else {
        val part = Files.createTempFile(file.parentFile.toPath(), name, ".part")
        try {
            val curl = ProcessBuilder(
                "curl", "-q", "--fail", "--location", "--silent", "--show-error", "--proto", "=https",
                "--connect-timeout", "15", "--speed-limit", "1", "--speed-time", "45", "--max-time", "300",
                "--retry", "3", "--retry-all-errors", "--output", part.toString(), url,
            ).inheritIO().start()
            check(curl.waitFor() == 0) { "Download failed for $name" }
            verify(part.toFile())
            Files.move(part, file.toPath(), ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(part)
        }
    }
    return file
}

val preparePlayer = tasks.register("preparePlayer") {
    val release = "https://github.com/ales-drnz/mpv_audio_kit/releases/download/libmpv-r27"
    val playerHash = if (windows) {
        "1b3d4a9711d03bb1e02c4db784acd1b56caec0512282ef8ab50f9a33638c0f66"
    } else {
        "5b974ea687640a545f4c43e89be168bca49a3eda29e2dfd85baf551c34ee4b35"
    }
    doLast {
        val player = verified("$release/$playerFile", playerHash)
        val licenses = verified("$release/licenses.zip", "7e71b1cdcf6bd13245055352d8fff1820c4eb6117bac13286870623ead95cd9b")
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

// r27 lists tarballs by SHA-256 and Git sources by commit. Include the scripts,
// patches and libplacebo submodules that GitHub omits from Git archives.
val sources = layout.buildDirectory.dir("player-sources")
val prepareSources = tasks.register("prepareSources") {
    dependsOn(preparePlayer)
    doLast {
        val manifest = playerDir.get().file("licenses/libmpv/$target/README.txt").asFile.readText()
        val tarballs = Regex("(?m)^  ([a-f0-9]{64})  (https://\\S+)").findAll(manifest)
            .associate { it.groupValues[2] to it.groupValues[1] }
        val commits = Regex("(?m)^(?:  |Source: .* at commit )([a-f0-9]{40})\\b").findAll(manifest)
            .map { it.groupValues[1] }.toSet()
        check(tarballs.size == 8 && commits.size == (if (windows) 3 else 4)) { "Unexpected r27 source list" }
        val git = file("libmpv-git-sources.sha256").readLines().associate {
            val (hash, url) = it.split("  ")
            url to hash
        }.filterKeys { !windows || !it.contains("/PipeWire/") }
        check(git.size == commits.size + 6 && commits.all { sha -> git.keys.any { it.endsWith("/$sha.tar.gz") } })
        val archives = (tarballs + git).map { (url, hash) ->
            val filename = url.substringAfterLast('/')
            val name = if (url in git) url.substringBefore("/archive/").substringAfterLast('/') + "-" + filename else filename
            verified(url, hash, name)
        }
        sync {
            from(archives)
            into(sources)
        }
        sources.get().file("SHA256SUMS").asFile.writeText(
            archives.zip((tarballs + git).values).joinToString("\n", postfix = "\n") { (file, hash) -> "$hash  ${file.name}" }
        )
    }
}

// The on-device library (ADR 0020), which the app runs as a child process.
val engineFile = layout.buildDirectory.file("engine/enzign-engine" + if (windows) ".exe" else "").get().asFile
val buildEngine = tasks.register<Exec>("buildEngine") {
    inputs.files(fileTree("../../server") {
        include("**/*.go", "**/*.sql", "go.mod", "go.sum")
        exclude("**/*_test.go")
    })
    outputs.file(engineFile)
    workingDir("../../server")
    environment("CGO_ENABLED", "0")
    commandLine("go", "build", "-trimpath", "-ldflags", "-s -w", "-o", engineFile, "./cmd/enzign-engine")
}

val lanFixture = layout.buildDirectory.dir("fixtures/lan").get().asFile
val issueLanCertificate = tasks.register<Exec>("issueLanCertificate") {
    // Reissue when the server or its build inputs change. A new random key on
    // every invocation would invalidate the JVM tests even on a no-op build.
    inputs.files(fileTree("../../server") {
        include("**/*.go", "**/*.sql", "go.mod", "go.sum")
    })
    outputs.files(lanFixture.resolve("lan.der"), lanFixture.resolve("lan.pin"))
    workingDir("../../server")
    environment("ENZIGN_TEST_LAN_FIXTURE", lanFixture.absolutePath)
    commandLine("go", "test", "-count=1", "-run", "^TestLANCertificateHasIssuerForJVM$", "./internal/remote")
    doFirst {
        delete(lanFixture)
        lanFixture.mkdirs()
    }
}

// Also the folder Windows installs into. Uninstalling and upgrading delete that
// whole folder, so it must differ from the app's data folder (DesktopStorage.kt).
val packageName = "Enzign Archive"

tasks.test {
    systemProperty("enzign.package", packageName)
    val kokoroFixture = file("../../tests/fixtures/kokoro-pronunciation.tsv")
    inputs.files(kokoroFixture, "../../tools/kokoro-english.tsv")
    systemProperty("enzign.fixture.kokoro", kokoroFixture.absolutePath)
    if (providers.gradleProperty("kokoroSmoke").isPresent) {
        dependsOn(prepareKokoro, prepareOrtNative)
        classpath = classpath.filter { it != ortJar } + files(nativeOrtJar)
        systemProperty("enzign.kokoro.smoke", kokoroRoot.resolve("resources/kokoro").absolutePath)
        testLogging.showStandardStreams = true
    }
    dependsOn(preparePlayer, issueLanCertificate, buildEngine)
    inputs.file(engineFile)
    systemProperty("enzign.engine", engineFile.absolutePath)
    inputs.dir(lanFixture)
    systemProperty("enzign.fixture.lan", lanFixture.absolutePath)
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
    dependsOn(preparePlayer, prepareKokoro, prepareOrtNative, buildEngine)
    systemProperty("enzign.engine", engineFile.absolutePath)
    classpath = classpath.filter { it != ortJar } + files(nativeOrtJar)
    systemProperty("enzign.kokoro", kokoroRoot.resolve("resources/kokoro").absolutePath)
    systemProperty("enzign.player", playerDir.get().file(playerFile).asFile.absolutePath)
}

val stageApp = tasks.register<Sync>("stageApp") {
    dependsOn(prepareSources, prepareKokoro, prepareOrtNative)
    from(tasks.jar, playerDir, kokoroRoot.resolve("resources"), nativeOrtJar, buildEngine)
    from(sources) { into("licenses/libmpv/$target/sources") }
    // AndroidX and JetBrains publish distinct artifacts with the same file name.
    val artifacts = configurations.runtimeClasspath.get().incoming.artifacts
    val groups = artifacts.resolvedArtifacts.map { all -> all.associate { it.file to it.id.componentIdentifier.displayName.substringBefore(":") } }
    from(artifacts.artifactFiles.filter { it != ortJar }) {
        eachFile { name = groups.get()[file]?.let { "$it-$name" } ?: name }
    }
    from("../../LICENSE", "../../NOTICE")
    into(layout.buildDirectory.dir("input"))
}

val packages = layout.buildDirectory.dir("packages")
val nativePackage = tasks.register<Exec>("nativePackage") {
    dependsOn(stageApp)
    // Keep the upgrade code stable and increase ProductVersion for successive CI builds.
    val tag = System.getenv("GITHUB_REF")?.removePrefix("refs/tags/")?.removePrefix("v")
    val run = System.getenv("GITHUB_RUN_NUMBER") ?: "0"
    val version = tag?.takeIf { it.matches(Regex("[0-9]+[.][0-9]+[.][0-9]+")) } ?: "0.1.$run"
    require(version.split('.').map(String::toInt).zip(listOf(255, 255, 65535)).all { (n, max) -> n in 0..max })
    val image = layout.buildDirectory.dir("image")
    val dest = if (windows) packages else image
    doFirst { delete(dest) }
    val scratch = layout.buildDirectory.dir("jpackage-tmp").get().asFile
    doFirst { scratch.mkdirs() }
    commandLine(
        File(System.getProperty("java.home"), if (windows) "bin/jpackage.exe" else "bin/jpackage"),
        "-J-Xmx512m", "-J-Djava.io.tmpdir=$scratch", "--type", if (windows) "msi" else "app-image",
        "--dest", dest.get().asFile, "--input", stageApp.get().destinationDir,
        "--name", packageName, "--app-version", version, "--vendor", "Enzign Enterprises",
        "--icon", if (windows) "audio.ico" else "src/main/resources/audio.png",
        "--main-jar", tasks.jar.get().archiveFileName.get(), "--main-class", application.mainClass.get(),
        "--java-options", "-Xmx512m",
        "--add-modules", "java.se,jdk.security.auth,jdk.crypto.ec,jdk.unsupported,jdk.charsets,jdk.localedata",
    )
    if (windows) {
        args("--win-menu", "--win-shortcut", "--win-per-user-install",
            // Not the UUID of the test builds named Enzign Audio. Replacing one runs its
            // uninstaller, which deletes the folder that holds the app's data.
            "--win-upgrade-uuid", "3ec855a8-054a-4284-97e3-c9815a6bc131")
    }
}

val appImage = tasks.register<Exec>("appImage") {
    dependsOn(nativePackage)
    doFirst {
        val runtime = verified(
            "https://github.com/AppImage/type2-runtime/releases/download/20251108/runtime-x86_64",
            "2fca8b443c92510f1483a883f60061ad09b46b978b2631c807cd873a47ec260d",
            "runtime-x86_64-20251108",
        )
        commandLine("bash", "../../tools/appimage.sh", runtime)
    }
}

tasks.register("packageDesktop") {
    dependsOn(if (windows) nativePackage else appImage)
}
