@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.kokoro

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtException.OrtErrorCode.ORT_INVALID_GRAPH
import ai.onnxruntime.OrtException.OrtErrorCode.ORT_INVALID_PROTOBUF
import ai.onnxruntime.OrtException.OrtErrorCode.ORT_NO_MODEL
import ai.onnxruntime.OrtException.OrtErrorCode.ORT_NO_SUCHFILE
import ai.onnxruntime.OrtLoggingLevel
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.io.FileNotFoundException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.nio.file.NoSuchFileException
import kotlin.math.min

internal interface KokoroAssets {
    fun open(name: String): InputStream

    fun model(
        environment: OrtEnvironment,
        options: OrtSession.SessionOptions,
        name: String = "model.onnx",
    ): OrtSession

    fun available(): Boolean
}

internal interface KokoroSynthesis : Closeable {
    fun pronunciation(british: Boolean = false): EnglishPronunciation

    fun vocabulary(): Map<Char, Long>

    fun voices(): List<KokoroVoice>

    fun voice(id: String): ByteBuffer

    fun prepare()

    /** Speaks the tokens in [ids]. */
    fun render(
        ids: LongArray,
        voice: ByteBuffer,
        speed: Float,
    ): RawSpeech

    /** Ends a synthesis that nobody will hear. It fails on its own thread. */
    fun interrupt() = Unit
}

internal class InvalidKokoroModel(
    cause: Exception,
) : Exception(cause)

@Suppress("TooManyFunctions")
internal class KokoroModel(
    private val assets: KokoroAssets,
) : KokoroSynthesis {
    private var environment: OrtEnvironment? = null
    private var session: OrtSession? = null

    private var tables: EnglishTables? = null
    private var americanLexicon: SoundTable? = null
    private var britishLexicon: SoundTable? = null
    private var vocab: Map<Char, Long>? = null
    private val runLock = Any()
    private var running: OrtSession.RunOptions? = null

    override fun pronunciation(british: Boolean): EnglishPronunciation {
        val words = tables ?: lines("english.tsv") { EnglishTables(it) }.also { tables = it }
        val common = americanLexicon ?: lexicon("lexicon.tsv").also { americanLexicon = it }
        val regional = if (british) britishLexicon ?: lexicon("lexicon-uk.tsv").also { britishLexicon = it } else null
        return EnglishPronunciation(EnglishSounds(words, common, regional))
    }

    override fun vocabulary(): Map<Char, Long> =
        vocab ?: lines("vocab.tsv") { rows ->
            rows.associate { it.first() to it.substringAfter('\t').toLong() }
        }.also { vocab = it }

    private fun lexicon(name: String) = SoundTable(assets.open(name).use(InputStream::readBytes))

    private fun <T> lines(
        name: String,
        read: (Sequence<String>) -> T,
    ): T = assets.open(name).bufferedReader().useLines(read)

    override fun voices(): List<KokoroVoice> =
        if (assets.available()) {
            assets.open("voices.txt").bufferedReader().useLines { rows -> rows.map(::KokoroVoice).toList() }
        } else {
            emptyList()
        }

    override fun voice(id: String): ByteBuffer =
        ByteBuffer.wrap(assets.open("voices/$id.bin").use(InputStream::readBytes)).order(ByteOrder.LITTLE_ENDIAN)

    @Synchronized
    override fun prepare() {
        if (session != null) return
        val env = OrtEnvironment.getEnvironment(OrtLoggingLevel.ORT_LOGGING_LEVEL_FATAL, "reader")
        env.setTelemetry(false)
        session =
            OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(min(4, Runtime.getRuntime().availableProcessors()))
                options.setSessionLogLevel(OrtLoggingLevel.ORT_LOGGING_LEVEL_FATAL)
                options.addConfigEntry("session.intra_op.allow_spinning", "0")
                try {
                    assets.model(env, options)
                } catch (error: FileNotFoundException) {
                    throw InvalidKokoroModel(error)
                } catch (error: NoSuchFileException) {
                    throw InvalidKokoroModel(error)
                } catch (error: OrtException) {
                    when (error.code) {
                        ORT_NO_SUCHFILE, ORT_NO_MODEL, ORT_INVALID_PROTOBUF, ORT_INVALID_GRAPH ->
                            throw InvalidKokoroModel(error)
                        else -> throw error
                    }
                }
            }
        environment = env
    }

    @Synchronized
    override fun render(
        ids: LongArray,
        voice: ByteBuffer,
        speed: Float,
    ): RawSpeech {
        val env = environment ?: throw NoKokoroModel()
        val model = session ?: throw NoKokoroModel()
        val style = FloatArray(256)
        // The voice's style for this many sounds, without the two blank tokens around them.
        val row = (ids.size - 3).coerceIn(0, 509)
        val rows = voice.asFloatBuffer()
        rows.position(row * style.size)
        rows.get(style)
        val embedding = FloatBuffer.wrap(style)
        val rate = FloatBuffer.wrap(floatArrayOf(speed))
        val began = System.nanoTime()
        val output =
            OnnxTensor.createTensor(env, LongBuffer.wrap(ids), longArrayOf(1, ids.size.toLong())).use { tokens ->
                synthesize(model, env, tokens, embedding, rate)
            }
        val took = (System.nanoTime() - began) / 1e9
        return output.use { readOutput(it, ids.size, took) }
    }

    private fun synthesize(
        model: OrtSession,
        env: OrtEnvironment,
        tokens: OnnxTensor,
        style: FloatBuffer,
        rate: FloatBuffer,
    ): OrtSession.Result =
        OnnxTensor.createTensor(env, style, longArrayOf(1, style.remaining().toLong())).use { embedding ->
            OnnxTensor.createTensor(env, rate, longArrayOf(1)).use { speed ->
                interruptible { model.run(mapOf("input_ids" to tokens, "style" to embedding, "speed" to speed), it) }
            }
        }

    // The model itself stays locked for the whole run, so this can't wait for it.
    override fun interrupt() =
        synchronized(runLock) {
            running?.setTerminate(true)
            Unit
        }

    private fun <T> interruptible(run: (OrtSession.RunOptions) -> T): T =
        OrtSession.RunOptions().use { options ->
            synchronized(runLock) { running = options }
            try {
                run(options)
            } finally {
                synchronized(runLock) { running = null }
            }
        }

    private fun readOutput(
        outputs: OrtSession.Result,
        count: Int,
        took: Double,
    ): RawSpeech {
        val pcm = (outputs.get("waveform").orElseThrow() as OnnxTensor).floatBuffer
        val duration = (outputs.get("duration").orElseThrow() as OnnxTensor).longBuffer
        require(pcm.remaining() <= MAX_AUDIO_SAMPLES && duration.remaining() == count)
        return RawSpeech(FloatArray(pcm.remaining()).also(pcm::get), LongArray(count).also(duration::get), took)
    }

    @Synchronized
    override fun close() {
        val opened = session
        session = null
        environment = null
        tables = null
        americanLexicon = null
        britishLexicon = null
        vocab = null
        opened?.close()
    }
}
