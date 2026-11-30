package com.davex.movies.data.auth

import com.davex.movies.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import com.davex.movies.data.local.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Supabase email auth over its REST API — the same project the website
 * uses (URL + publishable key come from BuildConfig; both are
 * client-public values the site ships in its own bundle).
 *
 * Endpoints (GoTrue):
 *   POST /auth/v1/signup
 *   POST /auth/v1/token?grant_type=password | refresh_token
 *   GET  /auth/v1/user
 *   POST /auth/v1/logout
 */
@Serializable
data class SupabaseSession(
    @SerialName("access_token") val accessToken: String,
    @SerialName("refresh_token") val refreshToken: String,
    @SerialName("expires_at") val expiresAt: Long = 0,
    val email: String = "",
    @SerialName("user_id") val userId: String = "",
)

@Serializable
private data class TokenResponse(
    @SerialName("access_token") val accessToken: String = "",
    @SerialName("refresh_token") val refreshToken: String = "",
    @SerialName("expires_in") val expiresIn: Long = 3600,
    val user: UserDto? = null,
)

@Serializable
private data class UserDto(
    val id: String = "",
    val email: String? = null,
)

sealed interface AuthState {
    data object Unknown : AuthState
    data object Guest : AuthState
    data class SignedIn(val email: String) : AuthState
}

/**
 * One row of Supabase's user_subscriptions table — the exact read the
 * website's useSubscription hook performs (status, expires_at,
 * next_payment_date, currency, amount for the signed-in user).
 */
@Serializable
data class SubscriptionInfo(
    val status: String = "",
    @SerialName("expires_at") val expiresAt: String? = null,
    @SerialName("next_payment_date") val nextPaymentDate: String? = null,
    val currency: String = "KES",
    val amount: Int = 0,
) {
    val isActive: Boolean get() = status.equals("active", ignoreCase = true)
}

class AuthRepository(private val settings: SettingsStore) {

    private val client = OkHttpClient()
    private val json = Json { ignoreUnknownKeys = true }

    private val _state = MutableStateFlow<AuthState>(AuthState.Unknown)
    val state: StateFlow<AuthState> = _state.asStateFlow()

    private var session: SupabaseSession? = null

    val isSignedIn: Boolean get() = session != null

    suspend fun restore() {
        val raw = settings.sessionJson.first()
        session = raw?.let { runCatching { json.decodeFromString<SupabaseSession>(it) }.getOrNull() }
        val current = session
        if (current == null) {
            _state.value = AuthState.Guest
            return
        }
        if (current.expiresAt > 0 && System.currentTimeMillis() / 1000 >= current.expiresAt - 60) {
            if (!refresh()) {
                _state.value = AuthState.Guest
                return
            }
        }
        _state.value = AuthState.SignedIn(session?.email.orEmpty())
    }

    suspend fun signIn(email: String, password: String): Result<Unit> =
        tokenGrant("password", mapOf("email" to email, "password" to password))

    /** Returns needsEmailConfirmation=true when Supabase created the user
     *  but issued no session (email confirmation is on, like the site). */
    suspend fun signUp(email: String, password: String): Result<Boolean> = withContext(Dispatchers.IO) {
        runCatching {
            val body = kotlinx.serialization.json.buildJsonObject {
                put("email", kotlinx.serialization.json.JsonPrimitive(email))
                put("password", kotlinx.serialization.json.JsonPrimitive(password))
            }.toString()
            val response = post("auth/v1/signup", body)
            val token = json.decodeFromString<TokenResponse>(response)
            if (token.accessToken.isNotBlank()) {
                saveSession(token)
                false
            } else {
                true
            }
        }
    }

    suspend fun signOut() {
        val token = session?.accessToken
        session = null
        settings.setSessionJson(null)
        _state.value = AuthState.Guest
        if (token != null) {
            withContext(Dispatchers.IO) {
                runCatching { post("auth/v1/logout", "{}", bearer = token) }
            }
        }
    }

    /**
     * The signed-in user's subscription row, mirroring the website:
     * GET /rest/v1/user_subscriptions?user_id=eq.<id> with the session
     * bearer. Null when signed out, when no row exists (free plan), or
     * when the read fails — the website treats all of those as "not
     * subscribed" too.
     */
    suspend fun subscription(): SubscriptionInfo? = withContext(Dispatchers.IO) {
        val current = session ?: return@withContext null
        if (current.userId.isBlank()) return@withContext null
        runCatching {
            val url = "${BuildConfig.SUPABASE_URL}/rest/v1/user_subscriptions" +
                "?user_id=eq.${current.userId}" +
                "&select=status,expires_at,next_payment_date,currency,amount"
            val request = Request.Builder()
                .url(url)
                .addHeader("apikey", BuildConfig.SUPABASE_ANON_KEY)
                .addHeader("Authorization", "Bearer ${current.accessToken}")
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@runCatching null
                val text = response.body?.string().orEmpty()
                json.decodeFromString<List<SubscriptionInfo>>(text).firstOrNull()
            }
        }.getOrNull()
    }

    private suspend fun tokenGrant(grant: String, fields: Map<String, String>): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val obj = kotlinx.serialization.json.buildJsonObject {
                    fields.forEach { (k, v) -> put(k, kotlinx.serialization.json.JsonPrimitive(v)) }
                }
                val response = post("auth/v1/token?grant_type=$grant", obj.toString())
                val token = json.decodeFromString<TokenResponse>(response)
                require(token.accessToken.isNotBlank()) { "Sign-in failed" }
                saveSession(token)
                Unit
            }
        }

    private suspend fun refresh(): Boolean {
        val refreshToken = session?.refreshToken ?: return false
        val result = tokenGrant("refresh_token", mapOf("refresh_token" to refreshToken))
        if (result.isFailure) {
            session = null
            settings.setSessionJson(null)
        }
        return result.isSuccess
    }

    private suspend fun saveSession(token: TokenResponse) {
        val newSession = SupabaseSession(
            accessToken = token.accessToken,
            refreshToken = token.refreshToken,
            expiresAt = System.currentTimeMillis() / 1000 + token.expiresIn,
            email = token.user?.email.orEmpty(),
            userId = token.user?.id.orEmpty(),
        )
        session = newSession
        settings.setSessionJson(json.encodeToString(SupabaseSession.serializer(), newSession))
        _state.value = AuthState.SignedIn(newSession.email)
    }

    private fun post(path: String, bodyJson: String, bearer: String? = null): String {
        val builder = Request.Builder()
            .url("${BuildConfig.SUPABASE_URL}/$path")
            .addHeader("apikey", BuildConfig.SUPABASE_ANON_KEY)
            .addHeader("Content-Type", "application/json")
            .post(bodyJson.toRequestBody("application/json".toMediaType()))
        if (bearer != null) builder.addHeader("Authorization", "Bearer $bearer")
        client.newCall(builder.build()).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val message = runCatching {
                    json.parseToJsonElement(text).let {
                        (it as? kotlinx.serialization.json.JsonObject)
                            ?.get("msg")?.toString()?.trim('"')
                            ?: (it as? kotlinx.serialization.json.JsonObject)
                                ?.get("error_description")?.toString()?.trim('"')
                    }
                }.getOrNull()
                throw IllegalStateException(message ?: "Request failed (${response.code})")
            }
            return text
        }
    }
}
