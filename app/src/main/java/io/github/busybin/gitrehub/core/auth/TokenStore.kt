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

    /**
     * Opt-in only: keeps the data key inside the account file so a restored copy of that file
     * opens without any user input. Off by default — the file would otherwise carry its own key.
     */
    private const val KEY_IN_BACKUP = "accounts.keyInBackup"

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Volatile
    private var state: AccountFile? = null

    @Volatile
    private var file: File? = null

    /** Data key of the current envelope; reused so both wrappers stay valid across saves. */
    private var dek: ByteArray? = null
    private var passWrap: AccountEnvelope.PassWrap? = null
    private val deviceKey: DeviceKey = KeystoreDeviceKey.accounts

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
        stripRawKeyUnlessOptedIn()
        // Pre-envelope builds left the enterprise token and OTP codes in plaintext MMKV. No
        // current code writes them any more; the envelope session token is the only credential.
        // Wipe the residue so nothing reads it back (keys are the legacy MMKV names).
        PrefHelper.clearKey<String>("enterprise_token")
        PrefHelper.clearKey<String>("enterprise_otp_code")
        PrefHelper.clearKey<String>("otp_code")
    }

    /**
     * Undoes the old default-on behaviour deliberately: files written while keeping the key in
     * the file was the default carry their own data key in the clear, so anyone who copies
     * `accounts.bin` can read every token in it. On the first launch after the update, an
     * install that never explicitly turned the option on gets the raw key stripped again —
     * the device-keystore wrapper remains, so this device keeps signing in exactly as before.
     *
     * Two cases are left alone: the user explicitly opted in (the preference is on), and a file
     * this device's keystore cannot open (it was unlocked through the raw key itself, so
     * stripping it would brick the accounts). A locked file is never touched here either.
     */
    private fun stripRawKeyUnlessOptedIn() {
        // One-time migration: once an inspection has completed (stripped, or nothing to strip),
        // later launches skip the file read entirely. The marker is only set on paths where the
        // file was fully inspected; a keystore that cannot open it yet leaves no marker, so the
        // next launch retries instead of deciding forever on a transient failure.
        if (PrefHelper.getBoolean("raw_key_stripped_v1")) return
        if (needsUnlock || keepKeyInBackup()) return
        val target = file ?: return
        val snapshot = state ?: return
        if (snapshot.accounts.isEmpty()) return
        val bytes = runCatching { target.readBytes() }.getOrNull() ?: return
        if (!AccountEnvelope.isEnvelope(bytes) || !AccountEnvelope.hasRawKey(bytes)) {
            PrefHelper.putAny("raw_key_stripped_v1", true)
            return
        }
        if (!AccountEnvelope.canOpenOnDevice(bytes, deviceKey)) return
        persist(snapshot)
        PrefHelper.putAny("raw_key_stripped_v1", true)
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
        val wasLocked = locked
        if (locked) {
            // "Sign in again" is an explicit choice to abandon the sealed file. Copy it aside
            // under a .lost name instead of silently replacing the only recovery path — a copy,
            // not a rename, so a failed save below leaves the sealed file exactly where it was.
            val sealed = file ?: return false
            runCatching {
                sealed.copyTo(File(sealed.parentFile, "$FILE_NAME.lost-${System.currentTimeMillis()}"))
            }
            locked = false
            needsUnlock = false
            unlockRequested.value = false
            // The sealed file's wrappers belong to its data key, which this new file does not
            // reuse; carrying them over would leave an unwrap that yields the wrong key.
            dek = null
            passWrap = null
        }
        val snapshot = state ?: AccountFile()
        // Same login replaces that entry; same stable id under a new login (GitHub rename
        // re-login) replaces the old-login entry too, or the same token would survive sign-out
        // of the renamed account under the old name.
        val others = snapshot.accounts.filterNot { existing ->
            existing.login.equals(account.login, ignoreCase = true) ||
                (account.id != 0L && existing.id == account.id)
        }
        val next = AccountFile(
            current = if (makeCurrent) account.login else snapshot.current,
            accounts = others + account,
        )
        if (!persist(next)) {
            if (wasLocked) {
                locked = true
                needsUnlock = true
                unlockRequested.value = true
            }
            return false
        }
        state = next
        seedTokenMirror()
        return true
    }

    @Synchronized
    fun updateProfile(login: String, name: String?, avatarUrl: String?, scopes: List<String>?): Boolean {
        val snapshot = state ?: return false
        var matched = false
        val updated = snapshot.accounts.map { account ->
            if (!account.login.equals(login, ignoreCase = true)) account
            else {
                matched = true
                account.copy(
                    name = name ?: account.name,
                    avatarUrl = avatarUrl ?: account.avatarUrl,
                    scopes = scopes ?: account.scopes,
                )
            }
        }
        if (!matched) return false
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
        PrefHelper.clearKey<Boolean>(KEY_IN_BACKUP)
        forgetLegacyToken()
        PrefGetter.token = null
    }

    private fun readFile(): AccountFile {
        val target = file ?: return AccountFile()
        if (!target.exists()) return AccountFile()
        val bytes = try {
            target.readBytes()
        } catch (readError: Exception) {
            // The file is there but could not be read (transient IO error). Pretending it is
            // absent would let the next save silently replace every stored account, so lock
            // the store for this run instead: an explicit sign-in copies the file aside first.
            locked = true
            needsUnlock = false
            unlockRequested.value = false
            return AccountFile()
        }
        if (bytes.isNotEmpty() && !AccountEnvelope.isEnvelope(bytes)) return migrateLegacy(target, bytes)
        passWrap = runCatching { AccountEnvelope.passWrap(bytes) }.getOrNull()
        return when (val opened = AccountEnvelope.open(bytes, deviceKey)) {
            is AccountEnvelope.Opened.Ok -> {
                dek = opened.dek
                // Verified envelope, undecodable payload (schema drift): never overwrite the
                // only copy with an empty snapshot — abandon() keeps it aside instead.
                decode(opened.plain) ?: abandon(target)
            }

            AccountEnvelope.Opened.Locked -> {
                // Keystore reset: the file is fine, the device key is not. Never delete or
                // overwrite it, the passphrase wrapper is the only way back in (Lessons 109).
                locked = true
                needsUnlock = true
                unlockRequested.value = true
                AccountFile()
            }

            AccountEnvelope.Opened.Unreadable -> {
                // The envelope parses but no wrapper opens it. That is indistinguishable from a
                // transient keystore failure (a daemon restart makes unwrap return null), so
                // abandoning the file here signed every account out on a hiccup. Keep the file
                // exactly where it is and stay locked without an unlock prompt (a passphrase
                // wrapper would have reported Locked): an explicit sign-in copies the sealed
                // file aside through the locked upsert path, so nothing stays reachable, but
                // nothing is destroyed on a guess either.
                locked = true
                needsUnlock = false
                unlockRequested.value = false
                AccountFile()
            }
        }
    }

    /** Adopts a v1 file (whole payload wrapped by the keystore) and rewrites it as an envelope. */
    private fun migrateLegacy(target: File, bytes: ByteArray): AccountFile {
        val plain = deviceKey.unwrap(bytes) ?: return abandon(target)
        val snapshot = decode(plain) ?: return abandon(target)
        dek = AccountEnvelope.newDek()
        passWrap = null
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

    /** Null when the payload does not decode; callers must not overwrite the file in that case. */
    private fun decode(plain: ByteArray): AccountFile? =
        runCatching { json.decodeFromString(AccountFile.serializer(), plain.decodeToString()) }
            .getOrNull()

    @Synchronized
    fun unlock(passphrase: String): Boolean {
        val target = file ?: return false
        val bytes = runCatching { target.readBytes() }.getOrNull() ?: return false
        val opened = AccountEnvelope.open(bytes, deviceKey, passphrase) as? AccountEnvelope.Opened.Ok
            ?: return false
        val snapshot = decode(opened.plain) ?: return false
        val previousDek = dek
        val previousPass = passWrap
        dek = opened.dek
        passWrap = runCatching { AccountEnvelope.passWrap(bytes) }.getOrNull()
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
     * False by default: the account file must not carry its own data key, or anyone who copies
     * `accounts.bin` can read every token in it. Turning it on is for a restic/restoid-style
     * copy of the app data that should log straight back in after a restore; with it off, a
     * restore needs the recovery passphrase instead. Android system backup never contains the
     * file either way (`allowBackup="false"`), and neither does the in-app settings export.
     */
    fun keepKeyInBackup(): Boolean =
        runCatching { PrefHelper.getBoolean(KEY_IN_BACKUP, false) }.getOrDefault(false)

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
        // The file must keep at least one wrapper that survives a new device: the passphrase
        // being removed, or the raw key the user explicitly opted into keeping in the file.
        // Dropping the passphrase while the raw key is absent would leave only the keystore
        // wrapper, and a restore elsewhere would open nothing. Refuse instead of silently
        // turning the raw key on as a side effect — that downgrade is the user's call in the
        // settings toggle, where the warning is in front of them.
        if (!keepKeyInBackup()) return false
        val previous = passWrap
        passWrap = null
        if (!persist(snapshot)) {
            passWrap = previous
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
        // With the raw key off by default, a failed device wrap (keystore dying between read
        // and save) would seal a file with no wrapper at all — permanently unreadable, and the
        // read path would abandon it. Refuse to save in that state and keep the old file.
        if (!AccountEnvelope.hasAnyWrapper(sealedBytes)) return false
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
            // The file content is fsynced; the rename's directory entry is not, so a power loss
            // right after a reported-successful save could roll the name back to the old file
            // (or none). Sync the parent directory too; filesystems that refuse simply skip it.
            runCatching {
                val parent = target.parentFile ?: return@runCatching
                val fd = android.system.Os.open(parent.absolutePath, android.system.OsConstants.O_RDONLY, 0)
                try {
                    android.system.Os.fsync(fd)
                } finally {
                    android.system.Os.close(fd)
                }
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
