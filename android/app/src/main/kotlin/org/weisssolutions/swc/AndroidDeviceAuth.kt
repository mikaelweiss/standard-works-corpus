package org.weisssolutions.swc

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class AndroidDeviceAuth(
    context: Context,
    private val baseUrl: String = AppConfig.API_BASE_URL,
) {
    private val prefs = context.applicationContext.getSharedPreferences("swc_device_auth", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()

    private var cachedToken: String? = null
    private var tokenExpiresAtMs: Long = 0L

    suspend fun validBearerToken(): String = mutex.withLock {
        val now = System.currentTimeMillis()
        val existing = cachedToken
        if (existing != null && tokenExpiresAtMs - now > 60_000L) {
            return existing
        }
        val response = fetchFreshToken()
        cachedToken = response.token
        tokenExpiresAtMs = now + (response.expiresIn * 1_000L)
        return response.token
    }

    suspend fun invalidateCachedToken() = mutex.withLock {
        cachedToken = null
        tokenExpiresAtMs = 0L
    }

    private suspend fun fetchFreshToken(): TokenResponse {
        val keyPair = ensureKeyPair()
        val savedDeviceId = prefs.getString(KEY_DEVICE_ID, null)

        if (savedDeviceId != null) {
            try {
                val challenge = requestChallenge()
                val sig = sign(keyPair, challenge)
                val body = json.encodeToString(
                    TokenRequest(deviceId = savedDeviceId, challenge = challenge, signature = sig),
                )
                return postJson("$baseUrl/v1/app/android/token", body)
            } catch (_: Exception) {
                prefs.edit().remove(KEY_DEVICE_ID).apply()
            }
        }

        val challenge = requestChallenge()
        val sig = sign(keyPair, challenge)
        val spkiB64 = Base64.encodeToString(keyPair.public.encoded, Base64.NO_WRAP)
        val body = json.encodeToString(
            RegisterRequest(publicKey = spkiB64, challenge = challenge, signature = sig),
        )
        val response: TokenResponse = postJson("$baseUrl/v1/app/android/register", body)
        prefs.edit().putString(KEY_DEVICE_ID, response.deviceId).apply()
        return response
    }

    private fun ensureKeyPair(): KeyPair {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val entry = ks.getEntry(KEY_ALIAS, null) as? KeyStore.PrivateKeyEntry
        if (entry != null) {
            return KeyPair(entry.certificate.publicKey, entry.privateKey)
        }
        val spec = KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .build()
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE_PROVIDER)
        generator.initialize(spec)
        return generator.generateKeyPair()
    }

    private fun sign(keyPair: KeyPair, message: String): String {
        val sig = Signature.getInstance("SHA256withECDSA")
        sig.initSign(keyPair.private)
        sig.update(message.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(sig.sign(), Base64.NO_WRAP)
    }

    private suspend fun requestChallenge(): String {
        val response: ChallengeResponse = postJson("$baseUrl/v1/app/attest/challenge", "{}")
        return response.challenge
    }

    private suspend inline fun <reified T> postJson(url: String, body: String): T = withContext(Dispatchers.IO) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("X-App-Version", BuildConfig.VERSION_NAME)
            setRequestProperty("X-App-Platform", "android")
        }
        try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw IOException("Auth request failed ($code): $text")
            }
            json.decodeFromString<T>(text)
        } finally {
            conn.disconnect()
        }
    }

    @Serializable
    private data class ChallengeResponse(val challenge: String)

    @Serializable
    private data class RegisterRequest(
        @SerialName("public_key") val publicKey: String,
        val challenge: String,
        val signature: String,
    )

    @Serializable
    private data class TokenRequest(
        @SerialName("device_id") val deviceId: String,
        val challenge: String,
        val signature: String,
    )

    @Serializable
    private data class TokenResponse(
        val token: String,
        @SerialName("expires_in") val expiresIn: Int,
        @SerialName("device_id") val deviceId: String,
    )

    private companion object {
        const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val KEY_ALIAS = "swc_device_p256_v1"
        const val KEY_DEVICE_ID = "device_id"
    }
}
