package dev.openchatui.core

import dev.openchatui.models.ApprovalDecision
import dev.openchatui.models.ApprovalPolicy
import dev.openchatui.models.ArtifactItem
import dev.openchatui.models.ArtifactKind
import dev.openchatui.models.ChatAttachment
import dev.openchatui.models.ChatConversation
import dev.openchatui.models.ChatError
import dev.openchatui.models.ChatItem
import dev.openchatui.models.ChatStreamEvent
import dev.openchatui.models.FinishReason
import dev.openchatui.models.ItemStatus
import dev.openchatui.models.MessageItem
import dev.openchatui.models.MessagePart
import dev.openchatui.models.MessageRole
import dev.openchatui.models.OpenChatLog
import dev.openchatui.models.ReasoningItem
import dev.openchatui.models.TokenUsage
import dev.openchatui.models.ToolApprovalState
import dev.openchatui.models.ToolCallItem
import dev.openchatui.models.ToolOrigin
import dev.openchatui.models.ToolResultItem
import dev.openchatui.models.message
import dev.openchatui.models.text
import dev.openchatui.models.toolCall
import dev.openchatui.models.toolResult
import dev.openchatui.transports.ChatRequest
import dev.openchatui.transports.ChatTransport
import dev.openchatui.transports.HistoryMode
import dev.openchatui.transports.ResumableChatTransport
import java.time.Instant
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Headless state for one conversation. Views collect its [StateFlow]s and dispatch
 * [ChatSessionCommand]s; streaming, the tool loop, and approval gates all live here.
 *
 * All state changes run on [scope]'s dispatcher, which must run one coroutine at a time (for
 * example `viewModelScope`, which uses `Dispatchers.Main.immediate`). Responses stream in child
 * jobs of [scope], so cancelling the scope stops them.
 */
