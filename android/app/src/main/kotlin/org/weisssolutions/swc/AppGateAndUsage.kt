package org.weisssolutions.swc

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

data class DailyUsage(
    val usedUsd: Double,
    val limitUsd: Double,
    val remainingUsd: Double,
    val percentUsed: Double,
    val requestCount: Int,
    val resetsAt: Instant?,
) {
    val progressFraction: Float
        get() = if (limitUsd > 0.0) (usedUsd / limitUsd).toFloat().coerceIn(0f, 1f) else 0f
}

class AppGateState(
    private val baseUrl: String = AppConfig.API_BASE_URL,
) {
    private val json = Json { ignoreUnknownKeys = true }

    var updateRequired by mutableStateOf(false)
        private set
    var updateMessage by mutableStateOf("Please update Standard Works Corpus to continue studying.")
        private set
    var updateUrl by mutableStateOf<String?>(null)
        private set
    var usage by mutableStateOf<DailyUsage?>(null)
        private set
    var isLoadingUsage by mutableStateOf(false)
        private set
    var usageError by mutableStateOf<String?>(null)
        private set

    fun handleUpgradeRequired(message: String?, url: String?) {
        updateRequired = true
        if (!message.isNullOrBlank()) updateMessage = message
        if (!url.isNullOrBlank()) updateUrl = url
    }

    suspend fun refreshConfig() {
        val payload = withContext(Dispatchers.IO) {
            runCatching {
                val conn = (URL("$baseUrl/v1/app/config").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    setRequestProperty("X-App-Version", BuildConfig.VERSION_NAME)
                    setRequestProperty("X-App-Platform", "android")
                }
                try {
                    if (conn.responseCode in 200..299) {
                        val text = conn.inputStream.bufferedReader().use { it.readText() }
                        json.decodeFromString<ConfigPayload>(text)
                    } else {
                        null
                    }
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
        } ?: return

        updateRequired = payload.updateRequired
        if (!payload.updateMessage.isNullOrBlank()) updateMessage = payload.updateMessage
        if (!payload.updateUrl.isNullOrBlank()) updateUrl = payload.updateUrl
    }

    suspend fun refreshUsage(auth: AndroidDeviceAuth) {
        isLoadingUsage = true
        usageError = null
        try {
            val token = auth.validBearerToken()
            val result = withContext(Dispatchers.IO) {
                val conn = (URL("$baseUrl/v1/app/usage").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("X-App-Version", BuildConfig.VERSION_NAME)
                    setRequestProperty("X-App-Platform", "android")
                }
                try {
                    val code = conn.responseCode
                    val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                        ?.bufferedReader()?.use { it.readText() }.orEmpty()
                    code to body
                } finally {
                    conn.disconnect()
                }
            }
            val (code, body) = result
            when {
                code == 401 -> {
                    auth.invalidateCachedToken()
                    usageError = "Session refreshed. Tap Refresh to check usage."
                }
                code in 200..299 -> {
                    val decoded = json.decodeFromString<UsagePayload>(body)
                    usage = DailyUsage(
                        usedUsd = decoded.usedUsd,
                        limitUsd = decoded.limitUsd,
                        remainingUsd = decoded.remainingUsd,
                        percentUsed = decoded.percentUsed,
                        requestCount = decoded.requestCount,
                        resetsAt = decoded.resetsAt?.let { runCatching { Instant.parse(it) }.getOrNull() },
                    )
                }
                else -> usageError = "Unable to check daily allowance right now."
            }
        } catch (_: Exception) {
            usageError = "Connect to the internet to check your daily allowance."
        } finally {
            isLoadingUsage = false
        }
    }

    @Serializable
    private data class ConfigPayload(
        @SerialName("update_required") val updateRequired: Boolean,
        @SerialName("update_message") val updateMessage: String? = null,
        @SerialName("update_url") val updateUrl: String? = null,
    )

    @Serializable
    private data class UsagePayload(
        @SerialName("used_usd") val usedUsd: Double,
        @SerialName("limit_usd") val limitUsd: Double,
        @SerialName("remaining_usd") val remainingUsd: Double,
        @SerialName("percent_used") val percentUsed: Double,
        @SerialName("request_count") val requestCount: Int,
        @SerialName("resets_at") val resetsAt: String? = null,
    )
}
