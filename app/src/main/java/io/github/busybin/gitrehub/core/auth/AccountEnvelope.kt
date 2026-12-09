package io.github.busybin.gitrehub.core.auth

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * On-disk envelope for the account file.
 *
 * A random data key encrypts the payload; the data key can be wrapped three ways, and any one of
 * them opens the file:
 *  - with the AndroidKeyStore key ([DeviceKey]) — silent unlock, but it dies with the device;
 *  - with a PBKDF2 key derived from a recovery passphrase the user sets;
 *  - **in the clear** ("keep the key in the account file", off by default, opt-in in settings) —
 *    a restored copy of the file opens with no user input at all, at the cost of "whoever copies
 *    the file can read the accounts".
 *
 * The third one exists because a factory reset rebuilds the keystore and no backup tool can carry
 * it; it is an explicit opt-in, not the default, because the file then carries its own key.
 *
 * Layout (big endian): magic "GHAE2" | flags | [device wrap] | [pass wrap] | [raw key] | body
 *   flags bit0 = device wrap, bit1 = pass wrap, bit2 = raw key
 *   device wrap: u16 length + bytes (iv | ciphertext)
 *   pass wrap:   u16 salt length + salt + u32 iterations + u16 length + bytes (iv | ciphertext)
 *   raw key:     u16 length + bytes (the data key itself)
 *   body:        u32 length + bytes (iv | ciphertext)
 */
internal object AccountEnvelope {

    private val MAGIC = "GHAE2".toByteArray(Charsets.US_ASCII)
    private const val FLAG_DEVICE = 1
    private const val FLAG_PASS = 2
    private const val FLAG_RAW = 4
    private const val DEK_BYTES = 32
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private const val SALT_BYTES = 16
    const val ITERATIONS = 200_000

    /** A data key wrapped with a passphrase-derived key. */
    data class PassWrap(val salt: ByteArray, val iterations: Int, val blob: ByteArray)

    private data class Header(val device: ByteArray?, val pass: PassWrap?, val raw: ByteArray?)

    sealed interface Opened {
        data class Ok(val plain: ByteArray, val dek: ByteArray) : Opened

        /** Device key is gone and there is no passphrase or raw key: ask the user for the passphrase. */
        data object Locked : Opened

        /** Nothing can open this file. */
        data object Unreadable : Opened
    }

    fun newDek(): ByteArray = ByteArray(DEK_BYTES).also { SecureRandom().nextBytes(it) }

