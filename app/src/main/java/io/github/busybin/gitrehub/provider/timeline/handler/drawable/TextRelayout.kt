package io.github.busybin.gitrehub.provider.timeline.handler.drawable

import android.widget.TextView

/**
 * Coalesces "the text layout is stale" into one re-layout.
 *
 * A README image arrives asynchronously, and its span only gets its real size at that moment, so
 * the surrounding text has to be laid out again. Doing that per image (`textView.text =
 * textView.text`) costs a full re-layout of the whole document each time — on a long README that
 * is tens of milliseconds per image, and READMEs carry dozens of badges and screenshots, so the
 * page stutters in bursts while it fills in.
 *
 * Instead, arrivals inside the same window request one re-layout, which runs once for all of them.
 * A view is tracked while a request is pending; the entry is dropped as soon as the work runs, so a
 * later arrival schedules its own pass.
 */
internal object TextRelayout {

    /**
     * Images arrive from the network tens to hundreds of milliseconds apart, so a one-frame window
     * merged almost nothing: thirty screenshots still meant thirty full-document re-layouts. This
     * is a sliding window instead — the first arrival schedules one pass, later arrivals inside it
     * join that pass, and the pass itself waits until the stream goes quiet.
     *
     * 120 ms is under the threshold where a placeholder feels stuck, and wide enough to fold a
     * page's worth of images into a handful of layouts.
     */
    private const val COALESCE_MS = 120L

    private val pending = java.util.Collections.newSetFromMap(
        java.util.WeakHashMap<TextView, Boolean>(),
    )

    /** Asks for one re-layout of [textView]; concurrent callers share the pass. */
    fun request(textView: TextView) {
        synchronized(pending) {
            if (!pending.add(textView)) return
        }
        schedule(textView)
    }

    /**
     * Runs the pass, but if more images arrived while it was pending, lays out again once rather
     * than once per image. Two passes is the practical ceiling: the stream ends, the second pass
     * settles the document.
     */
    private fun schedule(textView: TextView) {
        textView.postDelayed({
            synchronized(pending) { pending.remove(textView) }
            textView.text = textView.text
            textView.invalidate()
        }, COALESCE_MS)
    }

    /** Visible for tests: forget every scheduled view. */
    fun clear() = synchronized(pending) { pending.clear() }
}