public class ChatSession(
    private val scope: CoroutineScope,
    conversation: ChatConversation = ChatConversation(),
    private val transport: ChatTransport,
    configuration: ChatSessionConfiguration,
    /** Registered capabilities. Changes apply to the next request. */
    public var capabilities: CapabilityRegistry = CapabilityRegistry(),
    private val store: ConversationStore? = null,
) {
    private val conversationState = MutableStateFlow(
        if (conversation.modelId == null) conversation.copy(modelId = configuration.model) else conversation,
    )
    public val conversation: StateFlow<ChatConversation> = conversationState.asStateFlow()

    private val configurationState = MutableStateFlow(configuration)
    public val configuration: StateFlow<ChatSessionConfiguration> = configurationState.asStateFlow()

    private val generatingState = MutableStateFlow(false)
    public val isGenerating: StateFlow<Boolean> = generatingState.asStateFlow()

    private val errorState = MutableStateFlow<ChatError?>(null)

    /** Show `lastError.value?.userMessage` only. The diagnostic message goes to logs. */
    public val lastError: StateFlow<ChatError?> = errorState.asStateFlow()

    private val alwaysAllowedState = MutableStateFlow<Set<String>>(emptySet())

    /** Tools the person chose "Always allow" for during this session. */
    public val alwaysAllowedTools: StateFlow<Set<String>> = alwaysAllowedState.asStateFlow()

    /** Composer text. */
    public val draft: MutableStateFlow<String> = MutableStateFlow("")

    /** Called after the conversation changes, so a workspace can keep its list in sync. */
    public var onConversationChange: ((ChatConversation) -> Unit)? = null

    private var generationJob: Job? = null

    /** Item count when the last response completed; stateful requests send only later items. */
    private var statefulCursor: Int? = null
    private val log = OpenChatLog("ChatSession")
    private val blockParser = MarkdownBlockParser()

    /** Set by `detach` so the interrupted stream leaves its background run untouched. */
    private var detachRequested = false

    /** The scope's dispatcher; commands hop onto it so every state change happens there. */
    private val confinement: CoroutineContext = scope.coroutineContext[ContinuationInterceptor] ?: EmptyCoroutineContext

    private var current: ChatConversation
        get() = conversationState.value
        set(value) {
            conversationState.value = value
        }

    private var items: List<ChatItem>
        get() = current.items
        set(value) {
            current = current.copy(items = value)
        }

    private val config: ChatSessionConfiguration
        get() = configurationState.value

    // Derived state

    /** Tool calls waiting for the person to allow or decline them. */
    public val pendingApprovals: List<ToolCallItem>
        get() = items.mapNotNull { it.toolCall }.filter { it.approval == ToolApprovalState.Pending }

    /** Items the UI should render. Reasoning with nothing to show is never included. */
    public val visibleItems: List<ChatItem>
        get() = items.filter { it !is ReasoningItem || it.hasVisibleContent }

    /** Artifacts and files across the conversation, newest first. */
    public val activityItems: List<ArtifactItem>
        get() = items.withIndex()
            .mapNotNull { (offset, item) -> (item as? ArtifactItem)?.let { offset to it } }
            .sortedWith(compareByDescending<Pair<Int, ArtifactItem>> { it.second.createdAt }.thenByDescending { it.first })
            .map { it.second }

    public val files: List<ArtifactItem>
        get() = activityItems.filter { it.kind == ArtifactKind.File }

    private val resumable: ResumableChatTransport?
        get() = transport as? ResumableChatTransport

    /** Whether new responses run as background runs whose IDs are saved for re-attaching. */
    private val tracksBackgroundRuns: Boolean
        get() = config.backgroundRuns && resumable != null && !current.isIncognito

    /** Server-side tool calls waiting for a decision. Their run stays open until they're answered. */
    private val hasPendingServerApprovals: Boolean
        get() = pendingApprovals.any { it.origin != ToolOrigin.Client }

    // Commands

    /** Dispatches a command without waiting for it to finish. */
    public fun send(command: ChatSessionCommand) {
        scope.launch { perform(command) }
    }

    /** Runs a command and waits until it, including any generation it starts, is done. */
    public suspend fun perform(command: ChatSessionCommand): Unit = withContext(confinement) {
        when (command) {
            is ChatSessionCommand.SendMessage -> sendMessage(command.text, command.attachments)
            ChatSessionCommand.StopGeneration -> stopGeneration()
            ChatSessionCommand.Detach -> detach()
            ChatSessionCommand.ResumeIfNeeded -> resumeIfNeeded()
            ChatSessionCommand.Regenerate -> {
                val index = items.indexOfLast { it.message?.role == MessageRole.User }
                if (generatingState.value || index < 0) return@withContext
                truncate(after = index)
                generate(resumingTools = false)
            }
            is ChatSessionCommand.ResolveApproval -> resolveApproval(command.callId, command.decision)
            is ChatSessionCommand.SetFeedback -> {
                val index = indexOfItem(command.messageId) ?: return@withContext
                val message = items[index] as? MessageItem ?: return@withContext
                replaceItem(index, message.copy(feedback = command.feedback))
                persist()
            }
            is ChatSessionCommand.RenameArtifact -> {
                val title = command.title.trim()
                if (title.isEmpty()) return@withContext
                val index = indexOfItem(command.id) ?: return@withContext
                val artifact = items[index] as? ArtifactItem ?: return@withContext
                replaceItem(index, artifact.copy(title = title))
                persist()
            }
            is ChatSessionCommand.SetModel -> {
                configurationState.value = config.copy(model = command.model)
                current = current.copy(modelId = command.model)
                notifyChange()
            }
            is ChatSessionCommand.SetReasoningEffort -> {
                configurationState.value = config.copy(reasoningEffort = command.effort)
                current = current.copy(reasoningEffort = command.effort)
                notifyChange()
            }
            is ChatSessionCommand.EditAndResend -> {
                if (generatingState.value) return@withContext
                val index = indexOfItem(command.messageId) ?: return@withContext
                val message = items[index] as? MessageItem ?: return@withContext
                if (message.role != MessageRole.User) return@withContext
                replaceItem(index, message.copy(parts = message.parts.filter { it.text == null } + MessagePart.Text(command.text)))
                truncate(after = index)
                generate(resumingTools = false)
            }
            is ChatSessionCommand.SetSkillEnabled -> {
                val skills = config.skills
                if (skills.none { it.id == command.id }) return@withContext
                configurationState.value = config.copy(
                    skills = skills.map { if (it.id == command.id) it.copy(isEnabled = command.enabled) else it },
                )
            }
            ChatSessionCommand.DismissError -> {
                errorState.value = null
            }
        }
    }

    // Background runs

    /** Stops the response on this device and, for a background run, on the server too. */
    private suspend fun stopGeneration() {
        val runId = current.activeRunId
        val job = generationJob
        job?.cancel()
        job?.join()
        if (runId == null) return
        resumable?.let { resumable ->
            try {
                resumable.cancel(runId)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                log.error("Cancelling background run failed: ${ChatError.wrap(error).diagnosticMessage}")
            }
        }
        // A detached run has no local job, so settle what it left here.
        if (current.activeRunId != null) {
            clearActiveRun()
            settleInterruptedRun()
        }
        persist()
    }

    /** Stops listening to a background run without stopping it, so [resumeIfNeeded] can pick it up. */
    private suspend fun detach() {
        if (!generatingState.value || current.activeRunId == null || resumable == null) return
        val job = generationJob ?: return
        detachRequested = true
        job.cancel()
        job.join()
        persist()
    }

    /**
     * Re-attaches to the conversation's background run, if one is still in progress.
     *
     * Already-applied events are skipped using `lastEventSequence`, so text is never duplicated.
     * A run the server no longer knows about is cleared without showing an error.
     */
    public suspend fun resumeIfNeeded(): Unit = withContext(confinement) {
        if (generatingState.value) return@withContext
        val runId = current.activeRunId ?: return@withContext
        val resumable = resumable ?: return@withContext
        // The run is paused on the server until every server-side approval is answered.
        if (hasPendingServerApprovals) return@withContext
        val afterSequence = current.lastEventSequence
        runGeneration { runLoop(resumingTools = false, resume = ResumePoint(runId, afterSequence, resumable)) }
    }

    /**
     * Replaces the conversation with a newer copy, for example one a server sync wrote to the store.
     * Ignored while generating. The composer draft is kept.
     */
    public fun sync(from: ChatConversation) {
        if (from.id != current.id || generatingState.value || from == current) return
        if (from.items != current.items || from.previousResponseId != current.previousResponseId) {
            statefulCursor = null
        }
        current = from
        notifyChange()
    }

    private fun clearActiveRun() {
        current = current.copy(activeRunId = null, lastEventSequence = null)
    }

    /** Marks what an abandoned run left behind as incomplete and closes its open tool calls. */
    private fun settleInterruptedRun() {
        val accumulator = ResponseAccumulator(startIndex = interruptedRunStartIndex(), model = config.model)
        finalizeResponse(accumulator, ResponseOutcome.Cancelled)
        items = items.map { item ->
            if (item is ToolCallItem && item.origin != ToolOrigin.Client && item.approval == ToolApprovalState.Pending) {
                item.copy(approval = ToolApprovalState.Declined)
            } else {
                item
            }
        }
        closeUnansweredToolCalls(stopped = true)
    }

    /** A detached run is superseded by a new request: stop it on the server and settle what it left. */
    private suspend fun abandonDetachedRun() {
        val runId = current.activeRunId ?: return
        clearActiveRun()
        settleInterruptedRun()
        val resumable = resumable ?: return
        try {
            resumable.cancel(runId)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            log.error("Cancelling superseded background run failed: ${ChatError.wrap(error).diagnosticMessage}")
        }
    }

    /** The server no longer has the run. Prefer a newer stored copy; otherwise keep what arrived. */
    private suspend fun recoverExpiredRun(runId: String) {
        log.info("Background run is no longer available; clearing it")
        clearActiveRun()
        val stored = store?.let { store ->
            try {
                store.loadConversation(current.id)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
        }
        if (stored != null && stored.activeRunId != runId) {
            if (stored.items != items) statefulCursor = null
            current = stored.copy(activeRunId = null, lastEventSequence = null)
            return
        }
        settleInterruptedRun()
    }

    private suspend fun sendMessage(text: String, attachments: List<ChatAttachment>) {
        val trimmed = text.trim()
        if (generatingState.value || (trimmed.isEmpty() && attachments.isEmpty())) return
        abandonDetachedRun()
        // A new message implicitly declines anything still waiting for approval.
        closeUnansweredToolCalls(stopped = false)
        val parts = mutableListOf<MessagePart>()
        if (trimmed.isNotEmpty()) parts.add(MessagePart.Text(trimmed))
        for (attachment in attachments) {
            parts.add(
                when (attachment.kind) {
                    ChatAttachment.Kind.Image -> MessagePart.Image(attachment)
                    ChatAttachment.Kind.File -> MessagePart.File(attachment)
                    ChatAttachment.Kind.Audio -> MessagePart.Audio(attachment)
                },
            )
        }
        items = items + MessageItem(role = MessageRole.User, parts = parts)
        if (current.title == ChatConversation.UNTITLED && trimmed.isNotEmpty()) {
            current = current.copy(title = ChatConversation.suggestedTitle(trimmed))
        }
        current = current.copy(updatedAt = Instant.now())
        draft.value = ""
        generate(resumingTools = false)
    }

    private suspend fun resolveApproval(callId: String, decision: ApprovalDecision) {
        val index = items.indexOfFirst { it is ToolCallItem && it.callId == callId && it.approval == ToolApprovalState.Pending }
        if (index < 0) return
        val call = (items[index] as ToolCallItem).copy(
            approval = when (decision) {
                ApprovalDecision.AllowOnce -> ToolApprovalState.AllowedOnce
                ApprovalDecision.AllowAlways -> ToolApprovalState.AllowedAlways
                ApprovalDecision.Decline -> ToolApprovalState.Declined
            },
        )
        if (decision == ApprovalDecision.AllowAlways) {
            alwaysAllowedState.value = alwaysAllowedState.value + call.name
        }
        replaceItem(index, call)
        val decided = mutableListOf(call.callId)
        // "Always allow" also covers other pending calls to the same tool.
        if (decision == ApprovalDecision.AllowAlways) {
            items = items.map { item ->
                if (item is ToolCallItem && item.approval == ToolApprovalState.Pending && item.name == call.name) {
                    decided.add(item.callId)
                    item.copy(approval = ToolApprovalState.AllowedAlways)
                } else {
                    item
                }
            }
        }
        val runId = current.activeRunId
        val resumable = resumable
        if (call.origin != ToolOrigin.Client && runId != null && resumable != null) {
            forwardRemoteApprovals(decided, decision, runId, resumable)
            return
        }
        if (pendingApprovals.isEmpty()) {
            generate(resumingTools = true)
        } else {
            notifyChange()
        }
    }

    /** Sends decisions for server-side tool calls, then re-attaches once nothing is left to decide. */
    private suspend fun forwardRemoteApprovals(
        callIds: List<String>,
        decision: ApprovalDecision,
        runId: String,
        transport: ResumableChatTransport,
    ) {
        persist()
        val remoteIds = items.mapNotNullTo(mutableSetOf()) { item ->
            (item as? ToolCallItem)?.takeIf { it.origin != ToolOrigin.Client && it.callId in callIds }?.callId
        }
        try {
            for (callId in callIds) {
                if (callId in remoteIds) transport.resolveApproval(runId, callId, decision)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val chatError = ChatError.wrap(error)
            log.error("Forwarding approval failed: ${chatError.diagnosticMessage}")
            // Put the calls back so the person can answer again.
            items = items.map { item ->
                if (item is ToolCallItem && item.callId in remoteIds) item.copy(approval = ToolApprovalState.Pending) else item
            }
            errorState.value = chatError
            persist()
            return
        }
        if (pendingApprovals.isEmpty()) {
            resumeIfNeeded()
        }
    }

    // Generation loop

    private suspend fun generate(resumingTools: Boolean) {
        if (generatingState.value) return
        abandonDetachedRun()
        runGeneration { runLoop(resumingTools = resumingTools, resume = null) }
    }

    /**
     * Runs [body] in a child job of [scope] that `stopGeneration` and `detach` can cancel, and waits
     * for it. The job settles state and saves even when cancelled, so joining it observes the result.
     */
    private suspend fun runGeneration(body: suspend () -> Unit) {
        generatingState.value = true
        errorState.value = null
        detachRequested = false
        lateinit var job: Job
        job = scope.launch(confinement, start = CoroutineStart.LAZY) {
            try {
                body()
            } finally {
                withContext(NonCancellable) { finishGeneration(job) }
            }
        }
        generationJob = job
        job.join()
        // A job cancelled before it started (its scope was cancelled) never ran its cleanup.
        if (generationJob === job) withContext(NonCancellable) { finishGeneration(job) }
    }

    private suspend fun finishGeneration(job: Job) {
        if (generationJob !== job) return
        generationJob = null
        detachRequested = false
        generatingState.value = false
        persist()
    }

    /** Where a resumed background run picks up. */
    private class ResumePoint(val runId: String, val afterSequence: Int?, val transport: ResumableChatTransport)

    private sealed interface ResponseOutcome {
        data class Completed(val toolCalls: List<ToolCallItem>) : ResponseOutcome

        /** Stopped by the person. */
        data object Cancelled : ResponseOutcome

        /** This device stopped listening; the background run continues on the server. */
        data object Detached : ResponseOutcome

        /** The connection dropped during a background run, which may still be running. */
        data class Disconnected(val error: ChatError) : ResponseOutcome

        /** The server no longer has the background run being resumed. */
        data class RunExpired(val runId: String) : ResponseOutcome

        data class Failed(val error: ChatError) : ResponseOutcome
    }

    private suspend fun runLoop(resumingTools: Boolean, resume: ResumePoint?) {
        var iterations = 0
        if (resumingTools) {
            executeReadyToolCalls()
            iterations = 1
        }
        var resumePoint = resume
        while (currentCoroutineContext().isActive) {
            val outcome = streamResponse(resumePoint)
            resumePoint = null
            when (outcome) {
                ResponseOutcome.Cancelled -> {
                    closeUnansweredToolCalls(stopped = true)
                    return
                }
                ResponseOutcome.Detached -> return
                is ResponseOutcome.Disconnected -> {
                    log.error("Background run stream dropped: ${outcome.error.diagnosticMessage}")
                    errorState.value = outcome.error
                    return
                }
                is ResponseOutcome.RunExpired -> {
                    recoverExpiredRun(outcome.runId)
                    return
                }
                is ResponseOutcome.Failed -> {
                    log.error("Response failed: ${outcome.error.diagnosticMessage}")
                    errorState.value = outcome.error
                    closeUnansweredToolCalls(stopped = true)
                    return
                }
                is ResponseOutcome.Completed -> {
                    // Calls the server already answered never run here.
                    val answered = answeredCallIds()
                    val clientCalls = outcome.toolCalls.filter { it.origin == ToolOrigin.Client && it.callId !in answered }
                    if (clientCalls.isEmpty()) return
                    iterations += 1
                    if (iterations > maxOf(config.maxToolIterations, 1)) {
                        log.error("Stopped after ${config.maxToolIterations} tool rounds")
                        closeUnansweredToolCalls(stopped = true)
                        return
                    }
                    applyApprovalPolicies(clientCalls)
                    if (pendingApprovals.isNotEmpty()) return
                    executeReadyToolCalls()
                    if (!currentCoroutineContext().isActive) {
                        closeUnansweredToolCalls(stopped = true)
                        return
                    }
                }
            }
        }
        closeUnansweredToolCalls(stopped = true)
    }

    private suspend fun streamResponse(resume: ResumePoint?): ResponseOutcome {
        val stream: Flow<ChatStreamEvent>
        val accumulator: ResponseAccumulator
        if (resume != null) {
            // Items the run produced before this device stopped listening are continued, not repeated.
            accumulator = ResponseAccumulator(startIndex = interruptedRunStartIndex(), model = config.model)
            accumulator.responseId = resume.runId
            stream = resume.transport.resume(resume.runId, resume.afterSequence)
        } else {
            val request = buildRequest().copy(background = tracksBackgroundRuns)
            accumulator = ResponseAccumulator(startIndex = items.size, model = config.model)
            stream = transport.stream(request)
        }
        var outcome: ResponseOutcome = try {
            stream.collect { event ->
                val runId = current.activeRunId
                apply(event, accumulator)
                // Save a new run ID right away, so quitting the app mid-response can still re-attach.
                if (current.activeRunId != runId) persist()
            }
            if (currentCoroutineContext().isActive) ResponseOutcome.Completed(emptyList()) else interruption()
        } catch (error: Exception) {
            val chatError = ChatError.wrap(error)
            when {
                chatError.kind == ChatError.Kind.Cancelled || !currentCoroutineContext().isActive -> interruption()
                resume != null && chatError.kind == ChatError.Kind.NotFound -> ResponseOutcome.RunExpired(resume.runId)
                current.activeRunId != null && resumable != null && chatError.kind in DISCONNECTION_KINDS ->
                    ResponseOutcome.Disconnected(chatError)
                else -> ResponseOutcome.Failed(chatError)
            }
        }
        when (outcome) {
            // The run may still be going; leave its items open so resuming continues them.
            ResponseOutcome.Detached, is ResponseOutcome.Disconnected, is ResponseOutcome.RunExpired -> return outcome
            is ResponseOutcome.Completed -> {
                finalizeResponse(accumulator, outcome)
                val start = minOf(accumulator.startIndex, items.size)
                outcome = ResponseOutcome.Completed(items.subList(start, items.size).mapNotNull { it.toolCall })
                val responseId = accumulator.responseId
                if (responseId != null) {
                    current = current.copy(previousResponseId = responseId)
                    statefulCursor = items.size
                } else {
                    statefulCursor = null
                    current = current.copy(previousResponseId = null)
                }
                if (!hasPendingServerApprovals) clearActiveRun()
            }
            ResponseOutcome.Cancelled, is ResponseOutcome.Failed -> {
                finalizeResponse(accumulator, outcome)
                clearActiveRun()
            }
        }
        current = current.copy(updatedAt = Instant.now())
        return outcome
    }

    /** Why the local stream stopped early: a detach keeps the background run, anything else stops it. */
    private fun interruption(): ResponseOutcome =
        if (detachRequested && current.activeRunId != null) ResponseOutcome.Detached else ResponseOutcome.Cancelled

    private class ResponseAccumulator(val startIndex: Int, var model: String) {
        var responseId: String? = null
        var usage: TokenUsage? = null
        var finishReason: FinishReason? = null
    }

    private fun apply(event: ChatStreamEvent, accumulator: ResponseAccumulator) {
        when (event) {
            is ChatStreamEvent.ResponseStarted -> {
                event.responseId?.let { accumulator.responseId = it }
                event.model?.let { accumulator.model = it }
                val responseId = event.responseId
                if (tracksBackgroundRuns && responseId != null && current.activeRunId != responseId) {
                    current = current.copy(activeRunId = responseId, lastEventSequence = null)
                }
            }

            is ChatStreamEvent.Sequence -> {
                if (current.activeRunId != null) {
                    current = current.copy(lastEventSequence = maxOf(current.lastEventSequence ?: event.value, event.value))
                }
            }

            is ChatStreamEvent.TextDelta -> updateMessage(event.itemId, accumulator.model) { it.appendingText(event.delta) }

            is ChatStreamEvent.ReasoningSummaryDelta -> updateReasoning(event.itemId) { reasoning ->
                if (reasoning.summary.isEmpty()) {
                    reasoning.copy(summary = listOf(event.delta))
                } else {
                    reasoning.copy(summary = reasoning.summary.dropLast(1) + (reasoning.summary.last() + event.delta))
                }
            }

            is ChatStreamEvent.ReasoningTextDelta -> updateReasoning(event.itemId) { it.copy(content = it.content + event.delta) }

            is ChatStreamEvent.ReasoningCompleted -> {
                val final = event.item
                updateReasoning(final.id) { reasoning ->
                    reasoning.copy(
                        summary = final.summary.ifEmpty { reasoning.summary },
                        content = final.content.ifEmpty { reasoning.content },
                        encryptedContent = final.encryptedContent ?: reasoning.encryptedContent,
                        providerItem = final.providerItem ?: reasoning.providerItem,
                        status = ItemStatus.Completed,
                        completedAt = reasoning.completedAt ?: final.completedAt ?: Instant.now(),
                    )
                }
            }

            is ChatStreamEvent.ToolCallStarted -> {
                if (indexOfItem(event.itemId) == null) {
                    items = items + ToolCallItem(
                        id = event.itemId,
                        callId = event.callId,
                        name = event.name,
                        argumentsJson = "",
                        status = ItemStatus.InProgress,
                    )
                }
            }

            is ChatStreamEvent.ToolCallArgumentsDelta -> {
                val index = indexOfItem(event.itemId) ?: return
                val call = items[index] as? ToolCallItem ?: return
                replaceItem(index, call.copy(argumentsJson = call.argumentsJson + event.delta))
            }

            is ChatStreamEvent.ToolCallCompleted -> {
                var call = event.item
                val existingIndex = indexOfItem(call.id)
                if (call.origin == ToolOrigin.Client) {
                    // Client calls get their approval from local policy once the response completes.
                    call = call.copy(status = ItemStatus.Completed, approval = ToolApprovalState.NotRequired)
                    capabilities.capabilityForTool(call.name)?.let { capability ->
                        call = call.copy(
                            capabilityId = capability.id,
                            approvalSummary = capability.approvalSummary(call.name, call.argumentsJson),
                            displayTitle = capability.toolTitle(call.name),
                        )
                    }
                } else {
                    // Server calls keep their status and any pending approval the server asked for,
                    // unless this device already answered it.
                    if (call.status == ItemStatus.InProgress) call = call.copy(status = ItemStatus.Completed)
                    val existing = existingIndex?.let { items[it] as? ToolCallItem }
                    if (existing != null && call.approval == ToolApprovalState.Pending &&
                        existing.approval != ToolApprovalState.Pending && existing.approval != ToolApprovalState.NotRequired
                    ) {
                        call = call.copy(approval = existing.approval)
                    }
                }
                if (existingIndex != null) replaceItem(existingIndex, call) else items = items + call
            }

            is ChatStreamEvent.ToolResult -> {
                val result = event.item
                val index = indexOfItem(result.id)
                    ?: items.indexOfLast { it.toolResult?.callId == result.callId }.takeIf { it >= 0 }
                if (index != null) replaceItem(index, result) else items = items + result
            }

            is ChatStreamEvent.Citation ->
                updateMessage(event.itemId, accumulator.model) { it.copy(parts = it.parts + MessagePart.Citation(event.citation)) }

            is ChatStreamEvent.Artifact -> items = items + event.item

            is ChatStreamEvent.Usage -> accumulator.usage = (accumulator.usage ?: TokenUsage()) + event.usage

            is ChatStreamEvent.Completed -> {
                event.responseId?.let { accumulator.responseId = it }
                accumulator.finishReason = event.finishReason
            }
        }
    }

    private fun updateMessage(itemId: String, model: String, update: (MessageItem) -> MessageItem) {
        val index = indexOfItem(itemId)
        val existing = index?.let { items[it] as? MessageItem }
        if (index != null && existing != null) {
            replaceItem(index, update(existing))
        } else {
            val message = MessageItem(id = itemId, role = MessageRole.Assistant, parts = emptyList(), status = ItemStatus.InProgress, modelId = model)
            items = items + update(message)
        }
    }

    private fun updateReasoning(itemId: String, update: (ReasoningItem) -> ReasoningItem) {
        val index = indexOfItem(itemId)
        val existing = index?.let { items[it] as? ReasoningItem }
        if (index != null && existing != null) {
            replaceItem(index, update(existing))
        } else {
            items = items + update(ReasoningItem(id = itemId, status = ItemStatus.InProgress))
        }
    }

    /** Settles statuses for this response's items and drops ones with nothing worth keeping. */
    private fun finalizeResponse(accumulator: ResponseAccumulator, outcome: ResponseOutcome) {
        val start = minOf(accumulator.startIndex, items.size)
        val interrupted = outcome !is ResponseOutcome.Completed
        val kept = mutableListOf<ChatItem>()
        var lastMessageOffset: Int? = null
        for (item in items.subList(start, items.size)) {
            when (item) {
                is MessageItem -> {
                    var message = item
                    if (message.status == ItemStatus.InProgress) {
                        message = message.copy(status = if (interrupted) ItemStatus.Incomplete else ItemStatus.Completed)
                    }
                    if (message.parts.isEmpty() ||
                        (message.text.isEmpty() && message.attachments.isEmpty() && message.citations.isEmpty())
                    ) {
                        continue
                    }
                    if (!interrupted) message = message.copy(finishReason = accumulator.finishReason)
                    kept.add(message)
                    lastMessageOffset = kept.size - 1
                }
                is ReasoningItem -> {
                    var reasoning = item
                    if (reasoning.status == ItemStatus.InProgress) {
                        reasoning = reasoning.copy(
                            status = if (interrupted) ItemStatus.Incomplete else ItemStatus.Completed,
                            completedAt = reasoning.completedAt ?: Instant.now(),
                        )
                    }
                    // Empty reasoning is dropped unless it carries something to send back.
                    if (!reasoning.hasVisibleContent && reasoning.encryptedContent == null && reasoning.providerItem == null) continue
                    kept.add(reasoning)
                }
                is ToolCallItem -> {
                    // A call whose arguments never finished can't be answered; drop it.
                    if (item.status == ItemStatus.InProgress) continue
                    kept.add(item)
                }
                else -> kept.add(item)
            }
        }
        val usage = accumulator.usage
        val offset = lastMessageOffset
        if (offset != null && usage != null) {
            kept[offset] = (kept[offset] as MessageItem).copy(usage = usage)
        }
        items = items.subList(0, start) + kept
    }

    private fun applyApprovalPolicies(calls: List<ToolCallItem>) {
        for (call in calls) {
            val index = indexOfItem(call.id) ?: continue
            val item = items[index] as? ToolCallItem ?: continue
            val approval = if (item.name in alwaysAllowedState.value) {
                ToolApprovalState.AllowedAlways
            } else {
                when (capabilities.policyForTool(item.name)) {
                    ApprovalPolicy.AlwaysAllow -> ToolApprovalState.NotRequired
                    ApprovalPolicy.Ask -> ToolApprovalState.Pending
                    ApprovalPolicy.Never -> ToolApprovalState.Blocked
                }
            }
            replaceItem(index, item.copy(approval = approval))
        }
    }

    /** Runs or refuses every settled client tool call that has no result yet. */
    private suspend fun executeReadyToolCalls() {
        val answered = answeredCallIds()
        val calls = items.mapNotNull { it.toolCall }.filter {
            it.origin == ToolOrigin.Client && it.approval != ToolApprovalState.Pending && it.callId !in answered
        }
        for (call in calls) {
            if (!currentCoroutineContext().isActive) return
            val result = when (call.approval) {
                ToolApprovalState.Declined ->
                    ToolResultItem(callId = call.callId, name = call.name, output = ToolRefusal.declined(call.name), isError = true)
                ToolApprovalState.Blocked ->
                    ToolResultItem(callId = call.callId, name = call.name, output = ToolRefusal.blocked(call.name), isError = true)
                else -> execute(call)
            }
            items = items + result
        }
    }

    private suspend fun execute(call: ToolCallItem): ToolResultItem {
        val capability = capabilities.capabilityForTool(call.name)
            ?: return ToolResultItem(callId = call.callId, name = call.name, output = ToolRefusal.unknown(call.name), isError = true)
        val context = CapabilityContext(conversationId = current.id, isIncognito = current.isIncognito)
        return try {
            val outcome = capability.execute(call.name, call.argumentsJson, context)
            items = items + outcome.artifacts
            ToolResultItem(
                callId = call.callId,
                name = call.name,
                output = outcome.output,
                isError = outcome.isError,
                artifactIds = outcome.artifacts.map { it.id },
            )
        } catch (error: Exception) {
            // Cancellation lands here too; the loop checks for it right after, like the Swift task does.
            log.error("Tool ${call.name} failed: ${ChatError.wrap(error).diagnosticMessage}")
            ToolResultItem(callId = call.callId, name = call.name, output = ToolRefusal.failed(call.name), isError = true)
        }
    }

    /** Gives every client call without a result a refusal, so history stays valid for the next request. */
    private fun closeUnansweredToolCalls(stopped: Boolean) {
        val answered = answeredCallIds()
        val results = mutableListOf<ToolResultItem>()
        val updated = items.map { item ->
            if (item !is ToolCallItem || item.origin != ToolOrigin.Client || item.callId in answered) return@map item
            val output: String
            val call: ToolCallItem
            if (item.approval == ToolApprovalState.Pending) {
                call = item.copy(approval = ToolApprovalState.Declined)
                output = ToolRefusal.declined(item.name)
            } else {
                call = item
                output = if (stopped) ToolRefusal.stopped(item.name) else ToolRefusal.declined(item.name)
            }
            results.add(ToolResultItem(callId = item.callId, name = item.name, output = output, isError = true))
            call
        }
        if (results.isNotEmpty() || updated != items) items = updated + results
    }

    private fun buildRequest(): ChatRequest {
        var requestItems = items
        var previousResponseId: String? = null
        val cursor = statefulCursor
        val responseId = current.previousResponseId
        if (config.historyMode == HistoryMode.StatefulPreviousResponseId &&
            cursor != null && responseId != null && cursor <= requestItems.size
        ) {
            requestItems = requestItems.subList(cursor, requestItems.size).toList()
            previousResponseId = responseId
        }
        return ChatRequest(
            model = config.model,
            items = requestItems,
            instructions = config.combinedInstructions,
            tools = capabilities.enabledTools,
            reasoningEffort = config.reasoningEffort,
            historyMode = config.historyMode,
            previousResponseId = previousResponseId,
        )
    }

    // Helpers

    private fun indexOfItem(id: String): Int? = items.indexOfLast { it.id == id }.takeIf { it >= 0 }

    private fun replaceItem(index: Int, item: ChatItem) {
        items = items.toMutableList().also { it[index] = item }
    }

    private fun answeredCallIds(): Set<String> = items.mapNotNullTo(mutableSetOf()) { it.toolResult?.callId }

    /** Index after the latest request's inputs: the last user message or client tool result. */
    private fun runStartIndex(): Int {
        val clientCallIds = items.mapNotNullTo(mutableSetOf()) { item ->
            (item as? ToolCallItem)?.takeIf { it.origin == ToolOrigin.Client }?.callId
        }
        val lastInput = items.indexOfLast { item ->
            when (item) {
                is MessageItem -> item.role == MessageRole.User
                is ToolResultItem -> item.callId in clientCallIds
                else -> false
            }
        }
        return lastInput + 1
    }

    /** Start of the items an interrupted run left open, including any still marked in progress. */
    private fun interruptedRunStartIndex(): Int {
        val firstOpen = items.indexOfFirst { item ->
            when (item) {
                is MessageItem -> item.status == ItemStatus.InProgress
                is ReasoningItem -> item.status == ItemStatus.InProgress
                is ToolCallItem -> item.status == ItemStatus.InProgress
                is ToolResultItem, is ArtifactItem -> false
            }
        }
        return if (firstOpen < 0) runStartIndex() else minOf(runStartIndex(), firstOpen)
    }

    private fun truncate(after: Int) {
        val next = after + 1
        if (next < items.size) items = items.subList(0, next).toList()
        // History changed, so a stored response ID no longer matches it.
        statefulCursor = null
        current = current.copy(previousResponseId = null)
    }

    private suspend fun persist() {
        current = current.copy(updatedAt = maxOf(current.updatedAt, current.createdAt))
        notifyChange()
        val store = store
        if (current.isIncognito || store == null) return
        try {
            store.save(current)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val chatError = ChatError.wrap(error)
            log.error("Saving conversation failed: ${chatError.diagnosticMessage}")
            errorState.value = ChatError(ChatError.Kind.StorageFailed, chatError.diagnosticMessage)
        }
    }

    private fun notifyChange() {
        onConversationChange?.invoke(current)
    }

    /** Lets the workspace change titles, pins, and projects without racing the session's own saves. */
    internal fun updateConversationMetadata(update: (ChatConversation) -> ChatConversation) {
        val items = current.items
        current = update(current).copy(items = items)
    }

    internal fun setProjectInstructions(instructions: String?) {
        configurationState.value = config.copy(projectInstructions = instructions)
    }

    // Search and outline

    /** Case- and diacritic-insensitive search over message text. */
    public fun search(query: String): List<SessionSearchMatch> {
        val needle = ConversationSearch.fold(query.trim())
        if (needle.isEmpty()) return emptyList()
        val matches = mutableListOf<SessionSearchMatch>()
        for (message in current.messages) {
            if (message.role != MessageRole.User && message.role != MessageRole.Assistant) continue
            val text = message.text
            val folded = FoldedText(text)
            var count = 0
            var first: IntRange? = null
            var searchStart = 0
            while (searchStart < folded.text.length) {
                val found = folded.text.indexOf(needle, searchStart)
                if (found < 0) break
                count += 1
                if (first == null) first = folded.originalRange(found, needle.length)
                searchStart = found + needle.length
            }
            val range = first ?: continue
            matches.add(SessionSearchMatch(message.id, message.role, snippet(text, range), count))
        }
        return matches
    }

    /** One entry per user prompt plus the headings inside assistant responses. */
    public val outline: List<OutlineEntry>
        get() {
            val entries = mutableListOf<OutlineEntry>()
            for (message in current.messages) {
                when (message.role) {
                    MessageRole.User -> {
                        val title = ChatConversation.suggestedTitle(message.text, maxLength = 60)
                        entries.add(OutlineEntry(message.id, message.id, title, OutlineEntry.Kind.Turn))
                    }
                    MessageRole.Assistant -> {
                        var headingIndex = 0
                        for (block in blockParser.parse(message.text)) {
                            if (block !is MarkdownBlock.Heading) continue
                            val title = MarkdownInlineParser.plainText(MarkdownInlineParser().parse(block.text))
                            entries.add(OutlineEntry("${message.id}#$headingIndex", message.id, title, OutlineEntry.Kind.Heading(block.level)))
                            headingIndex += 1
                        }
                    }
                    MessageRole.System, MessageRole.Developer -> Unit
                }
            }
            return entries
        }

    internal companion object {
        private val DISCONNECTION_KINDS = setOf(ChatError.Kind.Offline, ChatError.Kind.Network, ChatError.Kind.Timeout)

        /**
         * Text around [range] (UTF-16 offsets into [text]), with [context] code points on each side,
         * newlines collapsed to spaces, and ellipses where it was cut.
         */
        fun snippet(text: String, range: IntRange, context: Int = 40): String {
            val start = offsetByCodePoints(text, range.first, -context)
            val end = offsetByCodePoints(text, range.last + 1, context)
            var snippet = text.substring(start, end)
                .split('\n', '\r')
                .filter { it.isNotEmpty() }
                .joinToString(" ")
                .trim { it == ' ' || it == '\t' }
            if (start > 0) snippet = "…$snippet"
            if (end < text.length) snippet += "…"
            return snippet
        }

        private fun offsetByCodePoints(text: String, index: Int, offset: Int): Int {
            var position = index
            if (offset < 0) {
                repeat(-offset) { if (position > 0) position = text.offsetByCodePoints(position, -1) }
            } else {
                repeat(offset) { if (position < text.length) position = text.offsetByCodePoints(position, 1) }
            }
            return position
        }
    }
}

/**
 * [text] folded the same way as [ConversationSearch.fold], remembering where each folded
 * character came from so matches map back to ranges in the original text.
 */
private class FoldedText(original: String) {
    val text: String
    private val starts: IntArray
    private val ends: IntArray

    init {
        val builder = StringBuilder()
        val startList = ArrayList<Int>()
        val endList = ArrayList<Int>()
        var index = 0
        while (index < original.length) {
            val next = original.offsetByCodePoints(index, 1)
            val folded = ConversationSearch.fold(original.substring(index, next))
            for (character in folded) {
                builder.append(character)
                startList.add(index)
                endList.add(next)
            }
            index = next
        }
        text = builder.toString()
        starts = startList.toIntArray()
        ends = endList.toIntArray()
    }

    /** The original UTF-16 range covered by `text[start, start + length)`. */
    fun originalRange(start: Int, length: Int): IntRange = starts[start] until ends[start + length - 1]
}
