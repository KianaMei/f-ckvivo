package io.github.nuke.oss.app.tiktok.injector

import android.graphics.Color
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.SeekBar
import android.widget.TextView
import io.github.nuke.oss.app.tiktok.feature.playback.ProgressLabel
import io.github.nuke.oss.app.tiktok.feature.playback.ProgressTime
import io.github.nuke.oss.runtime.FeatureScope
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

// Adds one small TextView next to the bar in its parent, and reuses it afterwards. Only weak references are kept,
// all View work runs on the main thread, and the label automatically hides whenever the SeekBar detaches, loses
// window focus, becomes invisible, or slides off-screen (e.g. when navigating to an author's profile).
internal class AndroidProgressLabel : ProgressLabel {
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val entries = WeakHashMap<SeekBar, WeakReference<TextView>>()
    private val attachListeners = WeakHashMap<SeekBar, View.OnAttachStateChangeListener>()
    private val visibleRect = Rect()
    @Volatile private var bar: WeakReference<SeekBar>? = null
    @Volatile private var label: WeakReference<TextView>? = null
    @Volatile private var hiddenByNavigation = false
    @Volatile private var pendingText: String? = null
    private val showPosted = AtomicBoolean(false)
    private val syncPosted = AtomicBoolean(false)
    private var preDrawTarget: WeakReference<View>? = null
    private val preDrawListener = ViewTreeObserver.OnPreDrawListener {
        syncAllVisibility()
        true
    }
    private val applyPendingShow = Runnable {
        showPosted.set(false)
        val text = pendingText ?: return@Runnable
        if (hiddenByNavigation) return@Runnable
        val view = label?.get() ?: return@Runnable
        val seekBar = bar?.get()
        if (seekBar != null) {
            attachPreDraw(seekBar.rootView)
            if (!isVisiblyOnScreen(seekBar)) {
                if (view.visibility != View.GONE) view.visibility = View.GONE
                return@Runnable
            }
        }
        if (view.text.toString() != text) view.text = text
        if (view.visibility != View.VISIBLE) view.visibility = View.VISIBLE
    }
    private val applySameBarSync = Runnable {
        syncPosted.set(false)
        if (hiddenByNavigation) return@Runnable
        val seekBar = bar?.get() ?: return@Runnable
        attachPreDraw(seekBar.rootView)
        syncBarVisibility(seekBar, label?.get())
    }

    override fun install(scope: FeatureScope, featureId: String) {
        hiddenByNavigation = false
        scope.own(AutoCloseable {
            main.post {
                hiddenByNavigation = true
                pendingText = null
                detachPreDraw()
                for ((seekBar, listener) in attachListeners.entries.toList()) {
                    seekBar.removeOnAttachStateChangeListener(listener)
                }
                attachListeners.clear()
                hideAllNow()
            }
        })
    }

    override fun attach(seekBar: Any) {
        val view = seekBar as? SeekBar ?: return
        hiddenByNavigation = false
        if (bar?.get() === view) {
            if (syncPosted.compareAndSet(false, true)) {
                main.post(applySameBarSync)
            }
            return
        }
        main.post {
            if (view.x + view.y == 0f) return@post
            val parent = view.parent as? ViewGroup ?: return@post
            val existing = parent.findViewWithTag<TextView>(TAG)
            val added = existing ?: TextView(view.context).apply {
                tag = TAG
                text = "0:00/0:00"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                setSingleLine(true)
                setTextColor(Color.parseColor("#CBCBCB"))
                x = view.x + 25
                y = view.y + 30
                parent.addView(this)
            }
            bar = WeakReference(view)
            label = WeakReference(added)
            entries[view] = WeakReference(added)
            watchDetach(view, added)
            attachPreDraw(view.rootView)
            syncBarVisibility(view, added)
        }
    }

    override fun show(text: String) {
        if (label?.get() == null) return
        hiddenByNavigation = false
        pendingText = text
        if (showPosted.compareAndSet(false, true)) {
            main.post(applyPendingShow)
        }
    }

    override fun hide() {
        hiddenByNavigation = true
        pendingText = null
        main.post {
            detachPreDraw()
            hideAllNow()
        }
    }

    private fun hideAllNow() {
        label?.get()?.let { if (it.visibility != View.GONE) it.visibility = View.GONE }
        for (ref in entries.values) {
            ref.get()?.let { if (it.visibility != View.GONE) it.visibility = View.GONE }
        }
    }

    private fun watchDetach(seekBar: SeekBar, textView: TextView) {
        if (seekBar in attachListeners) return
        // Keep only a weak reference to the TextView and never capture SeekBar strongly in the value,
        // otherwise WeakHashMap's value->key strong reference chain prevents recycled SeekBars from GC.
        val labelRef = WeakReference(textView)
        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                val barView = v as? SeekBar ?: return
                if (!hiddenByNavigation) attachPreDraw(barView.rootView)
                syncBarVisibility(barView, labelRef.get())
            }

            override fun onViewDetachedFromWindow(v: View) {
                labelRef.get()?.let { if (it.visibility != View.GONE) it.visibility = View.GONE }
            }
        }
        seekBar.addOnAttachStateChangeListener(listener)
        attachListeners[seekBar] = listener
    }

    private fun attachPreDraw(root: View?) {
        if (root == null || preDrawTarget?.get() === root) return
        detachPreDraw()
        val observer = root.viewTreeObserver
        if (!observer.isAlive) return
        observer.addOnPreDrawListener(preDrawListener)
        preDrawTarget = WeakReference(root)
    }

    private fun detachPreDraw() {
        val target = preDrawTarget?.get()
        preDrawTarget = null
        val observer = target?.viewTreeObserver ?: return
        if (observer.isAlive) observer.removeOnPreDrawListener(preDrawListener)
    }

    private fun syncAllVisibility() {
        if (hiddenByNavigation) {
            detachPreDraw()
            hideAllNow()
            return
        }
        if (entries.isEmpty()) {
            detachPreDraw()
            return
        }
        for (entry in entries.entries) {
            syncBarVisibility(entry.key, entry.value.get())
        }
    }

    private fun syncBarVisibility(seekBar: SeekBar, textView: TextView?) {
        val labelView = textView ?: return
        val shouldShow = !hiddenByNavigation && isVisiblyOnScreen(seekBar)
        val wanted = if (shouldShow) View.VISIBLE else View.GONE
        if (labelView.visibility != wanted) labelView.visibility = wanted
        if (shouldShow && seekBar.x + seekBar.y != 0f) {
            val targetX = seekBar.x + 25
            val targetY = seekBar.y + 30
            if (labelView.x != targetX) labelView.x = targetX
            if (labelView.y != targetY) labelView.y = targetY
        }
    }

    private fun isVisiblyOnScreen(seekBar: SeekBar): Boolean {
        val hasRect = seekBar.getGlobalVisibleRect(visibleRect)
        val root = seekBar.rootView
        return ProgressTime.isSeekBarVisiblyOnScreen(
            attached = seekBar.isAttachedToWindow,
            shown = seekBar.isShown,
            visibility = seekBar.visibility,
            alpha = seekBar.alpha,
            width = seekBar.width,
            height = seekBar.height,
            windowFocused = seekBar.hasWindowFocus(),
            hasVisibleRect = hasRect,
            visibleLeft = visibleRect.left,
            visibleTop = visibleRect.top,
            visibleRight = visibleRect.right,
            visibleBottom = visibleRect.bottom,
            rootWidth = root?.width ?: 0,
            rootHeight = root?.height ?: 0,
        )
    }

    private companion object {
        const val TAG = "nuke-progress-time"
    }
}
