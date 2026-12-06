package io.github.busybin.gitrehub.core.auth

import android.security.keystore.KeyGenParameterSpec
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

/** AES-256-GCM with the per-app keystore alias. */
internal object KeystoreDeviceKey : DeviceKey {
    private const val PROVIDER = "AndroidKeyStore"
    private const val ALIAS = "gitrehub.accounts"

    override fun key(): SecretKey {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val spec = KeyGenParameterSpec.Builder(
            ALIAS,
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
}
