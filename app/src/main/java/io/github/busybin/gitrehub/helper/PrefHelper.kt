package io.github.busybin.gitrehub.helper

import android.content.Context
import com.tencent.mmkv.MMKV

/**
 * MMKV-backed key/value store. Keys are tagged with their type (`s@key`, `b@key`, ...) so that a
 * value read with the wrong type is never returned; the tagging predates the rewrite and is kept so
 * existing installs keep their settings.
 */
object PrefHelper {
    private var store: MMKV? = null

    @JvmStatic
    fun init(context: Context) {
        MMKV.initialize(context)
        store = MMKV.mmkvWithID("preferences")
    }

    @PublishedApi
    internal fun mmkv(): MMKV = store ?: error("PrefHelper.init() was not called")

    @PublishedApi
    internal inline fun <reified T> typed(key: String): String {
        val name = T::class.simpleName
        val prefix = when (name) {
            String::class.simpleName -> "s"
            Int::class.simpleName -> "i"
            Long::class.simpleName -> "l"
            Float::class.simpleName -> "f"
            Boolean::class.simpleName -> "b"
            Set::class.simpleName -> "ss"
            else -> "s"
        }
        return "$prefix@$key"
    }

    fun <T> putAny(key: String, value: T?) {
        if (key.isBlank()) return
        // null (or a blank string) means "clear": setters that assign null to erase a value must
        // actually erase it. The typed <String> key is the one string values live under, and a
        // blank text can only come from a String/CharSequence value, so removing that entry is
        // the whole job. Silently keeping the old value instead made "cleared" settings stick
        // around (see NotifiedThreads: an emptied set wrote "" and the old ids stayed).
        if (value == null) {
            mmkv().removeValue(typed<String>(key))
            return
        }
        val text = value.toString()
        if (text.isBlank()) {
            mmkv().removeValue(typed<String>(key))
            return
        }
        when (value) {
            is String -> mmkv().putString(typed<String>(key), value)
            is Int -> mmkv().putInt(typed<Int>(key), value)
            is Long -> mmkv().putLong(typed<Long>(key), value)
            is Float -> mmkv().putFloat(typed<Float>(key), value)
            is Boolean -> mmkv().putBoolean(typed<Boolean>(key), value)
            is Set<*> -> @Suppress("UNCHECKED_CAST") putStringSet(key, value as Set<String>)
            else -> mmkv().putString(typed<String>(key), text)
        }
    }

    /** Flushes pending MMKV writes to disk now, instead of whenever the async writer gets there. */
    fun sync() {
        runCatching { mmkv().sync() }
    }

    fun getString(key: String): String? = mmkv().getString(typed<String>(key), null)

    fun getBoolean(key: String): Boolean = mmkv().getBoolean(typed<Boolean>(key), false)

    fun getBoolean(key: String, default: Boolean): Boolean = mmkv().getBoolean(typed<Boolean>(key), default)

    fun getInt(key: String): Int = mmkv().getInt(typed<Int>(key), 0)

    fun getFloat(key: String): Float = mmkv().getFloat(typed<Float>(key), 0f)

    fun getStringSet(key: String): Set<String> =
        mmkv().getStringSet(typed<Set<String>>(key), emptySet()) ?: emptySet()

    fun putStringSet(key: String, values: Set<String>) {
        mmkv().putStringSet(typed<Set<String>>(key), values)
    }

    inline fun <reified T> clearKey(key: String) {
        mmkv().remove(typed<T>(key))
    }

    inline fun <reified T> isExist(key: String): Boolean = mmkv().contains(typed<T>(key))

    /**
     * Drops every value whose key contains [prefix] (the type tag in front of the key is ignored).
     * Used when leaving an account: keys such as `m3_repo_seen_owner/repo` name private repositories
     * and must not outlive the account they belong to.
     */
    /** Logical keys (type tag stripped) whose stored key contains "@$prefix". */
    fun keysWithPrefix(prefix: String): List<String> {
        val needle = "@$prefix"
        return mmkv().allKeys()?.mapNotNull { stored ->
            val at = stored.indexOf('@')
            if (at >= 0 && stored.contains(needle)) stored.substring(at + 1) else null
        }.orEmpty()
    }

    fun removeAllWithPrefix(prefix: String) {
        val needle = "@$prefix"
        mmkv().allKeys()?.forEach { key ->
            if (key.contains(needle)) mmkv().remove(key)
        }
    }
}
