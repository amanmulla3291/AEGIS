package com.aegis.bastion.console

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.connectbot.sshlib.AuthPublicKey
import org.connectbot.sshlib.KeyFingerprint
import org.connectbot.sshlib.SshSigning
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/**
 * The phone's SSH identity: an ECDSA P-256 key created inside the Android
 * Keystore. The private half never leaves the secure hardware; sshlib asks us
 * to sign during login and we hand back the signature, never the key.
 */
object PhoneSshKey {

    private const val ALIAS = "aegis-ssh-ecdsa-p256"
    const val ALGORITHM = "ecdsa-sha2-nistp256"

    private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    /** Creates the key on first use. Safe to call from any thread. */
    @Synchronized
    fun ensure() {
        if (keyStore().containsAlias(ALIAS)) return
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
            initialize(spec)
            generateKeyPair()
        }
    }

    private fun publicKey(): PublicKey {
        ensure()
        return keyStore().getCertificate(ALIAS).publicKey
    }

    private fun privateKey(): PrivateKey {
        ensure()
        return keyStore().getKey(ALIAS, null) as PrivateKey
    }

    fun publicKeyBlob(): ByteArray = SshSigning.encodePublicKeyBlob(publicKey())

    fun authPublicKey(): AuthPublicKey = AuthPublicKey(ALGORITHM, publicKeyBlob())

    /** The line to append to ~/.ssh/authorized_keys on mgmt01. */
    fun authorizedKeysLine(comment: String = "aegis-phone"): String =
        "$ALGORITHM ${Base64.encodeToString(publicKeyBlob(), Base64.NO_WRAP)} $comment"

    fun fingerprint(): String = KeyFingerprint.sha256(publicKeyBlob())

    /** SSH signature blob for the login challenge, signed inside the Keystore. */
    fun sign(dataToSign: ByteArray): ByteArray {
        val der = Signature.getInstance("SHA256withECDSA").run {
            initSign(privateKey())
            update(dataToSign)
            sign()
        }
        return SshSigning.encodeEcdsaSignature(ALGORITHM, der)
    }

    /** Throws away the key, e.g. if the phone was lost and the key is revoked on mgmt01. */
    fun delete() {
        keyStore().deleteEntry(ALIAS)
    }
}
