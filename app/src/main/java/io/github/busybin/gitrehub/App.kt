package io.github.busybin.gitrehub

import android.app.Application
import android.os.Build
import androidx.annotation.RequiresApi
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.GifDecoder
import coil.decode.SvgDecoder
import coil.disk.DiskCache
import coil.memory.MemoryCache
import io.github.busybin.gitrehub.compose.common.AppShortcuts
import io.github.busybin.gitrehub.core.auth.TokenStore
import io.github.busybin.gitrehub.core.offline.RepoPackPrefs
import io.github.busybin.gitrehub.core.offline.RepoPacks
import io.github.busybin.gitrehub.helper.OfflineStatus
import io.github.busybin.gitrehub.helper.PrefHelper.init
import io.github.busybin.gitrehub.helper.TypeFaceHelper.generateTypeface
import io.github.busybin.gitrehub.provider.colors.ColorsProvider
import io.github.busybin.gitrehub.provider.rest.interceptors.ImageAuthInterceptor
import io.github.busybin.gitrehub.provider.rest.interceptors.SvgSizeCapInterceptor
import io.github.busybin.gitrehub.provider.rest.interceptors.WifiOnlyImageInterceptor
import io.github.busybin.gitrehub.provider.crash.Report
import io.github.busybin.gitrehub.provider.emoji.EmojiStore
import io.github.busybin.gitrehub.compose.notifications.NotificationPrefs
import io.github.busybin.gitrehub.provider.tasks.notification.NotificationSchedulerJobTask
import okhttp3.OkHttpClient

/**
 * Created by Kosh on 03 Feb 2017, 12:07 AM
 */
class App : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        instance = this
        init()
    }

    /**
     * The one image pipeline for the whole app (avatars, screenshots in READMEs, image files).
     *
     * Two things differ from Coil's defaults, both because of the "avatars re-download every single
     * time" complaint:
     *  - [ImageLoader.Builder.respectCacheHeaders] is off. `avatars.githubusercontent.com` serves
     *    `max-age=300`, so with the default the memory *and* disk entries expire after five minutes
     *    and every screen re-downloads the same picture. We can't tune their CDN, so we keep it
     *    until it is evicted instead.
     *  - an explicit 128 MB disk cache: without one the pictures are gone as soon as the system
     *    decides to clear the (unbounded-in-name-only) default cache directory.
     */
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .respectCacheHeaders(false)
        .memoryCache {
            MemoryCache.Builder(this)
                .maxSizePercent(0.25)
                .build()
        }
        .diskCache {
            DiskCache.Builder()
                .directory(cacheDir.resolve("image-cache"))
                .maxSizeBytes(128L * 1024 * 1024)
                .build()
        }
        .crossfade(true)
        // Animated GIFs in READMEs and issue bodies (coil-gif), SVG badges (coil-svg).
        .components {
            add(GifDecoder.Factory())
            add(SvgDecoder.Factory())
        }
        // README images of private repositories need the token (see ImageAuthInterceptor);
        // SVG bodies are byte-capped before Coil's unbounded SVG parser sees them.
        .okHttpClient {
            OkHttpClient.Builder()
                .addInterceptor(WifiOnlyImageInterceptor(this))
                .addInterceptor(ImageAuthInterceptor())
                .addInterceptor(SvgSizeCapInterceptor())
                .build()
        }
        .build()

    @RequiresApi(Build.VERSION_CODES.N_MR1)
    private fun initShortcut() {
        AppShortcuts.publish(this)
    }

    private fun init() {
        // Decorative/cleanup steps are isolated one by one: a single throwing asset (font,
        // emoji JSON) must never abort onCreate into a crash loop only clear-data can fix.
        // The core chain (setupPreference -> TokenStore -> OfflineStatus) stays bare and ordered.
        runCatching { Report.init(applicationContext) }
        runCatching { deleteDatabase("database.db") }
        setupPreference()
        // Accounts/tokens live in an encrypted file; this also seeds the in-memory token the
        // OkHttp interceptors read.
        TokenStore.init(applicationContext)
        // Offline cache uses this to pick cache-first vs network-first.
        OfflineStatus.init(this)
        // Finish or roll back a pack publish the process interrupted last time.
        runCatching { RepoPacks.recover(applicationContext) }
        runCatching { io.github.busybin.gitrehub.core.offline.OfflineSaves.recover() }
        // Auto-sync is on by default; the stored value must be read before the UI collects it.
        runCatching { RepoPackPrefs.load() }
        runCatching { generateTypeface(this) }
        runCatching { NotificationSchedulerJobTask.scheduleJob(this) }
        // In foreground-service mode scheduleJob only cancels the job; nothing brought the service
        // back after a reboot or a process death (START_STICKY is not honoured across reboots and
        // there is no BOOT_COMPLETED receiver), so notifications stayed dead until the user opened
        // the app. The service itself is idempotent.
        runCatching { NotificationPrefs.ensureService(this) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
            // A binder round trip; keep it off the startup thread.
            Thread { initShortcut() }.start()
        }
        runCatching { EmojiStore.load(this) }
        runCatching { ColorsProvider.load() }
    }

    private fun setupPreference() {
        init(this.applicationContext)
    }

    companion object {
        private lateinit var instance: App

        @JvmStatic
        fun getInstance(): App {
            return instance
        }
    }
}
