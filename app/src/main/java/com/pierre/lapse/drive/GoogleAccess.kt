/* Almost the same code as in Unbound (sync/GoogleAccess), so that both apps sign in the same way. */
package com.pierre.lapse.drive

import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.os.SystemClock
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Google does not know Lapse yet, so it lets nobody sign in. */
class AppUnknownException : Exception("Google does not know Lapse yet")

/**
 * The permission for the hidden folder that Lapse and Unbound share in his Google Drive, and nothing
 * else. Google keeps the password and asks him itself. Lapse only ever sees a key that is good for an hour.
 */
class GoogleAccess(private val context: Context) {
    private var key: String? = null
    private var since = 0L

    private val request = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(DrivePlace.SCOPE))).build()

    /** Not on the main thread. Null if he has given his permission already, otherwise the question that Google wants to ask him. */
    fun question(): IntentSender? {
        val result = authorize()
        if (!result.hasResolution()) {
            take(result)
            return null
        }
        return result.pendingIntent?.intentSender ?: throw SignInNeededException()
    }

    /** What he answered. False if there is no permission. */
    fun answered(data: Intent?): Boolean = try {
        take(Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data))
        key != null
    } catch (e: ApiException) {
        if (e.statusCode == DEVELOPER_ERROR) throw AppUnknownException()
        false
    }

    /** The key for requests. Not on the main thread. */
    @Synchronized
    fun key(refused: Boolean): String {
        val now = SystemClock.elapsedRealtime()
        key?.let {
            if (!refused && now - since < GOOD_MS) return it
            if (refused) runCatching { GoogleAuthUtil.clearToken(context, it) }
        }
        key = null
        val result = authorize()
        if (result.hasResolution()) throw SignInNeededException()
        take(result)
        return key ?: throw SignInNeededException()
    }

    @Synchronized
    fun forget() {
        key = null
    }

    private fun take(result: AuthorizationResult) {
        key = result.accessToken
        since = SystemClock.elapsedRealtime()
    }

    private fun authorize(): AuthorizationResult = try {
        Tasks.await(Identity.getAuthorizationClient(context).authorize(request), 30, TimeUnit.SECONDS)
    } catch (e: ExecutionException) {
        val cause = e.cause
        if (cause is ApiException) {
            if (cause.statusCode == DEVELOPER_ERROR) throw AppUnknownException()
            if (cause.statusCode == NETWORK_ERROR) throw IOException("No connection", cause)
        }
        throw IOException("Google did not answer. (${cause?.message})", cause)
    } catch (e: TimeoutException) {
        throw IOException("Google did not answer", e)
    }

    private companion object {
        /** The numbers of com.google.android.gms.common.api.CommonStatusCodes. */
        const val NETWORK_ERROR = 7
        const val DEVELOPER_ERROR = 10
        const val GOOD_MS = 45 * 60_000L
    }
}
