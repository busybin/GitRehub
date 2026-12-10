package io.github.busybin.gitrehub.core.auth

import coil.imageLoader
import io.github.busybin.gitrehub.App
import io.github.busybin.gitrehub.core.model.User
import io.github.busybin.gitrehub.core.net.GitHubApi
import io.github.busybin.gitrehub.core.offline.DraftQueue
import io.github.busybin.gitrehub.core.offline.RepoPackSyncer
import io.github.busybin.gitrehub.core.offline.OfflineSaves
import io.github.busybin.gitrehub.core.notify.NotificationPoster
import io.github.busybin.gitrehub.core.offline.RepoPacks
import io.github.busybin.gitrehub.provider.tasks.notification.NotificationForegroundService
import io.github.busybin.gitrehub.helper.LocalAccountTraces
import io.github.busybin.gitrehub.helper.PrefGetter
import io.github.busybin.gitrehub.provider.rest.HttpCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** What the account switcher shows: the account in use plus the other stored ones. */
data class StoredAccounts(
    val current: StoredAccount?,
    val others: List<StoredAccount>,
    /** Enterprise accounts are kept (so a switch back home does not lose them) but cannot be driven. */
    val enterpriseCount: Int,
) {
    val isEmpty: Boolean get() = current == null && others.isEmpty()
}

/**
 * The signed-in session: which account, which token, and the transitions between accounts.
 *
 * Tokens live in [TokenStore] (encrypted file); this object only decides which one is current and
 * keeps the in-memory `PrefGetter.token` mirror in step (it is what the legacy OkHttp interceptors
 * read; it is never written to disk).
 */
object Session {

    private val _accountRevision = MutableStateFlow(0)

    /** Bumped when the stored account changes (profile edit, login, switch), so the drawer reloads. */
    val accountRevision: StateFlow<Int> = _accountRevision.asStateFlow()

    val isLoggedIn: Boolean get() = TokenStore.current() != null

    /** `PATCH /user` needs the `user` scope; an unknown scope list (fine-grained token) tries anyway. */
    val canEditProfile: Boolean
        get() = TokenStore.scopes().let { it.isEmpty() || it.contains("user") }

    /**
     * Serializes every account-changing operation. Login, switch, removal, legacy import and
     * sign-out all read-modify-write the same store and tear down the same caches; interleaved
     * runs could restore a stale token mirror or clear the next account's drafts. Read-only
     * operations (currentAccount/accounts/remoteUser) stay outside the lock.
     */
    private val accountMutex = kotlinx.coroutines.sync.Mutex()

    suspend fun currentAccount(): StoredAccount? = TokenStore.current()

    suspend fun accounts(): StoredAccounts {
        val all = TokenStore.accounts()
        val current = TokenStore.current()
        return StoredAccounts(
            current = current,
            others = all.filter { !it.isEnterprise && !it.login.equals(current?.login, true) },
            enterpriseCount = all.count { it.isEnterprise && !it.login.equals(current?.login, true) },
        )
    }

    /** `GET /user` for the account in use, stored back so the drawer/profile show fresh fields. */
    suspend fun remoteUser(): User {
        val response = GitHubApi.currentUser()
        val user = response.value
        require(user.login.isNotBlank()) { "GET /user returned no login" }
        storeRemoteUser(user, response.scopes)
        return user
    }

    /**
     * Writes fresh profile data into the stored account, keeping the token. Returns the same user,
     * so callers can render it right away.
     */
    suspend fun storeRemoteUser(user: User, scopes: Set<String>? = null): User {
        if (TokenStore.updateProfile(user.login, user.name, user.avatarUrl, scopes?.toList())) {
            _accountRevision.value = _accountRevision.value + 1
        }
        return user
    }

    /**
     * Signs in with a personal access token. The token is validated **before** it is stored: a
     * failed validation used to leave the app "signed in" with no account, so every request came
     * back unauthorized until the next launch.
     */
    suspend fun loginWithToken(token: String): User =
        kotlinx.coroutines.sync.withLock(accountMutex) { loginWithTokenLocked(token) }

