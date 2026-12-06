package io.github.busybin.gitrehub.core.auth

import android.content.Context
import io.github.busybin.gitrehub.helper.PrefGetter
import io.github.busybin.gitrehub.helper.PrefHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream

/**
 * One stored account. The token is part of this object because the file it lives in is encrypted
 * as a whole (see [AccountEnvelope]); it is never written anywhere else.
 */
@Serializable
data class StoredAccount(
    val id: Long = 0,
    val login: String,
    val name: String? = null,
    val avatarUrl: String? = null,
    val token: String,
    val scopes: List<String> = emptyList(),
    /** GitHub Enterprise accounts are stored (so they are not lost) but cannot be driven by this UI. */
    val isEnterprise: Boolean = false,
)

@Serializable
internal data class AccountFile(
    val current: String? = null,
    val accounts: List<StoredAccount> = emptyList(),
)

/**
 * The account list and the token in use, encrypted at rest.
 *
 * This is the only place a token is persisted. `PrefGetter.token` is an in-memory mirror for the
 * OkHttp interceptors and never reaches disk.
 *
 * One-time migration: [Session.importLegacyAccount] adopts the token the pre-rewrite build left in
 * MMKV (see [legacyToken]); this object only exposes it and removes it again.
 */
object TokenStore {

    private const val FILE_NAME = "accounts.bin"
    private const val LEGACY_TOKEN_KEY = "token"
    private const val MIN_PASSPHRASE = 8

    /** Keeps the data key inside the file so a restored backup opens without any user input. */
    private const val KEY_IN_BACKUP = "accounts.keyInBackup"

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Volatile
    private var state: AccountFile? = null

    @Volatile
    private var file: File? = null

    /** Data key of the current envelope; reused so both wrappers stay valid across saves. */
    private var dek: ByteArray? = null
    private var passWrap: AccountEnvelope.PassWrap? = null
    private val deviceKey: DeviceKey = KeystoreDeviceKey

    /** Set when the device key can no longer open the file but a passphrase wrapper exists. */
    @Volatile
    var needsUnlock: Boolean = false
        private set

    /**
     * Sticky lock. `skipUnlock()` only dismisses the dialog; the file is still sealed with a key
     * we do not have. Every write must stay blocked until `unlock()` succeeds or the user starts a
     * fresh account (which renames the old file aside for forensics first).
     */
    private var locked = false

    val isLocked: Boolean get() = locked

    /** UI hook: flips to true when the recovery passphrase dialog has to be shown. */
    val unlockRequested = MutableStateFlow(false)

    /** Loads the file once, imports the legacy accounts on first run, and seeds the token mirror. */
    @Synchronized
    fun init(context: Context) {
        if (state != null) return
        file = File(context.applicationContext.filesDir, FILE_NAME)
        state = readFile()
        seedTokenMirror()
        upgradeKeyInBackup()
    }

    /**
     * Files written before "keep the key in the backup" became the default get the raw key added on
     * the first launch after the update, so an existing install is covered without the user having
     * to edit anything.
     */
    private fun upgradeKeyInBackup() {
        if (needsUnlock || !keepKeyInBackup()) return
        val target = file ?: return
        val snapshot = state ?: return
        val bytes = runCatching { target.readBytes() }.getOrNull() ?: return
        if (!AccountEnvelope.isEnvelope(bytes) || AccountEnvelope.hasRawKey(bytes)) return
        persist(snapshot)
    }

    fun current(): StoredAccount? {
        val snapshot = state ?: return null
        return snapshot.accounts.firstOrNull { it.login.equals(snapshot.current, ignoreCase = true) }
    }

    fun accounts(): List<StoredAccount> = state?.accounts.orEmpty()

    fun token(): String? = current()?.token

    /** Token of one stored account, for the background pollers that act for every account. */
    fun tokenFor(login: String): String? =
        accounts().firstOrNull { it.login.equals(login, ignoreCase = true) }?.token

    fun scopes(): List<String> = current()?.scopes.orEmpty()

    /** Adds or replaces an account; false means the file could not be written. */
    @Synchronized
    fun upsert(account: StoredAccount, makeCurrent: Boolean): Boolean {
        if (locked) {
            // "Sign in again" is an explicit choice to abandon the sealed file. Preserve it
            // under a .lost name instead of silently replacing the only recovery path.
            val sealed = file ?: return false
            abandon(sealed)
            locked = false
            needsUnlock = false
            unlockRequested.value = false
        }
        val snapshot = state ?: AccountFile()
        val others = snapshot.accounts.filterNot { it.login.equals(account.login, ignoreCase = true) }
        val next = AccountFile(
            current = if (makeCurrent) account.login else snapshot.current,
            accounts = others + account,
        )
        if (!persist(next)) return false
        state = next
        seedTokenMirror()
        return true
    }

