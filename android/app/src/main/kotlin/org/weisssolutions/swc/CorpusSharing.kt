package org.weisssolutions.swc

import dev.openchatui.models.ArtifactItem
import dev.openchatui.models.ArtifactKind
import dev.openchatui.models.ArtifactStorage
import dev.openchatui.models.ChatConversation
import dev.openchatui.models.MessageItem
import dev.openchatui.models.MessageRole
import dev.openchatui.ui.foundation.OpenChatShareAccess
import dev.openchatui.ui.foundation.OpenChatSharingProvider
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Share links hosted by the Standard Works Corpus API. A chat's link shows its messages and
 * artifacts up to the moment it was shared, and an artifact's link always shows what was last shared.
 */
class CorpusSharing(private val auth: AndroidDeviceAuth, private val apiBaseUrl: String) : OpenChatSharingProvider {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    override suspend fun currentAccess(conversationId: UUID): OpenChatShareAccess =
        runCatching { send("GET", "chats/$conversationId").access }.getOrDefault(OpenChatShareAccess.OnlyMe)

    override suspend fun setAccess(access: OpenChatShareAccess, conversation: ChatConversation): String? {
        val path = "chats/${conversation.id}"
        return when (access) {
            OpenChatShareAccess.OnlyMe -> {
                send("DELETE", path)
                null
            }
            OpenChatShareAccess.AnyoneWithLink -> {
                val body = SharedChat(conversation.title, conversation.items.mapNotNull(::sharedItem))
                send("PUT", path, json.encodeToString(SharedChat.serializer(), body)).url
            }
        }
    }

    override suspend fun shareLink(artifact: ArtifactItem, conversationId: UUID): String {
        val item = sharedArtifact(artifact) ?: throw IOException("This artifact can't be shared as a link.")
        return send("PUT", "artifacts/${pathId(artifact.id)}", json.encodeToString(SharedItem.serializer(), item)).url
            ?: throw IOException("Couldn't create a link.")
    }

    private suspend fun send(method: String, path: String, body: String? = null): ShareResponse {
        val token = auth.validBearerToken()
        return withContext(Dispatchers.IO) {
            val conn = (URL("$apiBaseUrl/v1/shares/$path").openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("X-App-Version", BuildConfig.VERSION_NAME)
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                }
            }
            try {
                if (body != null) conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val status = conn.responseCode
                val text = (if (status in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (status == 401) auth.invalidateCachedToken()
                if (status !in 200..299) {
                    val message = runCatching { json.decodeFromString(ShareFailure.serializer(), text).error.message }.getOrNull()
                    throw IOException(message ?: "Couldn't update the link. Try again.")
                }
                json.decodeFromString(ShareResponse.serializer(), text)
            } finally {
                conn.disconnect()
            }
        }
    }

    private fun sharedItem(item: dev.openchatui.models.ChatItem): SharedItem? = when (item) {
        is MessageItem -> item.text.trim()
            .takeIf { it.isNotEmpty() && (item.role == MessageRole.User || item.role == MessageRole.Assistant) }
            ?.let { SharedItem(type = "message", role = item.role.rawValue, text = it) }
        is ArtifactItem -> sharedArtifact(item)
        else -> null
    }

    private fun sharedArtifact(artifact: ArtifactItem): SharedItem? {
        val storage = artifact.storage
        if (artifact.kind == ArtifactKind.InlineWidget || storage !is ArtifactStorage.Inline) return null
        return SharedItem(type = "artifact", title = artifact.title, mimeType = artifact.mimeType, content = storage.text)
    }

    /** Artifact ids become part of the link's path, which the server limits to letters, digits, and `._:-`. */
    private fun pathId(id: String): String = id.map { if (it.isLetterOrDigit() && it.code < 128 || it in "._:-") it else '-' }.joinToString("").take(128)

    @Serializable
    private data class SharedChat(val title: String, val items: List<SharedItem>)

    @Serializable
    private data class SharedItem(
        val type: String,
        val role: String? = null,
        val text: String? = null,
        val title: String? = null,
        @SerialName("mime_type") val mimeType: String? = null,
        val content: String? = null,
    )

    @Serializable
    private data class ShareResponse(@SerialName("access") val accessName: String, val url: String? = null) {
        val access: OpenChatShareAccess
            get() = if (accessName == "anyone_with_link") OpenChatShareAccess.AnyoneWithLink else OpenChatShareAccess.OnlyMe
    }

    @Serializable
    private data class ShareFailure(val error: Detail) {
        @Serializable
        data class Detail(val message: String)
    }
}
