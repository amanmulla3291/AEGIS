package com.aegis.bastion.console

import android.content.Context
import android.util.Base64
import org.connectbot.sshlib.HostKeyVerifier
import org.connectbot.sshlib.KeyFingerprint
import org.connectbot.sshlib.PublicKey

/** What the user is asked about when a host's key is not pinned yet. */
data class HostKeyQuestion(val hostLabel: String, val keyType: String, val fingerprint: String)

/** Reported when a pinned key does not match, so the UI can explain it loudly. */
data class HostKeyChanged(val hostLabel: String, val expected: String, val got: String)

/**
 * Trust-on-first-use host keys, one pinned key per "host:port". Host keys are
 * public, so plain SharedPreferences is fine; what matters is that a changed
 * key is refused, never silently replaced.
 */
class PinnedHostKeys(context: Context) {

    private val prefs = context.getSharedPreferences("aegis_known_hosts", Context.MODE_PRIVATE)

    private fun encode(key: PublicKey) = "${key.type} ${Base64.encodeToString(key.encoded, Base64.NO_WRAP)}"

    fun pinnedFingerprint(hostPort: String): String? = prefs.getString(hostPort, null)?.let { entry ->
        runCatching {
            KeyFingerprint.sha256(Base64.decode(entry.substringAfter(' '), Base64.NO_WRAP))
        }.getOrNull()
    }

    fun forget(hostPort: String) {
        prefs.edit().remove(hostPort).apply()
    }

    /**
     * Verifier for one connection. [ask] suspends until the user accepts or
     * rejects a key seen for the first time; [onChanged] hears about a
     * mismatch, which is always refused.
     */
    fun verifier(
        hostPort: String,
        hostLabel: String,
        ask: suspend (HostKeyQuestion) -> Boolean,
        onChanged: (HostKeyChanged) -> Unit,
    ): HostKeyVerifier = object : HostKeyVerifier {
        override suspend fun verify(key: PublicKey): Boolean {
            val seen = encode(key)
            val pinned = prefs.getString(hostPort, null)
            if (pinned != null) {
                if (pinned == seen) return true
                onChanged(
                    HostKeyChanged(
                        hostLabel,
                        expected = pinnedFingerprint(hostPort) ?: "?",
                        got = KeyFingerprint.sha256(key.encoded),
                    )
                )
                return false
            }
            val ok = ask(HostKeyQuestion(hostLabel, key.type, KeyFingerprint.sha256(key.encoded)))
            if (ok) prefs.edit().putString(hostPort, seen).apply()
            return ok
        }
    }
}
