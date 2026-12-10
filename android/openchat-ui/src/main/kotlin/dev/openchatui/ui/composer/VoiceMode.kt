package dev.openchatui.ui.composer

import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.openchatui.core.ChatSession
import dev.openchatui.core.ChatSessionCommand
import dev.openchatui.models.MessageFeedback
import dev.openchatui.models.MessageRole
import dev.openchatui.ui.conversation.MarkdownPlainText
import dev.openchatui.ui.foundation.OpenChatIcons
import dev.openchatui.ui.foundation.VoiceInteractionProvider
import kotlin.math.min
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Decides when someone has finished speaking from microphone levels: after they've said something,
 * a pause of [pauseMillis] ends the turn. A turn also ends after [longestTurnMillis].
 */
public class VoiceTurnDetector(
    private val speechLevel: Double = 0.18,
    private val silenceLevel: Double = 0.08,
    private val pauseMillis: Long = 1_200,
    private val longestTurnMillis: Long = 60_000,
) {
    public var heardSpeech: Boolean = false
        private set
    private var startedAt: Long? = null
    private var quietSince: Long? = null

    /** Feeds one level reading taken at [nowMillis]. Returns `true` once the turn is over. */
    public fun update(level: Double, nowMillis: Long): Boolean {
        val start = startedAt ?: nowMillis.also { startedAt = it }
        when {
            level >= speechLevel -> {
                heardSpeech = true
                quietSince = null
            }
            level < silenceLevel -> if (heardSpeech) {
                val quiet = quietSince ?: nowMillis.also { quietSince = it }
                if (nowMillis - quiet >= pauseMillis) return true
            }
            else -> quietSince = null
        }
        return heardSpeech && nowMillis - start >= longestTurnMillis
    }
}

/** Turn-based voice mode: listen until a pause, send what was said, read the reply aloud, listen again. */
internal class VoiceModeController(
    private val voice: VoiceInteractionProvider,
    private val session: ChatSession,
    private val onFailure: (String) -> Unit,
) {
    enum class Phase { Starting, Listening, Transcribing, WaitingForReply, Speaking, Muted }

    var phase: Phase by mutableStateOf(Phase.Starting)
        private set
    var isMicMuted: Boolean by mutableStateOf(false)
    var isSpeakerOn: Boolean by mutableStateOf(true)
        private set
    private val startedAt = System.currentTimeMillis()
    private var loop: Job? = null

    val inputLevel: Double
        get() = voice.inputLevel

    fun toggleSpeaker() {
        isSpeakerOn = !isSpeakerOn
        if (!isSpeakerOn) voice.stopSpeaking()
    }

    fun start(scope: CoroutineScope) {
        loop = scope.launch { run() }
    }

    /** Stops listening and speaking. Returns how long the voice chat lasted, in milliseconds. */
    fun end(): Long {
        loop?.cancel()
        loop = null
        if (voice.isRecording) voice.cancelRecording()
        voice.stopSpeaking()
        return System.currentTimeMillis() - startedAt
    }

    private suspend fun CoroutineScope.run() {
        while (isActive) {
            if (isMicMuted) {
                phase = Phase.Muted
                delay(200)
                continue
            }
            phase = Phase.Listening
            voice.startRecording()
            if (!voice.isRecording) {
                onFailure("Voice mode can't use the microphone. Check access in Settings.")
                return
            }
            val detector = VoiceTurnDetector()
            var turnEnded = false
            while (isActive && !isMicMuted && !turnEnded) {
                delay(100)
                turnEnded = detector.update(voice.inputLevel, System.currentTimeMillis())
            }
            if (!isActive || isMicMuted) {
                voice.cancelRecording()
                continue
            }
            phase = Phase.Transcribing
            val text = voice.stopRecordingAndTranscribe()?.trim()
            if (text.isNullOrEmpty()) continue
            phase = Phase.WaitingForReply
            session.send(ChatSessionCommand.SendMessage(text))
            delay(300)
            while (session.isGenerating.value && isActive) delay(150)
            if (!isActive) return
            val reply = session.conversation.value.messages.lastOrNull { it.role == MessageRole.Assistant }
            if (isSpeakerOn && reply != null && reply.text.isNotEmpty()) {
                phase = Phase.Speaking
                voice.readAloud(MarkdownPlainText.from(reply.text), reply.id)
                while (voice.isSpeaking && isActive) delay(150)
            }
        }
    }
}

