package com.ensignenterprises.audio.licenses

/** A license text the app carries, and where its file is among the app's own files. */
internal enum class LicenseDocument(
    val title: String,
    val file: String,
) {
    NOTICE("Notices and credits", "licenses/NOTICE"),
    APACHE("Apache License 2.0", "licenses/LICENSE"),
    GO("Go libraries", "licenses/go-modules.txt"),
    KOKORO("Kokoro voices", "kokoro/licenses/Kokoro-credits.txt"),
    AMERICAN_WORDS("American English pronunciations", "kokoro/licenses/CMUdict.txt"),
    BRITISH_WORDS("British English pronunciations", "kokoro/licenses/MFA-English-UK.txt"),
    ONNX("ONNX Runtime", "kokoro/licenses/ONNXRuntime.txt"),
    ONNX_PARTS("ONNX Runtime’s libraries", "kokoro/licenses/ONNXRuntime-ThirdPartyNotices.txt"),
    ;

    /** Opens this document's page in the library's navigation. */
    val key get() = KEY_PREFIX + name

    companion object {
        const val KEY_PREFIX = "license/"
    }
}

private const val WRAPPED_LINE = 50
private val blankLines = Regex("\n[ \t]*\n\\s*")

/**
 * A license text as paragraphs. The files break their lines at about 75
 * characters, wider than a phone, so a long line that runs on is joined to
 * the next one. Lists, headings and rules keep their own lines.
 */
internal fun licenseParagraphs(text: String): List<String> =
    text
        .replace("\r\n", "\n")
        .split(blankLines)
        .map { paragraph ->
            val lines = paragraph.lines().map { it.trim() }.filter { it.isNotEmpty() }
            buildString {
                lines.forEachIndexed { index, line ->
                    if (index > 0) {
                        val runsOn = lines[index - 1].length >= WRAPPED_LINE && line.first().isLetterOrDigit()
                        append(if (runsOn) ' ' else '\n')
                    }
                    append(line)
                }
            }
        }.filter { it.isNotEmpty() }
