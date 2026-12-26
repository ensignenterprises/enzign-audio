package com.ensignenterprises.audio.reader.voices

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

internal enum class VoiceTask(
    val label: String,
) {
    RECORDING("Recording"),
    IMPORTING("Reading the recording…"),
    LISTENING("Playing your recording"),
    MATCHING("Matching the voice…"),
    PREVIEWING("Playing the preview"),
    SAVING("Saving…"),
}

/**
 * One custom voice being made. [solo] runs a block while nothing else makes sound, and
 * returns false if something else interrupted it. Closing drops the recording.
 */
@Suppress("TooManyFunctions")
internal class VoiceDraft(
    private val scope: CoroutineScope,
    private val studio: VoiceStudio,
    private val solo: suspend (suspend () -> Unit) -> Boolean,
    private val onSaved: (CustomVoice) -> Unit,
) {
    var task by mutableStateOf<VoiceTask?>(null)
        private set
    var elapsed by mutableFloatStateOf(0f)
        private set
    var clip by mutableStateOf<VoiceClip?>(null)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var name by mutableStateOf("")
        private set

    private var pack: ByteArray? = null
    private var job: Job? = null

    @Volatile
    private var stopping = false

    fun rename(value: String) {
        name = value.take(MAX_VOICE_NAME)
    }

    fun explain(text: String) {
        message = text
    }

    fun record() =
        run(VoiceTask.RECORDING) {
            replace(null)
            stopping = false
            elapsed = 0f
            var recorded: VoiceClip? = null
            val finished =
                solo {
                    recorded =
                        studio.record { seconds ->
                            elapsed = seconds
                            !stopping
                        }
                }
            if (!finished) throw VoiceProblem("Recording was interrupted. Try again.")
            replace(recorded)
        }

    fun import(open: suspend () -> Unit) = run(VoiceTask.IMPORTING) { open() }

    /** Decodes an imported file off the main thread. Call it from the action given to [import]. */
    suspend fun consume(read: () -> VoiceClip) {
        val imported = runInterruptible(Dispatchers.IO) { read() }.checked()
        replace(imported)
        if (imported.shortened) message = "Using the first $MAX_CLIP_SECONDS seconds."
    }

    fun listen() =
        run(VoiceTask.LISTENING) {
            clip?.let { solo { studio.listen(it) } }
        }

    fun preview() =
        run(VoiceTask.MATCHING) {
            val ready = matched()
            task = VoiceTask.PREVIEWING
            solo { studio.preview(ready) }
        }

    fun save() =
        run(VoiceTask.MATCHING) {
            if (voiceName(name).isEmpty()) throw VoiceProblem("Give this voice a name.")
            val ready = matched()
            task = VoiceTask.SAVING
            val voice = studio.save(name, ready)
            replace(null)
            onSaved(voice)
        }

    /** Finishes a recording and keeps it, or stops whatever is playing. */
    fun stop() {
        if (task == VoiceTask.RECORDING) stopping = true else job?.cancel()
    }

    /** The app went to the background: never keep listening there. */
    fun interrupt() {
        if (task == VoiceTask.RECORDING) {
            job?.cancel()
            message = "Recording was interrupted. Try again."
        } else if (task == VoiceTask.LISTENING || task == VoiceTask.PREVIEWING) {
            job?.cancel()
        }
    }

    fun close() {
        job?.cancel()
        replace(null)
    }

    private fun replace(next: VoiceClip?) {
        clip = next
        pack = null
    }

    private suspend fun matched(): ByteArray {
        val source = clip ?: throw VoiceProblem("Record or import a voice first.")
        return pack ?: studio.encode(source).also { pack = it }
    }

    private fun run(
        next: VoiceTask,
        work: suspend () -> Unit,
    ) {
        // A cancelled task still owns the device until it has completed.
        if (job?.isCompleted == false) return
        message = null
        task = next
        job =
            scope.launch {
                try {
                    work()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (problem: VoiceProblem) {
                    message = problem.message
                } catch (_: Exception) {
                    message = failure(task)
                } catch (_: LinkageError) {
                    message = "Custom voices aren’t available on this device."
                } finally {
                    task = null
                }
            }
    }

    private fun failure(task: VoiceTask?): String =
        when (task) {
            VoiceTask.RECORDING -> "The microphone isn’t available. Check that it’s connected and allowed in settings."
            VoiceTask.IMPORTING -> "Couldn’t read that file."
            VoiceTask.LISTENING -> "Couldn’t play the recording."
            VoiceTask.PREVIEWING -> "Couldn’t play the preview. Try again."
            VoiceTask.SAVING -> "Couldn’t save this voice. Check your free space and try again."
            VoiceTask.MATCHING, null -> "Couldn’t match this voice. Try again."
        }
}