    @Synchronized
    fun updateProfile(login: String, name: String?, avatarUrl: String?, scopes: List<String>?): Boolean {
        val snapshot = state ?: return false
        val updated = snapshot.accounts.map { account ->
            if (!account.login.equals(login, ignoreCase = true)) account
            else account.copy(
                name = name ?: account.name,
                avatarUrl = avatarUrl ?: account.avatarUrl,
                scopes = scopes ?: account.scopes,
            )
        }
        val next = snapshot.copy(accounts = updated)
        if (!persist(next)) return false
        state = next
        return true
    }

    @Synchronized
    fun setCurrent(login: String): Boolean {
        val snapshot = state ?: return false
        val target = snapshot.accounts.firstOrNull { it.login.equals(login, ignoreCase = true) }
            ?: return false
        if (snapshot.current.equals(target.login, ignoreCase = true)) return true
        val next = snapshot.copy(current = target.login)
        if (!persist(next)) return false
        state = next
        seedTokenMirror()
        return true
    }

    /** Forgets a stored account; the current one has to be left through [clearCurrent]. */
    @Synchronized
    fun remove(login: String): Boolean {
        val snapshot = state ?: return false
        if (snapshot.current.equals(login, ignoreCase = true)) return false
        val remaining = snapshot.accounts.filterNot { it.login.equals(login, ignoreCase = true) }
        if (remaining.size == snapshot.accounts.size) return false
        val next = snapshot.copy(accounts = remaining)
        if (!persist(next)) return false
        state = next
        return true
    }

    /** Signs out: the current account is dropped (other accounts stay stored). */
    @Synchronized
    fun clearCurrent(): Boolean {
        val snapshot = state ?: return false
        val remaining = snapshot.accounts.filterNot {
            it.login.equals(snapshot.current, ignoreCase = true)
        }
        val next = AccountFile(current = null, accounts = remaining)
        if (!persist(next)) return false
        state = next
        PrefGetter.token = null
        return true
    }

    /** Drops everything (used by tests and "clear all settings"). */
    @Synchronized
    fun clearAll() {
        state = AccountFile()
        dek = null
        passWrap = null
        locked = false
        needsUnlock = false
        unlockRequested.value = false
        file?.delete()
        PrefGetter.token = null
    }

    private fun readFile(): AccountFile {
        val target = file ?: return AccountFile()
        val bytes = runCatching { target.readBytes() }.getOrNull() ?: return AccountFile()
        if (bytes.isNotEmpty() && !AccountEnvelope.isEnvelope(bytes)) return migrateLegacy(target, bytes)
        passWrap = runCatching { AccountEnvelope.passWrap(bytes) }.getOrNull()
        return when (val opened = AccountEnvelope.open(bytes, deviceKey)) {
            is AccountEnvelope.Opened.Ok -> {
                dek = opened.dek
                decode(opened.plain)
            }

            AccountEnvelope.Opened.Locked -> {
                // Keystore reset: the file is fine, the device key is not. Never delete or
                // overwrite it, the passphrase wrapper is the only way back in (Lessons 109).
                locked = true
                needsUnlock = true
                unlockRequested.value = true
                AccountFile()
            }

            AccountEnvelope.Opened.Unreadable -> abandon(target)
        }
    }

    /** Adopts a v1 file (whole payload wrapped by the keystore) and rewrites it as an envelope. */
    private fun migrateLegacy(target: File, bytes: ByteArray): AccountFile {
        val plain = deviceKey.unwrap(bytes) ?: return abandon(target)
        dek = AccountEnvelope.newDek()
        passWrap = null
        val snapshot = decode(plain)
        state = snapshot
        persist(snapshot)
        return snapshot
    }

    /** Keeps an unreadable file for forensics instead of deleting it, then starts clean. */
    private fun abandon(target: File): AccountFile {
        runCatching { target.renameTo(File(target.parentFile, "$FILE_NAME.lost-${System.currentTimeMillis()}")) }
        dek = null
        passWrap = null
        return AccountFile()
    }

    private fun decode(plain: ByteArray): AccountFile =
        runCatching { json.decodeFromString(AccountFile.serializer(), plain.decodeToString()) }
            .getOrDefault(AccountFile())

    @Synchronized
    fun unlock(passphrase: String): Boolean {
        val target = file ?: return false
        val bytes = runCatching { target.readBytes() }.getOrNull() ?: return false
        val opened = AccountEnvelope.open(bytes, deviceKey, passphrase) as? AccountEnvelope.Opened.Ok
            ?: return false
        val previousDek = dek
        val previousPass = passWrap
        dek = opened.dek
        passWrap = runCatching { AccountEnvelope.passWrap(bytes) }.getOrNull()
        val snapshot = decode(opened.plain)
        // persist() refuses to write while locked, so open the guard only for this write. If the
        // re-wrap fails, restore the lock: a later launch must ask again instead of trusting memory.
        locked = false
        if (!persist(snapshot)) {
            dek = previousDek
            passWrap = previousPass
            locked = true
            needsUnlock = true
            unlockRequested.value = true
            return false
        }
        state = snapshot
        needsUnlock = false
        unlockRequested.value = false
        seedTokenMirror()
        return true
    }

