package io.github.busybin.gitrehub.core.auth

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/**
 * The account envelope is the only thing standing between a restic restore and a lost login, so
 * the cases that matter are: device key lost, passphrase present, passphrase wrong, file corrupt.
 */
class AccountEnvelopeTest {

    private class FakeDeviceKey(raw: ByteArray) : DeviceKey {
        private val secret: SecretKey = SecretKeySpec(raw, "AES")
        override fun key(): SecretKey = secret
    }

    private val phoneA = FakeDeviceKey(ByteArray(32) { 1 })
    private val phoneB = FakeDeviceKey(ByteArray(32) { 2 })
    private val payload = """{"current":"me","accounts":[{"login":"me","token":"t0ken"}]}""".toByteArray()

    @Test
    fun roundTripWithDeviceKeyOnly() {
        val dek = AccountEnvelope.newDek()
        val sealed = AccountEnvelope.seal(payload, dek, phoneA, passphrase = null, previousPass = null, keepRawKey = false)
        val opened = AccountEnvelope.open(sealed, phoneA) as AccountEnvelope.Opened.Ok
        assertArrayEquals(payload, opened.plain)
        assertNull(AccountEnvelope.passWrap(sealed))
    }

    @Test
    fun passphraseWrapperSurvivesWhenItIsNotRepeated() {
        val dek = AccountEnvelope.newDek()
        val first = AccountEnvelope.seal(payload, dek, phoneA, passphrase = "correct horse", previousPass = null, keepRawKey = false)
        val pass = AccountEnvelope.passWrap(first)
        assertNotNull(pass)
        // A later save without the passphrase (it is not kept in memory) must keep the wrapper.
        val second = AccountEnvelope.seal(payload, dek, phoneA, passphrase = null, previousPass = pass, keepRawKey = false)
        assertEquals(AccountEnvelope.Opened.Locked, AccountEnvelope.open(second, phoneB))
        val opened = AccountEnvelope.open(second, phoneB, "correct horse") as AccountEnvelope.Opened.Ok
        assertArrayEquals(payload, opened.plain)
    }

    @Test
    fun newDeviceKeyLockInsteadOfWiping() {
        val dek = AccountEnvelope.newDek()
        val sealed = AccountEnvelope.seal(payload, dek, phoneA, passphrase = "correct horse", previousPass = null, keepRawKey = false)
        // A factory reset / ROM reflash gives fresh keystore keys: nothing decrypts until the
        // user types the passphrase, but the file is never reported as unreadable.
        assertEquals(AccountEnvelope.Opened.Locked, AccountEnvelope.open(sealed, phoneB))
        assertEquals(AccountEnvelope.Opened.Locked, AccountEnvelope.open(sealed, phoneB, "wrong horse"))
        assertTrue(AccountEnvelope.open(sealed, phoneB, "correct horse") is AccountEnvelope.Opened.Ok)
    }

    @Test
    fun deviceKeyWithoutPassphraseIsUnreadableNotLocked() {
        val dek = AccountEnvelope.newDek()
        val sealed = AccountEnvelope.seal(payload, dek, phoneA, passphrase = null, previousPass = null, keepRawKey = false)
        assertEquals(AccountEnvelope.Opened.Unreadable, AccountEnvelope.open(sealed, phoneB))
    }

    @Test
    fun bodyTamperingIsRejected() {
        val dek = AccountEnvelope.newDek()
        val sealed = AccountEnvelope.seal(payload, dek, phoneA, passphrase = "correct horse", previousPass = null, keepRawKey = false)
        sealed[sealed.lastIndex] = (sealed.last().toInt() xor 0x5a).toByte()
        // A passphrase wrapper is present, so the open is reported Locked, not Unreadable:
        // a stale device wrap can unwrap cleanly to an old data key and fail the body while
        // the passphrase wrapper still holds the right one — only trying the passphrase can
        // tell stale-wrap from corrupt-body, so the recovery prompt is the correct answer.
        // (TokenStore keeps the file either way; nothing is abandoned on this signal.)
        assertEquals(AccountEnvelope.Opened.Locked, AccountEnvelope.open(sealed, phoneA))
    }

    @Test
    fun bodyTamperingWithoutPassphraseWrapperIsUnreadable() {
        val dek = AccountEnvelope.newDek()
        val sealed = AccountEnvelope.seal(payload, dek, phoneA, passphrase = null, previousPass = null, keepRawKey = false)
        sealed[sealed.lastIndex] = (sealed.last().toInt() xor 0x5a).toByte()
        // No passphrase wrapper to fall back on: nothing can open this file.
        assertEquals(AccountEnvelope.Opened.Unreadable, AccountEnvelope.open(sealed, phoneA))
    }

    @Test
    fun legacyFileIsNotAnEnvelope() {
        val legacy = ByteArray(40) { 7 }
        assertEquals(false, AccountEnvelope.isEnvelope(legacy))
        assertEquals(AccountEnvelope.Opened.Unreadable, AccountEnvelope.open(legacy, phoneA))
    }

    @Test
    fun rawKeyOpensAfterTheDeviceKeyIsGone() {
        val dek = AccountEnvelope.newDek()
        val sealed = AccountEnvelope.seal(payload, dek, phoneA, passphrase = null, previousPass = null, keepRawKey = true)
        assertTrue(AccountEnvelope.hasRawKey(sealed))
        // "Keep the key in the backup": a restored file on a reflashed device logs straight in.
        val opened = AccountEnvelope.open(sealed, phoneB) as AccountEnvelope.Opened.Ok
        assertArrayEquals(payload, opened.plain)
    }

    @Test
    fun rawKeyCanBeTurnedOff() {
        val dek = AccountEnvelope.newDek()
        val sealed = AccountEnvelope.seal(payload, dek, phoneA, passphrase = null, previousPass = null, keepRawKey = false)
        assertEquals(false, AccountEnvelope.hasRawKey(sealed))
        assertEquals(AccountEnvelope.Opened.Unreadable, AccountEnvelope.open(sealed, phoneB))
    }

    @Test
    fun rawKeyAndPassphraseCanCoexist() {
        val dek = AccountEnvelope.newDek()
        val sealed = AccountEnvelope.seal(payload, dek, phoneA, passphrase = "correct horse", previousPass = null, keepRawKey = true)
        assertTrue(AccountEnvelope.open(sealed, phoneB) is AccountEnvelope.Opened.Ok)
        val opened = AccountEnvelope.open(sealed, phoneB, "correct horse") as AccountEnvelope.Opened.Ok
        assertArrayEquals(payload, opened.plain)
    }
}
