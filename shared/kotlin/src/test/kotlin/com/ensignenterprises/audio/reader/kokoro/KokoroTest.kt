@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.kokoro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class KokoroTest {
    private val pronunciation = EnglishPronunciation(
        mapOf(
            "doctor" to "dˈɑktəɹ",
            "wren" to "ɹˈɛn",
            "article" to "ˈɑɹtɪkəl",
            "she" to "ʃˈi",
            "has" to "hˈæz",
            "it" to "ˈɪt",
            "twelve" to "twˈɛlv",
            "dollars" to "dˈɑləɹz",
            "fifty" to "fˈɪfti",
            "cents" to "sˈɛnts",
            "twenty" to "twˈɛnti",
            "first" to "fˈɜɹst",
            "three" to "θɹˈi",
            "point" to "pˈYnt",
            "one" to "wˈʌn",
            "four" to "fˈɔɹ",
            "vashley" to "vˈæʃli",
        ),
    )

    @Test
    fun syntheticPronunciationAndDisplayedOffsetsAgreeAcrossApps() {
        val golden = File(requireNotNull(System.getProperty("enzign.fixture.kokoro")))
        golden.forEachLine { row ->
            val (text, expected) = row.split('\t')
            val actual = pronunciation.words(text).joinToString("|") { "${it.offset}:${it.phones}${it.after}" }
            assertEquals(text, expected, actual)
        }
    }

    @Test
    fun britishPronunciationsOverrideTheCommonDictionary() {
        val british = EnglishPronunciation(mapOf("car" to "kˈɑɹ", "blue" to "blˈu"), mapOf("car" to "kˈɑː"))
        assertEquals(listOf("blˈu", "kˈɑː"), british.words("blue car").map(KokoroWord::phones).toList())
    }

    @Test
    fun timingIncludesBoundaryFramesAndSkipsSilentWords() {
        val input = KokoroInput(longArrayOf(0, 1, 2, 3, 4, 0), intArrayOf(-1, 0, -1, 4, 8, -1))
        val output = KokoroOutput(FloatArray(4800), longArrayOf(2, 1, 1, 0, 3, 1))
        assertEquals(listOf(KokoroBoundary(1200, 0), KokoroBoundary(2400, 8)), alignKokoro(input, output).words)
        assertThrows(IllegalArgumentException::class.java) { alignKokoro(input, output.copy(frames = longArrayOf(8))) }
        assertThrows(IllegalArgumentException::class.java) { alignKokoro(input, output.copy(samples = FloatArray(42))) }
    }

    @Test
    fun openingClauseAndLongPassageKeepEveryWord() {
        val text = "Dr. Wren read the article, " + "Dr. Wren read the article ".repeat(30) + "again."
        val words = pronunciation.words(text).toList()
        val vocab = (words.flatMap { (it.phones + it.after).toList() } + ' ').distinct()
            .mapIndexed { index, phone -> phone to (index + 1).toLong() }.toMap()
        val chunks = kokoroChunks(words.asSequence(), vocab).asSequence().toList()
        assertEquals(words.take(5).map(KokoroWord::offset), chunks.first().offsets.filter { it >= 0 }.distinct())
        assertEquals(words.map(KokoroWord::offset), chunks.flatMap { it.offsets.filter { offset -> offset >= 0 } }.distinct())
        assertTrue(chunks.all { it.ids.size < 500 && it.ids.first() == 0L && it.ids.last() == 0L })
    }

    @Test
    fun recognizesLanguagesThatNeedASeparateSystemVoice() {
        assertEquals("fr", nonEnglishLanguage("Nous allons chez vous avec cette lettre."))
        assertEquals("ja", nonEnglishLanguage("おはよう世界"))
        assertEquals(null, nonEnglishLanguage("The garden was very quiet."))
    }

    @Test
    fun unsupportedScriptRoutesToFallback() {
        assertThrows(UnsupportedPronunciation::class.java) { pronunciation.words("你好").toList() }
    }
}
