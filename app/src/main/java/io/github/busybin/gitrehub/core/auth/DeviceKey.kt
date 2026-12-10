package io.github.busybin.gitrehub.core.auth

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Wraps (and unwraps) the account data key with a key that never leaves the device.
 *
 * This is the fast path only: the AndroidKeyStore lives in `/data/misc/keystore` and is rebuilt on
 * a factory reset or a ROM reflash, so a wrapped file is unreadable there. [AccountEnvelope] keeps
 * a passphrase wrapper next to it for exactly that case; this interface exists so the envelope can
 * be unit-tested without a real keystore.
 */
internal interface DeviceKey {
    fun wrap(dek: ByteArray): ByteArray? {
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key())
            cipher.iv + cipher.doFinal(dek)
        }.getOrNull()
    }

    fun unwrap(blob: ByteArray): ByteArray? {
        return runCatching {
            require(blob.size > IV_BYTES)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, blob, 0, IV_BYTES))
            cipher.doFinal(blob, IV_BYTES, blob.size - IV_BYTES)
        }.getOrNull()
    }

    fun key(): SecretKey

    companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}

/**
 * AES-256-GCM with a per-purpose keystore alias.
 *
 * One alias per purpose on purpose: a keystore reset (lock-screen change, factory reset)
 * destroys every alias, but the two secrets behind them have very different recovery stories —
 * the account data key has the recovery passphrase behind it, a translation API key is simply
 * pasted in again. Sharing one alias would couple those fates for no benefit.
 */
internal class KeystoreDeviceKey(private val alias: String) : DeviceKey {
    /**
     * The resolved key, cached after first use: without this every wrap/unwrap crossed into
     * the keystore process and ran a probe encryption. If the key is invalidated later
     * (lock-screen change mid-process) cipher init fails and callers fall back gracefully;
     * the rebuild path still runs, serialized, on the next process start.
     */
    @Volatile
    private var cachedKey: SecretKey? = null

    override fun key(): SecretKey {
        cachedKey?.let { return it }
        return synchronized(this) {
            cachedKey?.let { return it }
            resolveKey().also { cachedKey = it }
        }
    }

    private fun resolveKey(): SecretKey {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        val existing = (store.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.secretKey
        if (existing != null) {
            // A lock-screen credential change can invalidate the key while the entry still
            // exists: getEntry succeeds but every Cipher.init throws. Probe once here and
            // rebuild the entry, instead of failing every wrap/unwrap (and re-asking for the
            // recovery passphrase on every launch, since the device wrap can never be rewritten).
            try {
                Cipher.getInstance(DeviceKey.TRANSFORMATION).init(Cipher.ENCRYPT_MODE, existing)
                return existing
            } catch (invalidated: KeyPermanentlyInvalidatedException) {
                runCatching { store.deleteEntry(alias) }
            }
        }
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
            .apply { init(spec) }
            .generateKey()
    }

    /** True when this device can no longer open [blob] with its own key. */
    fun canOpen(blob: ByteArray): Boolean = unwrap(blob) != null

    companion object {
        private const val PROVIDER = "AndroidKeyStore"

        /** Wraps the account data key. This is the original alias; existing files use it. */
        val accounts: KeystoreDeviceKey = KeystoreDeviceKey("gitrehub.accounts")

        /** Wraps the translation endpoint API key, kept apart from the account key. */
        val translate: KeystoreDeviceKey = KeystoreDeviceKey("gitrehub.translate")
    }
}
