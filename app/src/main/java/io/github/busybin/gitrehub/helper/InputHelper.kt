package io.github.busybin.gitrehub.helper

/** Small string helpers shared by the rendering code. */
object InputHelper {
    @JvmStatic
    fun isEmpty(text: CharSequence?): Boolean {
        if (text == null) return true
        if (text.isBlank()) return true
        return text.toString().equals("null", ignoreCase = true)
    }

    @JvmStatic
    fun toString(text: CharSequence?): String = text?.toString().orEmpty()

    /** Notification ids are 64-bit; Android's notify() takes an int. */
    @JvmStatic
    /**
     * Maps a GitHub thread id into notification-id / request-code space. The old fold
     * (subtract Int.MAX_VALUE) made id and id+2^31 collide systematically — GitHub thread
     * ids have entered that range, so unrelated threads replaced each other's shade rows
     * and PendingIntents. Bit mixing keeps the mapping deterministic (same thread, same
     * id every run) with only birthday-odds collisions.
     */
    fun getSafeIntId(id: Long): Int {
        var x = id
        x = x xor (x ushr 33)
        x *= 2654435761L
        x = x xor (x ushr 29)
        val v = (x ushr 32).toInt()
        return if (v == Int.MIN_VALUE) Int.MAX_VALUE else kotlin.math.abs(v)
    }
}
