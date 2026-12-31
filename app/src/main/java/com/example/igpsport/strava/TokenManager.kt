package com.example.igpsport.strava

import android.net.Uri
import com.example.igpsport.data.AppStore
import com.example.igpsport.data.StravaTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request

class StravaAuthException(message: String) : Exception(message)

@Serializable
private data class TokenResponse(
    val access_token: String,
    val refresh_token: String,
    val expires_at: Long,
)

/** Strava OAuth2 flow (scope `activity:write`) and automatic token refresh. */
class TokenManager(private val store: AppStore, private val http: OkHttpClient) {
    companion object {
        const val REDIRECT_URI = "http://localhost"
        private const val AUTHORIZE = "https://www.strava.com/oauth/authorize"
        private const val TOKEN = "https://www.strava.com/oauth/token"
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()

    suspend fun authorizationUrl(): String {
        val cfg = store.config()
        if (cfg.clientId.isBlank()) throw StravaAuthException("Client ID Strava manquant")
        return Uri.parse(AUTHORIZE).buildUpon()
            .appendQueryParameter("client_id", cfg.clientId)
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("approval_prompt", "auto")
            .appendQueryParameter("scope", "activity:write")
            .build().toString()
    }

    /** Returns the authorization code if [url] is the localhost redirect, else null. */
    fun extractCode(url: String): String? {
        if (!url.startsWith(REDIRECT_URI)) return null
        val uri = Uri.parse(url)
        uri.getQueryParameter("error")?.let { throw StravaAuthException("Autorisation refusée : $it") }
        return uri.getQueryParameter("code")
    }

    suspend fun exchangeCode(code: String) {
        val cfg = store.config()
        val body = FormBody.Builder()
            .add("client_id", cfg.clientId)
            .add("client_secret", cfg.clientSecret)
            .add("code", code)
            .add("grant_type", "authorization_code")
            .build()
        store.saveTokens(requestTokens(body))
    }

    /** Returns a valid access token, refreshing it first when it expires within 60 s. */
    suspend fun validAccessToken(forceRefresh: Boolean = false): String = mutex.withLock {
        val cfg = store.config()
        val t = cfg.tokens ?: throw StravaAuthException("Strava non connecté")
        if (!forceRefresh && System.currentTimeMillis() / 1000 < t.expiresAt - 60) return t.accessToken
        val body = FormBody.Builder()
            .add("client_id", cfg.clientId)
            .add("client_secret", cfg.clientSecret)
            .add("grant_type", "refresh_token")
            .add("refresh_token", t.refreshToken)
            .build()
        requestTokens(body).also { store.saveTokens(it) }.accessToken
    }

    private suspend fun requestTokens(body: FormBody): StravaTokens = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(TOKEN).post(body).build()).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw StravaAuthException("Échec OAuth Strava (HTTP ${r.code})")
            val tr = json.decodeFromString<TokenResponse>(text)
            StravaTokens(tr.access_token, tr.refresh_token, tr.expires_at)
        }
    }
}
