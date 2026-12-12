package io.github.sparkcyf.voicesipagent.app.crm

import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Google Identity authorization helpers for Gmail API access. Tokens are never persisted here. */
object GmailAuthorization {
    private const val GMAIL_SEND_SCOPE = "https://www.googleapis.com/auth/gmail.send"
    private const val EMAIL_SCOPE = "https://www.googleapis.com/auth/userinfo.email"
    private const val USERINFO_URL = "https://www.googleapis.com/oauth2/v3/userinfo"

    private val userInfoClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    /** Creates the scopes required to send Gmail and retrieve the authorized account email. */
    fun createRequest(): AuthorizationRequest = AuthorizationRequest.builder()
        .setRequestedScopes(
            listOf(
                Scope(GMAIL_SEND_SCOPE),
                Scope(EMAIL_SCOPE),
            ),
        )
        .build()

    /** Extracts the token from the result intent returned by the interactive authorization UI. */
    fun accessTokenFromResult(context: Context, intent: Intent): String = try {
        val result = Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(intent)
        result.requireAccessToken()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        throw IllegalStateException("Google authorization did not complete. Reconnect the Google account and try again.")
    }

    /**
     * Obtains a token for background work. If Google requires user interaction, the caller must
     * start authorization from a foreground settings screen and handle its pending intent.
     */
    suspend fun acquireAccessToken(context: Context): String {
        val result = try {
            awaitGoogleTask {
                Identity.getAuthorizationClient(context).authorize(createRequest())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            throw IllegalStateException("Could not obtain Gmail authorization. Connect the Google account from settings and try again.")
        }
        if (result.hasResolution()) {
            throw GmailAuthorizationRequiredException(
                "Google requires interactive authorization. Connect the Google account from settings, then retry this work.",
            )
        }
        return result.requireAccessToken()
    }

    /** Retrieves the Google account email associated with this access token. */
    suspend fun fetchAuthorizedEmail(accessToken: String): String = withContext(Dispatchers.IO) {
        require(accessToken.isNotBlank() && accessToken.none(Char::isWhitespace)) {
            "A valid Google access token is required."
        }
        try {
            val request = Request.Builder()
                .url(USERINFO_URL)
                .header("Authorization", "Bearer $accessToken")
                .header("Accept", "application/json")
                .get()
                .build()
            userInfoClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IllegalStateException("Could not verify the Google account email (HTTP ${response.code}). Reconnect the account and try again.")
                }
                val body = response.body?.string().orEmpty()
                val email = runCatching { JSONObject(body).optString("email").trim() }.getOrNull()
                email?.takeIf { it.isNotBlank() && it.length <= 320 && '\n' !in it && '\r' !in it }
                    ?: throw IllegalStateException("Google did not return a valid account email.")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalStateException) {
            throw e
        } catch (_: Exception) {
            throw IllegalStateException("Could not retrieve the Google account email. Check network connectivity and authorization.")
        }
    }

    private fun AuthorizationResult.requireAccessToken(): String = accessToken
        ?.takeIf { it.isNotBlank() && it.none(Char::isWhitespace) }
        ?: throw IllegalStateException("Google did not provide a valid access token. Reconnect the account and try again.")

    private suspend fun <T> awaitGoogleTask(start: () -> com.google.android.gms.tasks.Task<T>): T =
        suspendCancellableCoroutine { continuation ->
            val task = try {
                start()
            } catch (e: Exception) {
                if (continuation.isActive) continuation.resumeWithException(e)
                return@suspendCancellableCoroutine
            }
            task.addOnCompleteListener { completed ->
                if (!continuation.isActive) return@addOnCompleteListener
                val failure = completed.exception
                when {
                    failure != null -> continuation.resumeWithException(failure)
                    completed.isSuccessful -> {
                        val value = completed.result
                        if (value != null) continuation.resume(value)
                        else continuation.resumeWithException(IOException("Google authorization returned no result."))
                    }
                    else -> continuation.resumeWithException(IOException("Google authorization did not complete."))
                }
            }
            continuation.invokeOnCancellation {
                // Google Play services Task cannot be canceled safely by this caller. Its listener
                // checks continuation activity and discards late results after coroutine cancel.
            }
        }
}

/** Indicates that background work cannot proceed until authorization is completed interactively. */
class GmailAuthorizationRequiredException(message: String) : IllegalStateException(message)