    /** Gives up on unlocking for this run; the file stays on disk untouched. */
    fun skipUnlock() {
        needsUnlock = false
        unlockRequested.value = false
    }

    fun hasRecoveryPassphrase(): Boolean = passWrap != null

    /**
     * True by default: the key is stored in the file, so a restic/restoid restore logs straight in.
     * Off means "whoever copies the file cannot read the accounts", and a restore needs the
     * recovery passphrase instead.
     */
    fun keepKeyInBackup(): Boolean =
        runCatching { PrefHelper.getBoolean(KEY_IN_BACKUP, true) }.getOrDefault(true)

    /**
     * False when the toggle was refused: without a recovery passphrase, a restored backup would be
     * permanently locked out once the raw key is removed. The UI shows why before offering it.
     */
    @Synchronized
    fun setKeepKeyInBackup(value: Boolean): Boolean {
        if (locked) return false
        if (!value && !hasRecoveryPassphrase()) return false
        val previous = keepKeyInBackup()
        PrefHelper.putAny(KEY_IN_BACKUP, value)
        val snapshot = state
        if (snapshot != null && !persist(snapshot)) {
            PrefHelper.putAny(KEY_IN_BACKUP, previous)
            return false
        }
        return true
    }

    /** Adds or replaces the passphrase wrapper. Needs an existing account file (and its data key). */
    @Synchronized
    fun setRecoveryPassphrase(passphrase: String): Boolean {
        if (locked) return false
        val key = dek ?: return false
        if (passphrase.length < MIN_PASSPHRASE) return false
        val previous = passWrap
        passWrap = AccountEnvelope.wrap(key, passphrase)
        val snapshot = state
        if (snapshot != null && !persist(snapshot)) {
            passWrap = previous
            return false
        }
        return true
    }

    @Synchronized
    fun clearRecoveryPassphrase(): Boolean {
        if (locked) return false
        val snapshot = state ?: return false
        // The file must keep at least one wrapper that survives a new device. Dropping the
        // passphrase while the raw key is absent would leave only the keystore wrapper, and a
        // restore elsewhere would open nothing — the file gets abandoned and the accounts are gone.
        // Removing the passphrase is a legitimate privacy choice, so satisfy the invariant the other
        // way: write the data key into the backup, then drop the wrapper.
        val wasInBackup = keepKeyInBackup()
        if (!wasInBackup) {
            PrefHelper.putAny(KEY_IN_BACKUP, true)
            if (dek == null) {
                PrefHelper.putAny(KEY_IN_BACKUP, wasInBackup)
                return false
            }
        }
        val previous = passWrap
        passWrap = null
        if (!persist(snapshot)) {
            passWrap = previous
            if (!wasInBackup) PrefHelper.putAny(KEY_IN_BACKUP, wasInBackup)
            return false
        }
        return true
    }

    /** True only when the new envelope is both sealed and on disk. */
    private fun persist(snapshot: AccountFile): Boolean {
        // A locked file is evidence: no setting toggle, failed unlock or empty snapshot may
        // replace it. Only unlock(), clearAll(), or an explicit new sign-in clears the lock.
        if (locked) return false
        val target = file ?: return false
        val key = dek ?: AccountEnvelope.newDek().also { dek = it }
        val plain = json.encodeToString(AccountFile.serializer(), snapshot).encodeToByteArray()
        val sealedBytes = runCatching {
            AccountEnvelope.seal(
                plain = plain,
                dek = key,
                device = deviceKey,
                passphrase = null,
                previousPass = passWrap,
                keepRawKey = keepKeyInBackup(),
            )
        }.getOrNull() ?: return false
        return runCatching {
            val tmp = File(target.parentFile, "$FILE_NAME.tmp")
            FileOutputStream(tmp).use { out ->
                out.write(sealedBytes)
                // Flushed and fsynced before the rename: a half-written temp is recoverable (it is
                // not the live file), but a power loss between write and rename must not leave the
                // data only in the page cache.
                out.flush()
                out.fd.sync()
            }
            if (!tmp.renameTo(target)) {
                // Never fall back to writing over the live file: an interrupted copy leaves a
                // truncated accounts.bin, whose magic still matches, so the read path calls it
                // Unreadable and abandon() moves the whole account file aside. Keep the old file
                // and report failure instead; the caller re-reads and retries.
                tmp.delete()
                return false
            }
            true
        }.getOrDefault(false)
    }

    private fun seedTokenMirror() {
        PrefGetter.token = current()?.token
    }

    /** Reads the pre-rewrite token so a user who was signed in does not have to sign in again. */
    internal fun legacyToken(): String? =
        runCatching { PrefHelper.getString(LEGACY_TOKEN_KEY) }.getOrNull()?.takeIf { it.isNotBlank() }

    /** Drops the plaintext copy once [Session.importLegacyAccount] has adopted it. */
    internal fun forgetLegacyToken() {
        runCatching { PrefHelper.clearKey<String>(LEGACY_TOKEN_KEY) }
    }
}
