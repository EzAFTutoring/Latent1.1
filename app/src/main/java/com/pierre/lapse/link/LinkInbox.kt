package com.pierre.lapse.link

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A link that arrived, and whether Android confirmed that Unbound sent it. */
data class ArrivedLink(val link: StudyLink, val fromUnbound: Boolean, val arrivedAt: Long = SystemClock.elapsedRealtime())

/**
 * Hands a link from [LinkActivity] to the main screen. It lives in Lapse's own memory, so no other
 * app can put anything here: the only way in is through [LinkActivity] and its checks.
 */
object LinkInbox {
    private val _arrived = MutableStateFlow<ArrivedLink?>(null)
    val arrived: StateFlow<ArrivedLink?> = _arrived.asStateFlow()

    fun put(link: ArrivedLink) {
        _arrived.value = link
    }

    /** Takes the link out, or null if there is none or it is too old to act on. */
    fun take(): ArrivedLink? {
        val link = _arrived.value ?: return null
        _arrived.value = null
        val age = SystemClock.elapsedRealtime() - link.arrivedAt
        return link.takeIf { age in 0..FocusRequests.MAX_AGE_MS }
    }
}
