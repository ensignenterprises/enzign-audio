@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.kokoro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

class KokoroTest {
    private val rows = kokoroFixture.readLines().filterNot { it.startsWith("#") }.map { it.split('\t') }
    private val american = SoundTable(rows.filter { it[0] == "word" }.associate { it[1] to it[2] })
    private val british = SoundTable(rows.filter { it[0] == "word-uk" }.associate { it[1] to it[2] })
    private val english = EnglishPronunciation(EnglishSounds(kokoroTables, american))

    @Test
    fun wordsSoundTheSameInBothLanguagesOfTheApps() {
        val voices = mapOf("us" to english, "uk" to EnglishPronunciation(EnglishSounds(kokoroTables, american, british)))
        val spoken = rows.filter { it[0] in voices }
        assertTrue(spoken.size > 15)
        for ((accent, text, expected) in spoken) {
            val actual = voices.getValue(accent).words(text).joinToString(" ") { word ->
                val rest = when (word.rest) {
                    Rest.NONE -> ""
                    Rest.CLAUSE -> "/"
                    else -> "//"
                }
                "${word.offset}${if (word.glued) "+" else ":"}${word.sounds}$rest"
            }
            assertEquals(text, expected, actual)
        }
    }

    @Test
    fun dictionaryFindsEveryWordInItsFile() {
        val words = listOf("a", "an", "ant", "don't", "zebra", "zoo").associateWith { "<$it>" }
        val table = SoundTable(words)
        words.forEach { (word, sounds) -> assertEquals(sounds, table[word]) }
        listOf("", "aa", "ants", "don", "zz").forEach { assertNull(it, table[it]) }
        assertNull(SoundTable(ByteArray(0))["a"])
    }

    @Test
    fun sentencesStayWholeAndShortOnesShareAPiece() {
        val pieces = pieces("The bell rang early. ".repeat(12) + "It rang again and again until the whole town was awake.")
        assertTrue(pieces.size in 2..5)
        assertTrue(pieces.all { it.last().rest >= Rest.SENTENCE })
    }

    @Test
    fun theFirstPiecesAreShortAndGrow() {
        val title = english.words("Chapter One").let { it.dropLast(1) + it.last().at(8, Rest.HEADING) }
        val sentence = english.words("The bell rang over the town, " + "and people came to the road to see it, ".repeat(20) + "and went.")
        val lengths = speechPlan(title.asSequence() + sentence).map { piece -> piece.sumOf { it.sounds.length + 1 } }.toList()
        assertTrue("$lengths", lengths[0] < 30 && lengths[1] in 35..75 && lengths[2] in lengths[1]..130)
        assertTrue("$lengths", lengths.max() > 150)
    }

    @Test
    fun aVeryLongSentenceIsDividedAtItsPunctuation() {
        val text = "The bell rang over the town and the river, " + "and the people came out to the road to see it, ".repeat(12) + "and it was gone."
        val pieces = pieces(text)
        assertTrue(pieces.size > 2)
        assertTrue(pieces.dropLast(1).all { it.last().rest == Rest.CLAUSE })
        assertTrue(pieces.all { piece -> piece.sumOf { it.sounds.length + 1 } <= 281 })
        assertEquals(english.words(text).map(SpeechWord::offset), pieces.flatten().map(SpeechWord::offset))
    }

    @Test
    fun aLateFirstMarkNeverMakesAnOverlongPiece() {
        val clause = "the bell rang over the town and the river ".repeat(14).trim()
        val pieces = pieces("$clause, and the people came out to the road to see what the noise was about.")
        assertTrue(pieces.size > 3)
        assertTrue(pieces.all { piece -> piece.sumOf { it.sounds.length + 1 } <= 281 })
    }

    @Test
    fun aSentenceWithoutPunctuationStillKeepsEveryWord() {
        val pieces = pieces("the bell rang over the town and the river ".repeat(20))
        assertTrue(pieces.size > 2)
        assertEquals(180, pieces.flatten().size)
        assertTrue(pieces.drop(1).all { it.first().joiner })
    }

    @Test
    fun aWordTooLongForTheModelIsSaidInParts() {
        val words = english.words("The number is ${"7".repeat(300)}, and the end.")
        assertTrue(words.all { it.phones.length <= 100 })
        assertTrue(words.count { it.offset == 14 } > 5)
        assertEquals(",", words.last { it.offset == 14 }.after)
        assertTrue(speechPlan(words.asSequence()).all { piece -> piece.sumOf { it.sounds.length + 1 } <= 281 })
    }

