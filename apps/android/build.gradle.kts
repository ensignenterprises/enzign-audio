plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.detekt) apply false
    alias(libs.plugins.ktlint) apply false
}

val openApiGenerator = configurations.create("openApiGenerator")

dependencies {
    openApiGenerator(libs.openapi.generator)
}

val contract = layout.projectDirectory.file("../../api/public/openapi.yaml")
val generatorOutput = layout.buildDirectory.dir("openapi")
val generatedSources = generatorOutput.map { it.dir("src/main/kotlin") }
val committedSources = layout.projectDirectory.dir("app/src/generated/kotlin")
val renderAndroidApi = tasks.register<JavaExec>("renderAndroidApi") {
    classpath = openApiGenerator
    mainClass = "org.openapitools.codegen.OpenAPIGenerator"
    inputs.file(contract)
    outputs.dir(generatorOutput)
    args(
        "generate", "-g", "kotlin", "--library", "jvm-retrofit2",
        "-i", contract.asFile.absolutePath, "-o", generatorOutput.get().asFile.absolutePath,
        "--package-name", "com.ensignenterprises.audio.api",
        "--additional-properties", "useCoroutines=true,useResponseAsReturnType=false,hideGenerationTimestamp=true",
        "--global-property",
        "apis=Devices:Ebooks:Favorites:Library:Playlists:Profiles:Progress:Reports:System:Uploads,models,supportingFiles=ApiClient.kt:Serializer.kt:CollectionFormats.kt:" +
            "OffsetDateTimeAdapter.kt:LocalDateTimeAdapter.kt:LocalDateAdapter.kt:UUIDAdapter.kt:" +
            "ByteArrayAdapter.kt:URIAdapter.kt:BigDecimalAdapter.kt:BigIntegerAdapter.kt," +
            "apiDocs=false,modelDocs=false,apiTests=false,modelTests=false",
    )
    doFirst { delete(generatorOutput) }
    doLast {
        generatedSources.get().asFile.walkTopDown().filter { it.extension == "kt" }.forEach { file ->
            val source = file.readLines().joinToString("\n") { line ->
                // Retrofit buffers binary bodies unless the endpoint opts in to streaming.
                if (line.trimStart().startsWith("suspend fun getEbookContent(")) {
                    "    @Streaming\n" + line.trimEnd()
                } else if (
                    line.trimStart().startsWith("suspend fun uploadEbook(") ||
                    line.trimStart().startsWith("suspend fun appendUpload(")
                ) {
                    // Retrofit sends RequestBody verbatim, bypassing the JSON converter.
                    line.trimEnd().replace("@Body body: java.io.File", "@Body body: RequestBody")
                } else {
                    line.trimEnd()
                }
            }
            file.writeText(source.trimEnd() + "\n")
        }
    }
}

tasks.register<Sync>("generateAndroidApi") {
    dependsOn(renderAndroidApi)
    from(generatedSources)
    into(committedSources)
}

tasks.register("checkAndroidApi") {
    dependsOn(renderAndroidApi)
    inputs.dir(generatedSources)
    doLast {
        fun sources(dir: File) = dir.walkTopDown().filter(File::isFile).associateBy { it.relativeTo(dir) }

        val expected = sources(generatedSources.get().asFile)
        val committed = sources(committedSources.asFile)
        val changed = (expected.keys + committed.keys).filter { path ->
            val source = expected[path]
            val checkedIn = committed[path]
            source == null || checkedIn == null || !source.readBytes().contentEquals(checkedIn.readBytes())
        }
        check(changed.isEmpty()) {
            "Generated Android API is out of date. Run 'mise run gen' and commit the result.\n" +
                changed.joinToString("\n")
        }
    }
}
