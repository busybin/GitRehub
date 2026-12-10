package io.github.busybin.gitrehub.compose.common
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import io.github.busybin.gitrehub.BuildConfig
/**
 * In-app updates only work when the installed APK carries the release certificate. A store or a
 * from-source build re-signs the APK with a different key, and a package signed by us can never be
 * installed over it. Those builds pass `-Pgitrehub.store=external`, which switches
 * [BuildConfig.SELF_UPDATE] off.
 *
 * The certificate fingerprint and the signer predicate live in [UpdateInstaller] (single
 * source): this object asks the same question about the installed package that the
 * installer asks about a downloaded APK, so "update available" and "installable" cannot drift.
 */
object UpdateSupport {
    fun isAvailable(context: Context): Boolean =
        BuildConfig.SELF_UPDATE && isDeveloperSigned(context)

    private fun isDeveloperSigned(context: Context): Boolean = runCatching {
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                .signingInfo?.apkContentsSigners
        } else {
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures
        }
        UpdateInstaller.hasReleaseSignatures(signatures)
    }.getOrDefault(false)
}