    private suspend fun loginWithTokenLocked(token: String): User {
        val clean = token.trim()
        val response = GitHubApi.currentUser(clean)
        val user = response.value
        require(user.login.isNotBlank()) { "GET /user returned no login" }

        val account = StoredAccount(
            id = user.id,
            login = user.login,
            name = user.name,
            avatarUrl = user.avatarUrl,
            token = clean,
            scopes = response.scopes?.toList().orEmpty(),
        )
        val previous = TokenStore.current()?.login
        // Shared caches and queued drafts go BEFORE the stored token changes: a request or
        // draft already in flight must keep answering for the account it started under, never
        // serve the previous account's cached pages or text to the new one. Draft sends are
        // also pinned to their account's token (DraftQueue), so this ordering closes the rest.
        HttpCache.clear()
        clearImageCaches()
        val draftSnapshot =
            if (previous != null && !previous.equals(account.login, ignoreCase = true)) {
                DraftQueue.snapshot().also { DraftQueue.clear() }
            } else {
                null
            }
        if (!TokenStore.upsert(account, makeCurrent = true)) {
            // The sign-in never landed: putting the previous account's drafts back is the least
            // surprising outcome — they were never ours to destroy.
            draftSnapshot?.let { DraftQueue.restoreSnapshot(it) }
            throw IllegalStateException("Could not save the account")
        }
        // A manual sign-in supersedes the pre-envelope plaintext token: leaving it in MMKV let
        // a later sign-out resurrect the old account through importLegacyAccount().
        TokenStore.forgetLegacyToken()
        // A pack download belongs to the account that started it; stop it once the sign-in is
        // safely stored (cancelling first used to kill the download even when sign-in failed).
        RepoPackSyncer.cancelAndJoin(silent = true)
        if (previous != null && !previous.equals(account.login, ignoreCase = true)) {
            clearOfflineCopies(previous)
        }
        PrefGetter.token = account.token
        _accountRevision.value = _accountRevision.value + 1
        return user
    }

    /**
     * Adopts the pre-rewrite account (the token the old build left in MMKV) once, by asking GitHub
     * whose token it is. Best-effort: offline on first launch just means no import and a normal
     * login screen.
     */
    suspend fun importLegacyAccount(): Boolean =
        kotlinx.coroutines.sync.withLock(accountMutex) { importLegacyAccountLocked() }

