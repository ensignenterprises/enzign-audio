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
    ): OrtSession

    fun available(): Boolean
}

internal interface KokoroSynthesis : Closeable {
    fun pronunciation(british: Boolean = false): EnglishPronunciation

    fun vocabulary(): Map<Char, Long>

    fun voices(): List<KokoroVoice>

    fun voice(id: String): ByteBuffer

    fun prepare()

    fun render(
        input: KokoroInput,
        voice: ByteBuffer,
        speed: Float,
    ): KokoroAudio
}

internal class InvalidKokoroModel(
    cause: Exception,
) : Exception(cause)

internal class KokoroModel(
    private val assets: KokoroAssets,
) : KokoroSynthesis {
    private var environment: OrtEnvironment? = null
    private var session: OrtSession? = null

    private var americanLexicon: Map<String, String>? = null
    private var britishLexicon: Map<String, String>? = null
    private var vocab: Map<Char, Long>? = null

    override fun pronunciation(british: Boolean): EnglishPronunciation {
        val common = americanLexicon ?: table("lexicon.tsv").toMap().also { americanLexicon = it }
        val regional =
            if (british) {
                britishLexicon ?: table("lexicon-uk.tsv").toMap().also { britishLexicon = it }
            } else {
                emptyMap()
            }
        return EnglishPronunciation(common, regional)
    }

    override fun vocabulary(): Map<Char, Long> =
        vocab ?: table("vocab.tsv")
            .associate { (symbol, id) ->
                symbol.single() to id.toLong()
            }.also { vocab = it }

    override fun voices(): List<KokoroVoice> =
        if (assets.available()) {
            assets.open("voices.txt").bufferedReader().useLines { rows -> rows.map(::KokoroVoice).toList() }
        } else {
            emptyList()
        }

    private fun table(name: String): List<Pair<String, String>> =
        assets.open(name).bufferedReader().useLines { rows ->
            rows.map { it.substringBefore('\t') to it.substringAfter('\t') }.toList()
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
        input: KokoroInput,
        voice: ByteBuffer,
        speed: Float,
    ): KokoroAudio {
        val env = environment ?: throw UnsupportedPronunciation()
        val model = session ?: throw UnsupportedPronunciation()
        val count = input.ids.size.toLong()
        val style = FloatArray(256)
        val row = (input.ids.size - 2).coerceIn(0, 509)
        val rows = voice.asFloatBuffer()
        rows.position(row * style.size)
        rows.get(style)
        val ids = LongBuffer.wrap(input.ids)
        val embedding = FloatBuffer.wrap(style)
        val rate = FloatBuffer.wrap(floatArrayOf(speed))
        val output =
            OnnxTensor.createTensor(env, ids, longArrayOf(1, count)).use { tokens ->
                synthesize(model, env, tokens, embedding, rate)
            }
        return output.use { alignKokoro(input, readOutput(it, count.toInt())) }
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
                model.run(mapOf("input_ids" to tokens, "style" to embedding, "speed" to speed))
            }
        }

    private fun readOutput(
        outputs: OrtSession.Result,
        count: Int,
    ): KokoroOutput {
        val pcm = (outputs.get("waveform").orElseThrow() as OnnxTensor).floatBuffer
        val duration = (outputs.get("duration").orElseThrow() as OnnxTensor).longBuffer
        require(pcm.remaining() <= KOKORO_RATE * 45 && duration.remaining() == count)
        return KokoroOutput(FloatArray(pcm.remaining()).also(pcm::get), LongArray(count).also(duration::get))
    }

    @Synchronized
    override fun close() {
        val opened = session
        session = null
        environment = null
        americanLexicon = null
        britishLexicon = null
        vocab = null
        opened?.close()
    }
}
