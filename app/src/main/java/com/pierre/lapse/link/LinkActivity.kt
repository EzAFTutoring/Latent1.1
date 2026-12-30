package com.pierre.lapse.link

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import com.pierre.lapse.MainActivity
import java.security.MessageDigest

/**
 * Receives lapse:// links from other apps, checks them, and passes them to the main screen.
 *
 * It shows nothing and closes at once. It never starts recording itself: the main screen decides,
 * using [FocusRequests] and the choice in Settings, and the camera preview is always on screen
 * while Lapse records.
 */
class LinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val link = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.dataString?.let(StudyLinks::parse)
        if (link != null && savedInstanceState == null) {
            LinkInbox.put(ArrivedLink(link, fromUnbound()))
            startActivity(
                Intent(this, MainActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP,
                ),
            )
        }
        finish()
    }

    /**
     * True only if Android says Unbound opened this link and Unbound is signed with Pierre's key.
     * Android fills in [getCallingPackage] itself, and only when the link was opened for a result,
     * which is how Unbound opens it. Another app cannot pretend to be Unbound this way.
     */
    private fun fromUnbound(): Boolean {
        if (callingPackage != StudyLinks.UNBOUND_PACKAGE) return false
        return try {
            val info = packageManager.getPackageInfo(StudyLinks.UNBOUND_PACKAGE, PackageManager.GET_SIGNING_CERTIFICATES)
            val signers = info.signingInfo?.apkContentsSigners ?: return false
            signers.isNotEmpty() && signers.all { sha256(it.toByteArray()) == UNBOUND_SIGNER_SHA256 }
        } catch (e: Exception) {
            false
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        /** Unbound's signing key, from signing/fingerprint.txt in the Unbound repo. */
        const val UNBOUND_SIGNER_SHA256 = "2a2c8788daf7d9ed382d301a5e54d61bbcc167efcb000f7df72d1950be0f95ad"
    }
}