    private suspend fun importLegacyAccountLocked(): Boolean {
        if (TokenStore.current() != null) {
            // A stored account supersedes the plaintext legacy copy; a process death between
            // the original upsert and forgetLegacyToken() used to leave it behind forever.
            TokenStore.forgetLegacyToken()
            return false
        }
        // Locked means a sealed file is waiting for the recovery passphrase; importing here
        // would take the upsert path that sets the sealed file aside without any explicit
        // sign-in action from the user.
        if (TokenStore.isLocked) return false
        val token = TokenStore.legacyToken() ?: return false
        val response = try {
            GitHubApi.currentUser(token)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (t: Throwable) {
            // A dead legacy token (401) will never become valid; drop it instead of retrying a
            // doomed /user call on every launch.
            if ((t as? io.github.busybin.gitrehub.core.net.ApiException)?.error?.status == 401) {
                TokenStore.forgetLegacyToken()
            }
            return false
        }
        val user = response.value
        if (user.login.isBlank()) return false
        val account = StoredAccount(
            id = user.id,
            login = user.login,
            name = user.name,
            avatarUrl = user.avatarUrl,
            token = token,
            scopes = response.scopes?.toList().orEmpty(),
        )
        // The network call above took time; a manual sign-in may have completed meanwhile.
        // Recheck before adopting the legacy account as current.
        if (TokenStore.current() != null || TokenStore.isLocked) return false
        if (!TokenStore.upsert(account, makeCurrent = true)) return false
        TokenStore.forgetLegacyToken()
        HttpCache.clear()
        clearImageCaches()
        PrefGetter.token = token
        _accountRevision.value = _accountRevision.value + 1
        return true
    }

    /**
     * Drops a token with no usable account behind it (a failed login of the old build could leave
     * exactly that), and re-seeds the in-memory token from the encrypted store on every launch.
     */
    suspend fun repairSession() {
        val current = TokenStore.current()
        if (current == null) {
            if (PrefGetter.token != null) PrefGetter.clearCredentials()
            return
        }
        if (current.token.isBlank()) {
            logout()
            return
        }
        PrefGetter.token = current.token
    }

    /**
     * Switches accounts. The disk cache must go with it: OkHttp keeps one entry per URL, so pages
     * of the account just left must not be answerable for the one being entered.
     */
    suspend fun switchTo(login: String): Boolean =
        kotlinx.coroutines.sync.withLock(accountMutex) { switchToLocked(login) }

    private suspend fun switchToLocked(login: String): Boolean {
        val current = TokenStore.current()
        // Already on that account (e.g. a notification tap racing the account switcher):
        // doing the full clear cycle would wipe this account's own offline copies and drafts.
        if (current != null && current.login.equals(login, ignoreCase = true)) return true
        // Validate the target before cancelling anything: switching to a vanished account
        // must not abort a pack download that is still valid for the current session.
        val target = TokenStore.accounts().firstOrNull { it.login.equals(login, ignoreCase = true) }
            ?: return false
        val previous = current?.login
        val previousToken = current?.token
        RepoPackSyncer.cancelAndJoin(silent = true)
        // Caches and drafts go before the stored token changes (see loginWithToken); the
        // previous account's offline copies go only after the switch is safely stored.
        HttpCache.clear()
        clearImageCaches()
        // Drafts are the account's own text; they must not be shown or sent under the next account.
        val draftSnapshot = DraftQueue.snapshot()
        DraftQueue.clear()
        if (!TokenStore.setCurrent(target.login)) {
            draftSnapshot.let { DraftQueue.restoreSnapshot(it) }
            return false
        }
        previous?.let { clearOfflineCopies(it) }
        io.github.busybin.gitrehub.core.net.GitHubClient.evictTokenClient(previousToken)
        PrefGetter.token = TokenStore.current()?.token
        _accountRevision.value = _accountRevision.value + 1
        return true
    }

    /** Forgets a stored account; the current one can only be left through [logout]. */
    suspend fun removeAccount(login: String): Boolean =
        kotlinx.coroutines.sync.withLock(accountMutex) { removeAccountLocked(login) }

    private suspend fun removeAccountLocked(login: String): Boolean {
        // Same reason as switchTo/logout: a worker still writing into the pack directory would
        // recreate it after the wipe, and recover() would then adopt the half-written pack back
        // into the index for an account that is gone.
        RepoPackSyncer.cancelAndJoin(silent = true)
        val removedToken =
            TokenStore.accounts().firstOrNull { it.login.equals(login, ignoreCase = true) }?.token
        val removed = TokenStore.remove(login)
        if (removed) io.github.busybin.gitrehub.core.net.GitHubClient.evictTokenClient(removedToken)
        // Only wipe the account's offline copies once the removal is actually stored; clearing
        // first destroyed them even when remove() refused (still current, or the save failed).
        if (removed) {
            clearOfflineCopies(login)
            clearImageCaches()
        }
        // Removing the last account leaves the app signed out, and logout() will never run: wipe
        // the browsing traces here so "no accounts left" really means "nothing readable left".
        if (removed && TokenStore.accounts().isEmpty()) {
            runCatching { LocalAccountTraces.clear() }
            runCatching { DraftQueue.clear() }
            runCatching { OfflineSaves.clearAll() }
            runCatching { RepoPacks.clearAll() }
        }
        return removed
    }

    /** Signs out: the account leaves the encrypted store and the in-memory token with it. */
    suspend fun logout() = kotlinx.coroutines.sync.withLock(accountMutex) { logoutLocked() }

    private suspend fun logoutLocked() {
        RepoPackSyncer.cancelAndJoin(silent = true)
        val previous = TokenStore.current()?.login
        val previousToken = TokenStore.current()?.token
        // Shared caches go before the stored token changes (see loginWithToken); the account's
        // own offline copies and traces go only after the removal is safely stored.
        HttpCache.clear()
        clearImageCaches()
        val cleared = TokenStore.clearCurrent()
        if (!cleared && previous != null) {
            // The removal never reached disk: the account is still stored, so clearing the
            // in-memory mirrors here would fake a sign-out that the next launch undoes.
            return
        }
        io.github.busybin.gitrehub.core.net.GitHubClient.evictTokenClient(previousToken)
        // The pre-envelope plaintext token must not resurrect this account on the next launch.
        TokenStore.forgetLegacyToken()
        if (cleared) {
            previous?.let { clearOfflineCopies(it) }
            // Signing out wipes the browsing traces too: their keys name private repositories.
            runCatching { LocalAccountTraces.clear() }
            // The MMKV key is gone, but the in-memory queue would write it back on the next login.
            runCatching { DraftQueue.clear() }
            // Signing out of the last account leaves no readable copy anywhere on the device.
            if (TokenStore.accounts().isEmpty()) runCatching { OfflineSaves.clearAll() }
        }
        // Shade rows name private repositories and quote comment text: sign-out removes them
        // (tapping one would land on the deleted account's dead token), and the foreground
        // poller stops with the session instead of watching for an account that is gone.
        runCatching { NotificationPoster.clearThreadRows(App.getInstance()) }
        // Stop only: the foreground preference itself survives sign-out and re-login.
        runCatching { NotificationForegroundService.stop(App.getInstance()) }
        PrefGetter.clearCredentials()
        _accountRevision.value = _accountRevision.value + 1
    }

    /**
     * Saved threads are private content, so they never outlive the account that saved them — even
     * when the user only switches to another account for a minute.
     *
     * Browsing traces are handled separately: they are wiped on sign-out ([logout]) but kept across
     * switches, because they are what keeps already-read threads from turning unread again.
     */
    /**
     * Drops Coil's memory and disk image caches. Private-repository README images are fetched
     * with the account token and cached by URL (see ImageAuthInterceptor), so they must not
     * survive into another account — the same reason [HttpCache] is cleared on every switch.
     */
    private suspend fun clearImageCaches() {
        withContext(Dispatchers.IO) {
            runCatching {
                val loader = App.getInstance().imageLoader
                loader.memoryCache?.clear()
                loader.diskCache?.clear()
            }
        }
    }

    private suspend fun clearOfflineCopies(login: String) = withContext(Dispatchers.IO) {
        runCatching { OfflineSaves.clearAccount(login) }
        runCatching { RepoPacks.clearAccount(login) }
    }
}