/** The composer in voice mode: a large mic button in the middle, then +, the model, the speaker toggle, and End. */
@Composable
internal fun VoiceModeBar(
    controller: VoiceModeController,
    onEnd: () -> Unit,
    plusMenu: @Composable () -> Unit,
    modelChip: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        FilledTonalIconButton(
            onClick = { controller.isMicMuted = !controller.isMicMuted },
            modifier = Modifier.size(72.dp).semantics {
                contentDescription = if (controller.isMicMuted) "Turn microphone on" else "Turn microphone off"
            },
        ) {
            when (controller.phase) {
                VoiceModeController.Phase.Muted -> Icon(OpenChatIcons.MicOff, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(28.dp))
                VoiceModeController.Phase.Starting, VoiceModeController.Phase.Transcribing, VoiceModeController.Phase.WaitingForReply ->
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)
                VoiceModeController.Phase.Speaking -> Icon(OpenChatIcons.Voice, contentDescription = null, modifier = Modifier.size(28.dp))
                VoiceModeController.Phase.Listening -> VoiceLevelBars { controller.inputLevel }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            plusMenu()
            modelChip()
            Spacer(Modifier.weight(1f))
            FilledTonalIconButton(onClick = controller::toggleSpeaker, modifier = Modifier.size(40.dp)) {
                Icon(
                    if (controller.isSpeakerOn) OpenChatIcons.Speaker else OpenChatIcons.SpeakerOff,
                    contentDescription = if (controller.isSpeakerOn) "Mute replies" else "Read replies aloud",
                    modifier = Modifier.size(20.dp),
                )
            }
            FilledIconButton(onClick = onEnd, modifier = Modifier.size(40.dp)) {
                Icon(OpenChatIcons.Close, contentDescription = "End voice mode", modifier = Modifier.size(20.dp))
            }
        }
    }
}

/** Five bars that follow the microphone level. The outer bars move less, so the meter reads as a voice shape. */
@Composable
internal fun VoiceLevelBars(level: () -> Double) {
    val weights = remember { listOf(0.45, 0.75, 1.0, 0.75, 0.45) }
    var smoothed by remember { mutableDoubleStateOf(0.0) }
    var time by remember { mutableDoubleStateOf(0.0) }
    LaunchedEffect(Unit) {
        while (true) {
            withInfiniteAnimationFrameMillis { time = it / 1000.0 }
            smoothed = smoothed * 0.6 + level() * 0.4
        }
    }
    val color = MaterialTheme.colorScheme.onSecondaryContainer
    Row(Modifier.height(26.dp).clearAndSetSemantics {}, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        weights.forEachIndexed { index, weight ->
            val wobble = (sin(time * 9 + index * 1.3) + 1) / 2
            val height = 5 + 21 * weight * min(1.0, smoothed * (0.75 + 0.25 * wobble))
            Box(Modifier.width(4.dp).height(height.dp).background(color, CircleShape))
        }
    }
}

/** "Voice chat ended 31s" with thumbs for the last reply, shown above the composer after voice mode. */
@Composable
internal fun VoiceChatEndedPill(durationMillis: Long, feedback: MessageFeedback?, onFeedback: (MessageFeedback?) -> Unit) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 2.dp) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(OpenChatIcons.Voice, contentDescription = null, modifier = Modifier.size(16.dp))
            Text("Voice chat ended", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 6.dp))
            Text(
                VoiceChatDuration.text(durationMillis),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 6.dp, end = 4.dp),
            )
            IconButton(onClick = { onFeedback(if (feedback == MessageFeedback.Positive) null else MessageFeedback.Positive) }) {
                Icon(
                    if (feedback == MessageFeedback.Positive) OpenChatIcons.ThumbUpFilled else OpenChatIcons.ThumbUp,
                    contentDescription = "Good voice chat",
                    modifier = Modifier.size(20.dp),
                )
            }
            IconButton(onClick = { onFeedback(if (feedback == MessageFeedback.Negative) null else MessageFeedback.Negative) }) {
                Icon(
                    if (feedback == MessageFeedback.Negative) OpenChatIcons.ThumbDownFilled else OpenChatIcons.ThumbDown,
                    contentDescription = "Bad voice chat",
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

/** Voice chat lengths: seconds under a minute, then minutes and seconds. */
public object VoiceChatDuration {
    public fun text(durationMillis: Long): String {
        val seconds = maxOf(0L, Math.round(durationMillis / 1000.0))
        return if (seconds < 60) "${seconds}s" else "${seconds / 60}m ${seconds % 60}s"
    }
}