    @Test
    fun aPauseAfterAVeryShortWordKeepsItsLength() {
        // "Do it. He": the word before "it" ends close enough to find the pause after it.
        val piece = listOf(word(0, Rest.NONE), word(3, Rest.SENTENCE), word(7, Rest.PARAGRAPH))
        val sound = sound(300, 500, 25, 75, 400, 500, 450)
        val tokens = SpeechTokens(LongArray(7), listOf(1..1, 3..3, 5..5))
        assertTrue(rests(paceSpeech(sound, piece, tokens, 1f).samples).first() in 390..410)
        assertTrue(rests(paceSpeech(sound, piece, tokens, 2f).samples).first() in 175..235)
    }

    @Test
    fun restsFollowThePunctuationAndNotTheModel() {
        // Like the model: 300 ms before the piece, 450 ms after it, and a stray 400 ms inside the first sentence.
        val piece = listOf(word(0, Rest.NONE), word(5, Rest.CLAUSE), word(9, Rest.SENTENCE), word(14, Rest.PARAGRAPH))
        val sound = sound(300, 500, 400, 500, 600, 500, 100, 500, 450)
        val tokens = SpeechTokens(LongArray(9), listOf(1..1, 3..3, 5..5, 7..7))
        val paced = paceSpeech(sound, piece, tokens, 1f)
        val rests = rests(paced.samples)
        assertEquals(4, rests.size)
        assertTrue("$rests", rests[0] in 80..100)
        assertTrue("$rests", rests[1] in 250..270)
        assertTrue("$rests", rests[2] in 340..360)
        // The next piece brings the last 30 ms of a paragraph's 650.
        assertTrue("$rests", rests[3] in 610..630)
        assertEquals(listOf(0, 5, 9, 14), paced.words.map(WordStart::offset))
        paced.words.drop(1).forEach { word ->
            // A mark comes just before its sound, because the model's own clock runs behind.
            assertTrue(loud(paced.samples, word.sample + 1700))
            assertTrue(!loud(paced.samples, word.sample + 700))
        }
        val fast = paceSpeech(sound, piece, tokens, 2f)
        assertTrue(rests(fast.samples).last() in 285..305)
    }

    @Test
    fun invalidSoundIsRejected() {
        assertThrows(IllegalArgumentException::class.java) { RawSpeech(FloatArray(1200), longArrayOf(1)) }
        assertThrows(IllegalArgumentException::class.java) { RawSpeech(FloatArray(600) { Float.NaN }, longArrayOf(1)) }
        assertThrows(IllegalArgumentException::class.java) {
            paceSpeech(RawSpeech(FloatArray(600), longArrayOf(1)), emptyList(), SpeechTokens(LongArray(2), emptyList()), 1f)
        }
    }

    @Test
    fun recognizesLanguagesThatNeedASeparateSystemVoice() {
        assertEquals("fr", nonEnglishLanguage("Nous allons chez vous avec cette lettre."))
        assertEquals("ja", nonEnglishLanguage("おはよう世界"))
        assertEquals("el", nonEnglishLanguage("Ο λόγος του ανθρώπου"))
        assertEquals("ta", nonEnglishLanguage("அந்த மணி ஒலித்தது."))
        assertEquals("und", nonEnglishLanguage("ᚠᚢᚦᚨᚱᚲ"))
        assertNull(nonEnglishLanguage("The garden was very quiet."))
        assertNull(nonEnglishLanguage("1984"))
        assertNull("The letters of a formula", nonEnglishLanguage("𝐸 = 𝑚𝑐²"))
        assertTrue(!needsItsOwnVoice("Equation ABC αβγδεζηθικλμν"))
        assertTrue(!needsItsOwnVoice("π") && needsItsOwnVoice("அந்த மணி ஒலித்தது. அவர்கள் எழுந்தார்கள்."))
        assertNull(nonEnglishLanguage("The Greek word λόγος means more than a word."))
    }

    private fun pieces(text: String) = speechPlan(english.words(text).asSequence()).toList()

    private fun word(offset: Int, rest: Rest) = SpeechWord(offset, "a", "", "", rest)

    /** Alternates silence and a tone, beginning and ending with silence. Each part is one token. */
    private fun sound(vararg milliseconds: Int): RawSpeech {
        val samples = milliseconds.flatMapIndexed { part, length ->
            List(length * 24) { if (part % 2 == 0) 0f else 0.4f * sin(2 * PI * 200 * it / KOKORO_RATE).toFloat() }
        }
        return RawSpeech(samples.toFloatArray(), LongArray(milliseconds.size) { milliseconds[it] / 25L })
    }

    private fun loud(samples: FloatArray, at: Int) = (at - 60..at + 60).any { samples.getOrElse(it) { 0f } > 0.05f }

    /** The silences in a sound that are longer than a wave, in milliseconds. */
    private fun rests(samples: FloatArray): List<Int> {
        val rests = mutableListOf<Int>()
        var quiet = 0
        for (sample in samples) {
            if (sample in -0.01f..0.01f) {
                quiet++
            } else {
                if (quiet > 1000) rests += quiet / 24
                quiet = 0
            }
        }
        return (rests + quiet / 24).filter { it > 40 }
    }
}
