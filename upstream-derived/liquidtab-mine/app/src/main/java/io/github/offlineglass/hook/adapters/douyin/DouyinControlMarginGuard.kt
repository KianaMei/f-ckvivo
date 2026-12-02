package io.github.offlineglass.hook.adapters.douyin

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/**
 * Keep adapter-owned controls margins intact before drawing without hooking
 * android.view.View.requestLayout() globally across the host process.
 */
internal object DouyinControlMarginGuard {
    private val owned = WeakHashMap<View, Int>()
    private var watchedRoot = WeakReference<View>(null)
    private var lastCorrectionUptimeMs = -1L

    private val preDrawListener = ViewTreeObserver.OnPreDrawListener {
        enforceOwnedMargins()
    }

    fun own(view: View, margin: Int) {
        if (margin > 0) {
            owned[view] = margin
            ensurePreDrawAttached(view)
        } else {
            release(view)
        }
    }

    fun release(view: View) {
        owned.remove(view)
        if (owned.isEmpty()) detachPreDraw()
    }

    private fun ensurePreDrawAttached(view: View) {
        val root = view.rootView ?: return
        val current = watchedRoot.get()
        if (current === root && root.viewTreeObserver.isAlive) return
        detachPreDraw()
        val observer = root.viewTreeObserver
        if (!observer.isAlive) return
        observer.addOnPreDrawListener(preDrawListener)
        watchedRoot = WeakReference(root)
    }

    private fun detachPreDraw() {
        val root = watchedRoot.get()
        watchedRoot = WeakReference(null)
        val observer = root?.viewTreeObserver ?: return
        if (observer.isAlive) observer.removeOnPreDrawListener(preDrawListener)
    }

    private fun enforceOwnedMargins(): Boolean {
        if (owned.isEmpty()) {
            detachPreDraw()
            return true
        }
        var mutated = false
        for (entry in owned.entries) {
            val view = entry.key
            val margin = entry.value
            if (!view.isAttachedToWindow) continue
            val params = view.layoutParams as? ViewGroup.MarginLayoutParams ?: continue
            if (params.bottomMargin != margin) {
                params.bottomMargin = margin
                view.requestLayout()
                mutated = true
            }
        }
        if (!mutated) return true
        // Cancel at most one dirty frame per timestamp so the restored margin
        // takes effect before drawing without risking a pre-draw loop.
        val now = SystemClock.uptimeMillis()
        if (now == lastCorrectionUptimeMs) return true
        lastCorrectionUptimeMs = now
        return false
    }
}
