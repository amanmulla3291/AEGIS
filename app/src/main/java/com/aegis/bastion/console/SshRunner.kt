package com.aegis.bastion.console

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.connectbot.sshlib.AuthHandler
import org.connectbot.sshlib.AuthPublicKey
import org.connectbot.sshlib.AuthResult
import org.connectbot.sshlib.ConnectResult
import org.connectbot.sshlib.KeyboardInteractiveCallback
import org.connectbot.sshlib.SshClient
import org.connectbot.sshlib.SshClientConfig

data class RunResult(val ok: Boolean, val stdout: String, val stderr: String, val error: String? = null)

/**
 * One command on mgmt01 over SSH as the Console's user, signed with the phone
 * key. Used for job submission: same identity and permissions as typing the
 * command yourself. Only a host key already pinned from the Console is trusted;
 * there is no UI here to approve a new one.
 */
class SshRunner(context: Context) {

    private val prefs = context.getSharedPreferences("aegis_console", Context.MODE_PRIVATE)
    private val hostKeys = PinnedHostKeys(context)

    val host: String get() = prefs.getString("host", "").orEmpty()
    val user: String get() = prefs.getString("user", "hpcadmin").orEmpty()

    suspend fun run(command: String, stdin: ByteArray? = null, timeoutMs: Long = 30_000): RunResult =
        withContext(Dispatchers.IO) {
            val host = host
            val user = user
            if (host.isBlank()) return@withContext fail("Set up the Console first (mgmt01 address and user)")
            if (hostKeys.pinnedFingerprint("$host:22") == null) {
                return@withContext fail("Connect to mgmt01 once in the Console to trust its host key, then try again")
            }
            var changed: HostKeyChanged? = null
            val client = SshClient(SshClientConfig {
                this.host = host
                port = 22
                hostKeyVerifier = hostKeys.verifier("$host:22", "mgmt01", ask = { false }, onChanged = { changed = it })
                hostKeyAlgorithms = preferAndroidVerifiableHostKeys(hostKeyAlgorithms)
            })
            try {
                withTimeout(timeoutMs) {
                    when (val r = client.connect()) {
                        is ConnectResult.Success -> Unit
                        is ConnectResult.HostKeyRejected -> return@withTimeout fail(
                            if (changed != null) "mgmt01's host key changed - refused. Check it in the Console."
                            else "mgmt01's host key is not trusted"
                        )
                        is ConnectResult.TransportError -> return@withTimeout fail("Can't reach $host: ${r.cause.message}")
                        is ConnectResult.AlgorithmMismatch -> return@withTimeout fail(r.message)
                        is ConnectResult.ProtocolError -> return@withTimeout fail(r.message)
                    }
                    when (val a = client.authenticate(user, phoneKeyOnly)) {
                        is AuthResult.Success -> Unit
                        is AuthResult.Failure -> return@withTimeout fail("mgmt01 refused the phone key for $user")
                        is AuthResult.Error -> return@withTimeout fail("Sign-in failed: ${a.message}")
                    }
                    val sess = client.openSession() ?: return@withTimeout fail("Could not open a session")
                    sess.use { s ->
                        if (!s.requestExec(command)) return@withTimeout fail("mgmt01 refused to run the command")
                        coroutineScope {
                            val out = async { collect(s.stdout) }
                            val err = async { collect(s.stderr) }
                            if (stdin != null) s.write(stdin)
                            s.sendEof()
                            val o = out.await()
                            val e = err.await()
                            RunResult(ok = true, stdout = o, stderr = e)
                        }
                    }
                }
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                fail("Timed out after ${timeoutMs / 1000}s")
            } catch (e: Exception) {
                fail(e.message ?: e.javaClass.simpleName)
            } finally {
                runCatching { client.disconnect() }
            }
        }

    private suspend fun collect(ch: kotlinx.coroutines.channels.ReceiveChannel<ByteArray>): String {
        val buf = java.io.ByteArrayOutputStream()
        try {
            for (chunk in ch) buf.write(chunk)
        } catch (ignored: Exception) {
        }
        return buf.toString(Charsets.UTF_8.name())
    }

    private fun fail(message: String) = RunResult(ok = false, stdout = "", stderr = "", error = message)

    private val phoneKeyOnly = object : AuthHandler {
        override suspend fun onPublicKeysNeeded(): List<AuthPublicKey> = listOf(PhoneSshKey.authPublicKey())
        override suspend fun onSignatureRequest(key: AuthPublicKey, dataToSign: ByteArray): ByteArray? =
            if (key.algorithmName == PhoneSshKey.ALGORITHM) PhoneSshKey.sign(dataToSign) else null
        override suspend fun onKeyboardInteractivePrompt(
            name: String,
            instruction: String,
            prompts: List<KeyboardInteractiveCallback.Prompt>,
        ): List<String>? = null
        override suspend fun onPasswordNeeded(): String? = null
    }
}

/**
 * Android's platform crypto verifies ECDSA and RSA signatures but not sshlib's
 * Ed25519 keys, so ask servers for those host-key types first.
 */
fun preferAndroidVerifiableHostKeys(defaults: String): String {
    val offered = defaults.split(',').filter { it.isNotBlank() }
    val first = listOf(
        "ecdsa-sha2-nistp256", "ecdsa-sha2-nistp384", "ecdsa-sha2-nistp521",
        "rsa-sha2-512", "rsa-sha2-256",
    ).filter { it in offered }
    return (first + offered.filterNot { it in first }).joinToString(",")
}
