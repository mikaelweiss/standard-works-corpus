package dev.openchatui.voice

import kotlin.math.log10
import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import dev.openchatui.models.ChatError
import dev.openchatui.models.OpenChatLog
import dev.openchatui.ui.foundation.RuntimePermissionRequester
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Plays synthesized speech. Swappable so [VoiceController] can be tested without audio hardware. */
public interface AudioPlaying {
    /** Plays the audio and returns when playback ends or is stopped. */
    public suspend fun play(speech: SynthesizedSpeech)

    public fun stop()
}

/** Records microphone audio. Swappable so [VoiceController] can be tested without audio hardware. */
public interface AudioRecording {
    /** Asks for microphone access if needed, then starts recording. */
    public suspend fun start()

    /** Stops recording and returns the captured audio. */
    public fun stop(): AudioInput

    /** Stops recording and discards the audio. */
    public fun cancel()

    /** Current microphone loudness from 0 (silence) to 1, for level meters and turn detection. */
    public val inputLevel: Double get() = 0.0
}

private val log = OpenChatLog("Voice.Audio")

private fun extension(mimeType: String): String = when (mimeType.lowercase()) {
    "audio/wav", "audio/x-wav", "audio/wave" -> "wav"
    "audio/ogg" -> "ogg"
    "audio/mp4", "audio/m4a", "audio/aac" -> "m4a"
    else -> "mp3"
}

/** Plays speech with `MediaPlayer` from a temporary file in the cache directory. */
public class SystemAudioPlayer(context: Context) : AudioPlaying {
    private val context = context.applicationContext
    private var player: MediaPlayer? = null
    private var finished: CompletableDeferred<Unit>? = null

    override suspend fun play(speech: SynthesizedSpeech) {
        val file = withContext(Dispatchers.IO) {
            File(context.cacheDir, "openchat-speech-${UUID.randomUUID()}.${extension(speech.mimeType)}").also { it.writeBytes(speech.data) }
        }
        val done = CompletableDeferred<Unit>()
        try {
            withContext(Dispatchers.Main) {
                stop()
                finished = done
                val created = MediaPlayer()
                player = created
                created.setAudioAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
                )
                created.setOnCompletionListener { done.complete(Unit) }
                created.setOnErrorListener { _, what, extra ->
                    done.completeExceptionally(ChatError(ChatError.Kind.Unknown, "Playback failed: $what/$extra"))
                    true
                }
                try {
                    created.setDataSource(file.absolutePath)
                    created.prepare()
                    created.start()
                } catch (error: IOException) {
                    throw ChatError(ChatError.Kind.InvalidResponse, "Speech audio couldn't be played: $error", cause = error)
                }
            }
            done.await()
        } finally {
            withContext(Dispatchers.Main + kotlinx.coroutines.NonCancellable) { release() }
            file.delete()
        }
    }

    override fun stop() {
        finished?.complete(Unit)
        finished = null
        release()
    }

    private fun release() {
        player?.let {
            try {
                it.stop()
            } catch (_: IllegalStateException) {
                // Not started yet; releasing is enough.
            }
            it.release()
        }
        player = null
    }
}

/** Records AAC audio in an MPEG-4 container with `MediaRecorder`. Needs the microphone permission. */
public class SystemAudioRecorder(context: Context, private val permissions: RuntimePermissionRequester? = null) : AudioRecording {
    private val context = context.applicationContext
    private var recorder: MediaRecorder? = null
    private var file: File? = null

    override suspend fun start() {
        ensureMicrophone(context, permissions)
        withContext(Dispatchers.Main) {
            cancel()
            val output = File(context.cacheDir, "openchat-dictation-${UUID.randomUUID()}.m4a")
            val created = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else legacyRecorder()
            try {
                created.setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                created.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                created.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                created.setAudioSamplingRate(44_100)
                created.setAudioEncodingBitRate(96_000)
                created.setOutputFile(output.absolutePath)
                created.prepare()
                created.start()
            } catch (error: IOException) {
                created.release()
                throw ChatError(ChatError.Kind.Unknown, "Recorder failed to start: $error", cause = error)
            } catch (error: IllegalStateException) {
                created.release()
                throw ChatError(ChatError.Kind.Unknown, "Recorder failed to start: $error", cause = error)
            }
            recorder = created
            file = output
        }
    }

    @Suppress("DEPRECATION")
    private fun legacyRecorder(): MediaRecorder = MediaRecorder()

    /** The loudest sample since the last reading, as a level from 0 to 1. */
    override val inputLevel: Double
        get() {
            val amplitude = try {
                recorder?.maxAmplitude ?: return 0.0
            } catch (_: IllegalStateException) {
                return 0.0
            }
            if (amplitude <= 0) return 0.0
            return normalizedLevel(20 * log10(amplitude / 32_767.0))
        }

    public companion object {
        /** Maps a level in dBFS to 0...1, treating -50 dB and below as silence. */
        public fun normalizedLevel(decibels: Double): Double = ((decibels + 50) / 50).coerceIn(0.0, 1.0)
    }

    override fun stop(): AudioInput {
        val active = recorder ?: throw ChatError(ChatError.Kind.InvalidRequest, "Recording wasn't started")
        val output = file
        recorder = null
        file = null
        try {
            active.stop()
        } catch (error: RuntimeException) {
            // Stopping right after starting captures nothing, which MediaRecorder reports this way.
            log.debug("Recorder stopped without audio: $error")
            active.release()
            output?.delete()
            return AudioInput(ByteArray(0), "dictation.m4a", "audio/mp4")
        }
        active.release()
        val data = output?.let {
            try {
                it.readBytes()
            } catch (error: IOException) {
                log.error("Reading the recording failed: $error")
                null
            } finally {
                it.delete()
            }
        } ?: ByteArray(0)
        return AudioInput(data, "dictation.m4a", "audio/mp4")
    }

    override fun cancel() {
        recorder?.let {
            try {
                it.stop()
            } catch (_: RuntimeException) {
                // Nothing recorded yet.
            }
            it.release()
        }
        recorder = null
        file?.delete()
        file = null
    }
}
