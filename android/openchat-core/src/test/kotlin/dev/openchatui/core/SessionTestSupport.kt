package dev.openchatui.core

import dev.openchatui.models.ApprovalDecision
import dev.openchatui.models.ApprovalPolicy
import dev.openchatui.models.ArtifactItem
import dev.openchatui.models.ArtifactKind
import dev.openchatui.models.ArtifactStorage
import dev.openchatui.models.ChatConversation
import dev.openchatui.models.ChatError
import dev.openchatui.models.ChatStreamEvent
import dev.openchatui.models.ChatToolDefinition
import dev.openchatui.transports.ChatRequest
import dev.openchatui.transports.MockTransport
import dev.openchatui.transports.ResumableChatTransport
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.TestScope

/** Counts executions so tests can prove a tool did or didn't run. */
internal class ExecutionLog {
    private val entries = mutableListOf<Pair<String, String>>()

    @Synchronized
    fun record(tool: String, arguments: String) {
        entries.add(tool to arguments)
    }

    val tools: List<String>
        @Synchronized get() = entries.map { it.first }
}

internal class TestCapability(
    override val id: String,
    private val toolNames: List<String>,
    override val defaultApprovalPolicy: ApprovalPolicy,
    private val log: ExecutionLog,
    private val artifactTitle: String? = null,
) : ChatCapability {
    override val displayName: String = "Test"
    override val systemImage: String = "hammer"

    override val tools: List<ChatToolDefinition>
        get() = toolNames.map { ChatToolDefinition(name = it, description = "Test tool $it") }

    override fun approvalSummary(toolName: String, argumentsJson: String): String = "Run $toolName"

    override suspend fun execute(toolName: String, argumentsJson: String, context: CapabilityContext): CapabilityResult {
        log.record(toolName, argumentsJson)
        val artifacts = listOfNotNull(
            artifactTitle?.let {
                ArtifactItem(kind = ArtifactKind.File, title = it, mimeType = "text/csv", filename = "data.csv", storage = ArtifactStorage.Inline("a,b"))
            },
        )
        return CapabilityResult(output = """{"ok":true,"tool":"$toolName"}""", artifacts = artifacts)
    }
}

/** A session on the test's background scope, so a stalled stream never keeps the test running. */
internal fun TestScope.makeSession(
    steps: List<MockTransport.Step>,
    capabilities: List<ChatCapability> = emptyList(),
    store: ConversationStore? = null,
    conversation: ChatConversation = ChatConversation(),
    configuration: ChatSessionConfiguration = ChatSessionConfiguration(model = "test-model"),
): Pair<ChatSession, MockTransport> {
    val transport = MockTransport(steps)
    val session = ChatSession(
        scope = backgroundScope,
        conversation = conversation,
        transport = transport,
        configuration = configuration,
        capabilities = CapabilityRegistry(capabilities),
        store = store,
    )
    return session to transport
}

internal fun events(vararg events: ChatStreamEvent): MockTransport.Step = MockTransport.Step.Events(events.toList())

internal fun reply(text: String, responseId: String? = null): MockTransport.Step =
    MockTransport.Step.Events(MockTransport.textReply(text, responseId = responseId))

internal fun toolReply(vararg calls: Pair<String, String>): MockTransport.Step =
    MockTransport.Step.Events(MockTransport.toolCallReply(calls.toList()))

internal fun stall(vararg events: ChatStreamEvent): MockTransport.Step = MockTransport.Step.Stall(events.toList())

internal fun failure(error: ChatError, vararg events: ChatStreamEvent): MockTransport.Step =
    MockTransport.Step.EventsThenFailure(events.toList(), error)

/** A resumable transport with scripted `stream` and `resume` flows that records every server call. */
internal class MockResumableTransport(
    sendSteps: List<MockTransport.Step> = emptyList(),
    resumeSteps: List<MockTransport.Step> = emptyList(),
    private val approvalError: ChatError? = null,
) : ResumableChatTransport {
    data class ResumeCall(val runId: String, val afterSequence: Int?)

    data class ApprovalCall(val runId: String, val callId: String, val decision: ApprovalDecision)

    val sends = MockTransport(sendSteps)
    private val resumes = MockTransport(resumeSteps)
    private val recordedResumes = mutableListOf<ResumeCall>()
    private val recordedCancels = mutableListOf<String>()
    private val recordedApprovals = mutableListOf<ApprovalCall>()

    val resumeCalls: List<ResumeCall>
        @Synchronized get() = recordedResumes.toList()

    val cancelledRunIds: List<String>
        @Synchronized get() = recordedCancels.toList()

    val approvalCalls: List<ApprovalCall>
        @Synchronized get() = recordedApprovals.toList()

    override fun stream(request: ChatRequest): Flow<ChatStreamEvent> = sends.stream(request)

    override fun resume(runId: String, afterSequence: Int?): Flow<ChatStreamEvent> {
        synchronized(this) { recordedResumes.add(ResumeCall(runId, afterSequence)) }
        return resumes.stream(ChatRequest(model = "resume", items = emptyList()))
    }

    override suspend fun cancel(runId: String) {
        synchronized(this) { recordedCancels.add(runId) }
    }

    override suspend fun resolveApproval(runId: String, callId: String, decision: ApprovalDecision) {
        synchronized(this) { recordedApprovals.add(ApprovalCall(runId, callId, decision)) }
        approvalError?.let { throw it }
    }
}
