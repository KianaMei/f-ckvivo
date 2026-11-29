package io.github.nuke.oss.app.tiktok.feature.playback

import com.highcapable.kavaref.KavaRef.Companion.resolve
import com.highcapable.kavaref.extension.toClass
import io.github.nuke.oss.app.shared.activity.Foreground
import io.github.nuke.oss.app.shared.dex.UsesDexQueries
import io.github.nuke.oss.app.shared.registry.HookEntry
import io.github.nuke.oss.app.tiktok.feature.TikTokFeature
import io.github.nuke.oss.app.tiktok.feature.TikTokFeatureServices
import io.github.nuke.oss.app.tiktok.sdk.clockText
import io.github.nuke.oss.app.tiktok.sdk.feed.FeedEvents
import io.github.nuke.oss.hook.api.CallOutcome
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeFeature

// The time label under the feed's progress bar. attach is called with the bar whenever it moves; show sets the text of
// the label of the last attached bar; hide clears any visible label when leaving the feed or disabling the feature.
internal interface ProgressLabel {
    fun install(scope: FeatureScope, featureId: String) {}
    fun attach(seekBar: Any)
    fun show(text: String)
    fun hide() {}
}

// Shows the played and total time under the progress bar, hiding automatically when navigating away from the feed
// (e.g. entering an author's profile, switching tabs, or losing window focus) and resuming upon return.
@HookEntry
internal class ProgressTime(
    private val hostClassLoader: ClassLoader,
    private val events: FeedEvents,
    private val label: () -> ProgressLabel,
    private val seekBarNames: List<String> = SEEK_BARS,
    private val foreground: Foreground? = null,
) : RuntimeFeature, UsesDexQueries {
    override val id = "ProgressTime"
    override val dexQueries = FeedEvents.PROGRESS

    override fun install(scope: FeatureScope) {
        val bars = seekBarNames.mapNotNull { name -> try { name.toClass(hostClassLoader) } catch (_: ClassNotFoundException) { null } }
        check(bars.isNotEmpty()) { "No known progress bar class: ${seekBarNames.joinToString()}" }
        val setters = bars.flatMap { type ->
            type.resolve().optional(silent = true).method {
                name = "setProgress"
                isSynthetic = false
                isBridge = false
            }.map { it.self }
        }
        check(setters.isNotEmpty()) { "No progress bar declares setProgress" }
        val shown = label()
        shown.install(scope, id)
        foreground?.install(scope, id)
        scope.own(AutoCloseable { shown.hide() })
        val inFeed = {
            foreground == null || (foreground.hasWindowFocus() && isFeedActivity(foreground.activityName()))
        }
        foreground?.observe { activityName, hasFocus ->
            if (!hasFocus || !isFeedActivity(activityName)) {
                shown.hide()
            }
        }
        setters.forEachIndexed { index, method ->
            method.isAccessible = true
            scope.hooks.install(method, HookSpec(id = "AttachTime$index", after = { call ->
                val bar = call.receiver
                if (call.outcome is CallOutcome.Returned && bar != null) {
                    if (inFeed()) shown.attach(bar) else shown.hide()
                }
            }))
        }
        events.onProgress(scope, id) { _, position, duration ->
            if (!inFeed()) {
                shown.hide()
                return@onProgress
            }
            if (duration > 0) shown.show("${clockText(position)}/${clockText(duration)}")
        }
    }

    companion object : TikTokFeature {
        val SEEK_BARS = listOf(
            "com.ss.android.ugc.aweme.feed.ui.seekbar.CustomizedUISeekBar",
            "com.ss.android.ugc.aweme.o.seekbar.views.seekbar.ProSeekBarView",
        )
        private val FEED_SCREENS = setOf("MainActivity", "DetailActivity", "UltraDetailActivity")

        internal fun isFeedActivity(activityName: String?): Boolean {
            val simple = activityName?.substringAfterLast('.') ?: return false
            return simple in FEED_SCREENS
        }

        // Pure viewport check so labels hide when the feed SeekBar is detached, hidden, unfocused,
        // or slid off-screen (e.g. swiping horizontally to the author profile inside MainActivity).
        internal fun isSeekBarVisiblyOnScreen(
            attached: Boolean,
            shown: Boolean,
            visibility: Int,
            alpha: Float,
            width: Int,
            height: Int,
            windowFocused: Boolean,
            hasVisibleRect: Boolean,
            visibleLeft: Int,
            visibleTop: Int,
            visibleRight: Int,
            visibleBottom: Int,
            rootWidth: Int,
            rootHeight: Int,
        ): Boolean {
            if (!attached || !shown || visibility != 0 || alpha <= 0.05f || width <= 0 || height <= 0 || !windowFocused) {
                return false
            }
            if (!hasVisibleRect) return false
            val rawWidth = visibleRight - visibleLeft
            val rawHeight = visibleBottom - visibleTop
            if (rawWidth <= 0 || rawHeight <= 0) return false
            if (rootWidth > 0 && rootHeight > 0) {
                if (visibleRight <= 0 || visibleLeft >= rootWidth || visibleBottom <= 0 || visibleTop >= rootHeight) {
                    return false
                }
                val onScreenWidth = minOf(visibleRight, rootWidth) - maxOf(visibleLeft, 0)
                val onScreenHeight = minOf(visibleBottom, rootHeight) - maxOf(visibleTop, 0)
                if (onScreenWidth <= 0 || onScreenHeight <= 0) return false
                val minVisibleWidth = (minOf(width, rootWidth) / 4).coerceAtLeast(1)
                if (onScreenWidth < minVisibleWidth) return false
            }
            return true
        }

        override fun create(services: TikTokFeatureServices) = with(services) {
            listOf(ProgressTime(hostClassLoader, events, progressLabel, foreground = foreground()))
        }
    }
}