    fun isEnvelope(bytes: ByteArray): Boolean =
        bytes.size > MAGIC.size && bytes.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)

    /** The passphrase wrapper of [bytes], if it has one; kept across saves so it stays valid. */
    fun passWrap(bytes: ByteArray): PassWrap? = runCatching { parse(bytes).pass }.getOrNull()

    fun hasRawKey(bytes: ByteArray): Boolean = runCatching { parse(bytes).raw != null }.getOrDefault(false)

    /** True when at least one wrapper can open [bytes]; a wrapperless envelope must never be saved. */
    fun hasAnyWrapper(bytes: ByteArray): Boolean = runCatching {
        val header = parse(bytes)
        header.device != null || header.pass != null || header.raw != null
    }.getOrDefault(false)

    /** True when [device] alone can open [bytes], so the raw key is not load-bearing on this device. */
    fun canOpenOnDevice(bytes: ByteArray, device: DeviceKey): Boolean {
        val wrap = runCatching { parse(bytes).device }.getOrNull() ?: return false
        return runCatching { device.unwrap(wrap) }.getOrNull() != null
    }

    fun open(bytes: ByteArray, device: DeviceKey, passphrase: String? = null): Opened {
        val header = runCatching { parse(bytes) }.getOrNull() ?: return Opened.Unreadable
        val body = runCatching { bodyOf(bytes) }.getOrNull() ?: return Opened.Unreadable
        // Try every wrapper's data key against the body, not just the first that unwraps: a
        // stale device wrap (from an older data key) can unwrap cleanly yet fail the body,
        // while the passphrase or raw wrapper still holds the right key.
        val candidates = buildList {
            header.device?.let { add(runCatching { device.unwrap(it) }.getOrNull()) }
            if (passphrase != null && header.pass != null) {
                add(runCatching { unwrap(header.pass, passphrase) }.getOrNull())
            }
            header.raw?.let { add(it) }
        }.filterNotNull().filter { it.size == DEK_BYTES }
        for (dek in candidates) {
            val plain = runCatching { aes(false, dek, body) }.getOrNull() ?: continue
            return Opened.Ok(plain, dek)
        }
        // No candidate opened the body. With a passphrase wrapper present the file may still be
        // unlockable (wrong passphrase this time, or a dead device key), so ask for it; without
        // one nothing can open the file and it is reported unreadable (kept aside by the caller).
        return if (header.pass != null) Opened.Locked else Opened.Unreadable
    }

    fun seal(
        plain: ByteArray,
        dek: ByteArray,
        device: DeviceKey,
        passphrase: String?,
        previousPass: PassWrap?,
        keepRawKey: Boolean,
    ): ByteArray {
        val body = aes(true, dek, plain)
        val deviceWrap = device.wrap(dek)
        val passWrap = when {
            passphrase != null -> wrap(dek, passphrase)
            previousPass != null && previousPass.blob.isNotEmpty() -> previousPass
            else -> null
        }
        val raw = if (keepRawKey) dek.copyOf() else null
        var flags = 0
        if (deviceWrap != null) flags = flags or FLAG_DEVICE
        if (passWrap != null) flags = flags or FLAG_PASS
        if (raw != null) flags = flags or FLAG_RAW
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { data ->
            data.write(MAGIC)
            data.writeByte(flags)
            if (deviceWrap != null) writeBlock(data, deviceWrap)
            if (passWrap != null) {
                data.writeShort(passWrap.salt.size)
                data.write(passWrap.salt)
                data.writeInt(passWrap.iterations)
                writeBlock(data, passWrap.blob)
            }
            if (raw != null) writeBlock(data, raw)
            data.writeInt(body.size)
            data.write(body)
        }
        return out.toByteArray()
    }

    /** Wraps [dek] with a key derived from [passphrase]; used when the user sets or changes it. */
    fun wrap(dek: ByteArray, passphrase: String, iterations: Int = ITERATIONS): PassWrap {
        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        return PassWrap(salt, iterations, aes(true, derive(passphrase, salt, iterations), dek))
    }

    private fun unwrap(wrap: PassWrap, passphrase: String): ByteArray =
        aes(false, derive(passphrase, wrap.salt, wrap.iterations), wrap.blob)

    private fun derive(passphrase: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, iterations, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    private fun aes(encrypt: Boolean, key: ByteArray, input: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val secret = SecretKeySpec(key, "AES")
        return if (encrypt) {
            cipher.init(Cipher.ENCRYPT_MODE, secret)
            cipher.iv + cipher.doFinal(input)
        } else {
            require(input.size > IV_BYTES)
            cipher.init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(TAG_BITS, input, 0, IV_BYTES))
            cipher.doFinal(input, IV_BYTES, input.size - IV_BYTES)
        }
    }

    private fun writeBlock(data: DataOutputStream, block: ByteArray) {
        data.writeShort(block.size)
        data.write(block)
    }

    private fun bodyOf(bytes: ByteArray): ByteArray {
        val data = DataInputStream(ByteArrayInputStream(bytes))
        data.skipFully(MAGIC.size)
        val flags = data.readUnsignedByte()
        if (flags and FLAG_DEVICE != 0) data.skipFully(data.readUnsignedShort())
        if (flags and FLAG_PASS != 0) {
            data.skipFully(data.readUnsignedShort())
            data.readInt()
            data.skipFully(data.readUnsignedShort())
        }
        if (flags and FLAG_RAW != 0) data.skipFully(data.readUnsignedShort())
        val size = data.readInt()
        require(size in 1..bytes.size)
        return ByteArray(size).also { data.readFully(it) }
    }

    /** Reads the wrappers; the body is handled by [bodyOf] because it is the large part. */
    private fun parse(bytes: ByteArray): Header {
        require(isEnvelope(bytes)) { "not an account envelope" }
        val data = DataInputStream(ByteArrayInputStream(bytes))
        data.skipFully(MAGIC.size)
        val flags = data.readUnsignedByte()
        val deviceWrap = if (flags and FLAG_DEVICE != 0) readBlock(data) else null
        val passWrap = if (flags and FLAG_PASS != 0) {
            val salt = ByteArray(data.readUnsignedShort()).also { data.readFully(it) }
            val iterations = data.readInt()
            // The count comes from the file: a truncated/tampered value either hangs the UI for
            // minutes (huge) or silently weakens the passphrase (tiny). Bound both ends on read.
            require(iterations in 200_000..1_000_000) { "invalid PBKDF2 iteration count" }
            PassWrap(salt, iterations, readBlock(data))
        } else {
            null
        }
        val raw = if (flags and FLAG_RAW != 0) readBlock(data) else null
        return Header(deviceWrap, passWrap, raw)
    }

    private fun readBlock(data: DataInputStream): ByteArray =
        ByteArray(data.readUnsignedShort()).also { data.readFully(it) }

    private fun DataInputStream.skipFully(count: Int) {
        var left = count
        while (left > 0) {
            val skipped = skipBytes(left)
            check(skipped > 0) { "truncated envelope" }
            left -= skipped
        }
    }
}
