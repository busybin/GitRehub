package io.github.busybin.gitrehub.compose.common

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * In-app update: download the release APK into app-private storage and hand it to the system
 * installer (`ACTION_VIEW` + `application/vnd.android.package-archive`).
 *
 * Unlike the old "detect only" behavior this really downloads and triggers the install; the install
 * itself is still done by the system UI, so nothing beyond the one-time "install unknown apps" grant
 * is needed.
 *
 * The download is never trusted on the release JSON's say-so: the URL must be on a GitHub host,
 * the body must arrive complete under a size cap (into a `.part` file, renamed only when whole),
 * and the finished APK must carry the release signing certificate before any install intent is
 * built for it. The system signature check on upgrade installs helps, but a fresh install has
 * nothing to compare against — the pinned certificate is the check that works there too.
 */
object UpdateInstaller {
    /** One update download at a time, across every settings-page instance. */
    private val downloadInProgress = java.util.concurrent.atomic.AtomicBoolean(false)

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build()
    }

    private val ALLOWED_HOSTS = setOf("github.com", "objects.githubusercontent.com")

    /** Generous ceiling over the ~14 MB release APK; anything bigger is not an update we ship. */
    private const val MAX_APK_BYTES = 200L * 1024 * 1024

    /**
     * SHA-256 of the release signing certificate (CN=GitRehub). Rotation means changing
     * this constant in the same release that rotates the key — installs from before the rotation
     * will then refuse the new APK, which is the system behaviour for a new signer anyway.
     */
    private const val RELEASE_CERT_SHA256 =
        "c42c7adc15075ed7349ef5600dd03ddb45177cf82f615534d8309bc0633f53bc"

    /** True only for https URLs on GitHub's own download hosts. */
    fun isAllowedUpdateUrl(url: String): Boolean = runCatching {
        val uri = URI.create(url)
        uri.scheme.equals("https", ignoreCase = true) &&
            uri.host?.lowercase() in ALLOWED_HOSTS
    }.getOrDefault(false)

    /**
     * Download the APK into `…/files/updates/` and return it; throws on failure. Clears the
     * previous one first. Leaving the caller's coroutine cancels the HTTP call and removes the
     * partial file.
     */
    suspend fun download(context: Context, apkUrl: String, tag: String): File {
        if (!downloadInProgress.compareAndSet(false, true)) {
            throw IOException("update download already in progress")
        }
        try {
            return downloadOnce(context, apkUrl, tag)
        } finally {
            downloadInProgress.set(false)
        }
    }

    private suspend fun downloadOnce(context: Context, apkUrl: String, tag: String): File =
        withContext(Dispatchers.IO) {
            if (!isAllowedUpdateUrl(apkUrl)) throw IOException("refusing non-GitHub update URL")
            val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "updates")
            if (!dir.exists() && !dir.mkdirs()) throw IOException("cannot create ${dir.path}")
            // The previous APK is deliberately NOT deleted here: a "tap to install" notification
            // for it may still be on screen, and the rename below replaces it in place once the
            // new download is complete and verified. Stale files from older naming schemes are
            // swept after the new one is in place.
            val target = File(dir, "gitrehub-update.apk")
            val part = File(dir, "gitrehub-update.apk.part")
            val request = Request.Builder()
                .url(apkUrl)
                .header("User-Agent", "GitRehub")
                .build()
            val call = client.newCall(request)
            val registration = currentCoroutineContext()[Job]
                ?.invokeOnCompletion { call.cancel() }
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                    val body = response.body ?: throw IOException("empty body")
                    val expected = body.contentLength()
                    var written = 0L
                    part.outputStream().use { out ->
                        body.byteStream().use { input ->
                            val buffer = ByteArray(8192)
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                written += read
                                if (written > MAX_APK_BYTES) throw IOException("update too large")
                                out.write(buffer, 0, read)
                            }
                        }
                    }
                    if (written == 0L) throw IOException("empty update body")
                    if (expected >= 0 && written != expected) {
                        throw IOException("truncated update body: $written of $expected bytes")
                    }
                }
            } catch (cancelled: CancellationException) {
                part.delete()
                throw cancelled
            } catch (failure: Exception) {
                part.delete()
                throw failure
            } finally {
                registration?.dispose()
            }
            if (!part.renameTo(target)) {
                part.delete()
                throw IOException("cannot move update into place")
            }
            if (!isReleaseSigned(context, target)) {
                target.delete()
                throw IOException("update signature mismatch")
            }
            dir.listFiles()?.forEach { stale ->
                if (stale.path != target.path && stale.name.endsWith(".apk")) {
                    runCatching { stale.delete() }
                }
            }
            target
        }

    /**
     * The release-signing predicate, single source for the whole update flow: true when
     * every signer hashes to the pinned certificate. [UpdateSupport] asks the same
     * question about the installed package, so the UI can never offer an update the
     * download gate would then refuse (the old first-signer-only check did exactly that).
     */
    internal fun hasReleaseSignatures(signatures: Array<android.content.pm.Signature>?): Boolean =
        !signatures.isNullOrEmpty() && signatures.all { signature ->
            sha256Hex(signature.toByteArray()) == RELEASE_CERT_SHA256
        }

    /** True when [apk] is a GitRehub package signed with the pinned release certificate. */
    fun isReleaseSigned(context: Context, apk: File): Boolean = runCatching {
        @Suppress("DEPRECATION")
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val info = context.packageManager.getPackageArchiveInfo(apk.absolutePath, flags)
            ?: return false
        if (info.packageName != context.packageName) return false
        @Suppress("DEPRECATION")
        val signatures: Array<Signature>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners
        } else {
            info.signatures
        }
        hasReleaseSignatures(signatures)
    }.getOrDefault(false)

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    /** Whether the system allows this app to install unknown-source packages (Android 8+). */
    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    /** Open the "install unknown apps" settings page. */
    fun openInstallSettings(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    /**
     * The installer intent for a downloaded APK; null when the URI cannot be handed out or the
     * file is not signed with the release certificate. Also used as the tap target of the
     * completion notification, so a swapped file in the updates directory is refused here too.
     */
    fun installIntent(context: Context, apk: File): Intent? {
        if (!isReleaseSigned(context, apk)) return null
        return runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }.getOrNull()
    }

    /** Open the system installer. Returns false when nothing was launched (no installer / URI not granted). */
    fun install(context: Context, apk: File): Boolean {
        val intent = installIntent(context, apk) ?: return false
        return runCatching { context.startActivity(intent) }.isSuccess
    }
}
