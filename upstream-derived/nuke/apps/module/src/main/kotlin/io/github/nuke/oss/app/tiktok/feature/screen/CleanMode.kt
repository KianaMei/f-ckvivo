package io.github.nuke.oss.app.tiktok.feature.screen

import android.view.MotionEvent
import android.view.View
import io.github.nuke.oss.app.shared.activity.Foreground
import io.github.nuke.oss.app.shared.activity.SystemBars
import io.github.nuke.oss.app.shared.activity.TaskScheduler
import io.github.nuke.oss.app.shared.activity.Timers
import io.github.nuke.oss.app.shared.dex.UsesDexQueries
import io.github.nuke.oss.app.shared.registry.HookEntry
import io.github.nuke.oss.app.shared.settings.OptionValues
import io.github.nuke.oss.app.shared.settings.ToggleOption
import io.github.nuke.oss.app.tiktok.feature.TikTokFeature
import io.github.nuke.oss.app.tiktok.feature.TikTokFeatureServices
import io.github.nuke.oss.app.tiktok.sdk.feed.FeedEvents
import io.github.nuke.oss.app.tiktok.sdk.feed.FeedPanelTracker
import io.github.nuke.oss.app.tiktok.sdk.screen.CleanOptions
import io.github.nuke.oss.app.tiktok.sdk.screen.CleanScreen
import io.github.nuke.oss.app.tiktok.sdk.screen.isSideLongPress
import io.github.nuke.oss.app.tiktok.sdk.screen.planCleanScreen
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeFeature
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicLong

// Clears the controls off the video while it plays and puts them back when it pauses. Controls are found by class name,
// label text and layout, not by ID.
@HookEntry
internal class CleanMode(
    private val events: FeedEvents,
    private val screen: CleanScreen,
    private val foreground: Foreground,
    private val bars: SystemBars,
    private val scheduler: TaskScheduler,
    options: OptionValues,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val hostClassLoader: ClassLoader? = null,
) : RuntimeFeature, UsesDexQueries {
    override val id = ID
    override val dexQueries = FeedEvents.PLAYBACK
    private val rules = CleanOptions(options.toggle(KEEP_SEEK_BAR), options.toggle(HIDE_DANMAKU), options.toggle(KEEP_VIDEO_INFO))
    private val hideStatusBar = options.toggle(HIDE_STATUS_BAR)
    private val keepClickable = options.toggle(KEEP_CLICKABLE)
    private val sideLongPressOnly = options.toggle(SIDE_LONG_PRESS)
    private val gestureToken = AtomicLong(0L)
    @Volatile private var lastPlay = Long.MIN_VALUE / 2
    @Volatile private var screenHidden = false
    @Volatile private var userPaused = false
    @Volatile private var pausedPageIdentity: String? = null
    @Volatile private var watchdogBaselinePos = -1L
    @Volatile private var activeTimers: Timers? = null

    override fun install(scope: FeatureScope) {
        screen.install(scope, ID)
        foreground.install(scope, ID)
        if (hideStatusBar) bars.install(scope, ID)
        if (sideLongPressOnly && hostClassLoader != null) installSideLongPressGuard(scope, hostClassLoader)
        val timers = scope.own(Timers(scheduler))
        activeTimers = timers
        scope.own(AutoCloseable {
            gestureToken.incrementAndGet()
            activeTimers = null
            screenHidden = false
            clearUserPause()
            if (hideStatusBar) bars.setStatusBarVisible(true)
        })
        foreground.observe { activityName, hasFocus ->
            if (!hasFocus || !isPlayingScreen(activityName)) {
                // Cancel any pending hide/restore timers on focus loss or Activity transition so
                // a host-triggered pause when leaving the feed never latches userPaused=true.
                gestureToken.incrementAndGet()
                timers.cancel(HIDE)
                timers.cancel(RESTORE)
                clearUserPause()
                if (screenHidden) {
                    restoreControls()
                }
            }
        }
        events.onPageSelected(scope, ID) { pageIdentity ->
            onPageJumped(timers, pageIdentity)
        }
        events.onProgressOptional(scope, ID) { _, position, _ ->
            onPlaybackProgress(position)
        }
        events.onPlayback(scope, ID,
            onPlay = {
                lastPlay = clock()
                clearUserPause()
                timers.cancel(RESTORE)
                scheduleHide(timers, delayMs = 0L, retriesLeft = SURFACE_RETRY_ATTEMPTS)
            },
            onPause = {
                val token = gestureToken.get()
                val pausePage = screen.currentPageIdentity()
                timers.replace(RESTORE, SETTLE_MS) {
                    if (token != gestureToken.get()) return@replace
                    // A pause right after a play is a video change, not the user stopping it.
                    if (clock() - lastPlay >= RESUME_WINDOW_MS) {
                        val currentPage = screen.currentPageIdentity()
                        val pageMoved = FeedPanelTracker.isDifferentKnownPage(pausePage, currentPage)
                        if (pageMoved) return@replace
                        restoreControls()
                        // Only latch userPaused for a genuine focused feed pause without comment overlay.
                        if (applies() && foreground.hasWindowFocus() && !screen.isCommentPanelVisible()) {
                            userPaused = true
                            pausedPageIdentity = currentPage ?: pausePage
                            watchdogBaselinePos = -1L
                        } else {
                            clearUserPause()
                        }
                    }
                }
            },
        )
    }

    internal fun isUserPausedForTest(): Boolean = userPaused

    internal fun onPageJumped(pageIdentity: String? = screen.currentPageIdentity()) {
        val timers = activeTimers ?: return
        onPageJumped(timers, pageIdentity)
    }

    private fun onPageJumped(timers: Timers, pageIdentity: String?) {
        gestureToken.incrementAndGet()
        timers.cancel(RESTORE)
        if (userPaused || FeedPanelTracker.isDifferentKnownPage(pausedPageIdentity, pageIdentity)) {
            clearUserPause()
        }
        if (applies() && foreground.hasWindowFocus() && !screen.isCommentPanelVisible()) {
            lastPlay = clock()
            scheduleHide(timers, delayMs = 0L, retriesLeft = SURFACE_RETRY_ATTEMPTS)
        }
    }

    // Self-healing watchdog: if a stale userPaused latched onto an old pooled engine while
    // another engine is actively advancing playback clock (>= 180 ms) or the visible page changed,
    // clear userPaused and re-enter clean mode automatically.
    internal fun onPlaybackProgress(positionMs: Long) {
        if (!userPaused) return
        val currentPage = screen.currentPageIdentity()
        if (FeedPanelTracker.isDifferentKnownPage(pausedPageIdentity, currentPage)) {
            val timers = activeTimers ?: return
            onPageJumped(timers, currentPage)
            return
        }
        if (positionMs < 0L || screen.isCommentPanelVisible() || !applies() || !foreground.hasWindowFocus()) return
        val baseline = watchdogBaselinePos
        if (baseline < 0L || positionMs < baseline) {
            watchdogBaselinePos = positionMs
            return
        }
        if (FeedPanelTracker.isActivelyAdvancingPosition(baseline, positionMs)) {
            clearUserPause()
            lastPlay = clock()
            val timers = activeTimers ?: return
            timers.cancel(RESTORE)
            scheduleHide(timers, delayMs = 0L, retriesLeft = SURFACE_RETRY_ATTEMPTS)
        }
    }

    private fun scheduleHide(timers: Timers, delayMs: Long, retriesLeft: Int) {
        if (!applies() || !foreground.hasWindowFocus() || screen.isCommentPanelVisible()) return
        val token = gestureToken.get()
        timers.replace(HIDE, delayMs) {
            if (token != gestureToken.get() || userPaused) return@replace
            if (!applies() || !foreground.hasWindowFocus() || screen.isCommentPanelVisible()) return@replace
            if (!screen.hasCenteredMediaSurface()) {
                if (retriesLeft > 0) scheduleHide(timers, SURFACE_RETRY_MS, retriesLeft - 1)
                return@replace
            }
            hide()
        }
    }

    private fun clearUserPause() {
        userPaused = false
        pausedPageIdentity = null
        watchdogBaselinePos = -1L
    }

    private fun restoreControls() {
        screenHidden = false
        screen.restore()
        if (hideStatusBar) bars.setStatusBarVisible(true)
    }

    // Only on the screens that play the feed; search results and the flow page keep their controls.
    private fun applies(): Boolean = isPlayingScreen(foreground.activityName())

    private fun isPlayingScreen(activityName: String?): Boolean {
        val name = activityName?.substringAfterLast('.') ?: return false
        return name in PLAYING_SCREENS
    }

    private fun hide() {
        val root = screen.snapshot() ?: return
        screenHidden = true
        screen.hide(planCleanScreen(root, rules), keepClickable)
        if (hideStatusBar) bars.setStatusBarVisible(false)
    }

    private fun installSideLongPressGuard(scope: FeatureScope, loader: ClassLoader) {
        val gestureClass = runCatching { Class.forName(LONG_PRESS_LAYOUT, false, loader) }.getOrNull() ?: return
        val menuField = runCatching { gestureClass.getDeclaredField("longPressEnable").apply { isAccessible = true } }.getOrNull() ?: return
        val clickField = runCatching { gestureClass.getDeclaredField("enableLongClick").apply { isAccessible = true } }.getOrNull() ?: return
        val dispatch = runCatching { gestureClass.getDeclaredMethod("dispatchTouchEvent", MotionEvent::class.java).apply { isAccessible = true } }.getOrNull() ?: return
        val saved = Collections.synchronizedMap(WeakHashMap<Any, Pair<Boolean, Boolean>>())

        fun restore(view: Any) {
            val prev = saved.remove(view) ?: return
            runCatching {
                menuField.setBoolean(view, prev.first)
                clickField.setBoolean(view, prev.second)
            }
        }

        scope.own(AutoCloseable {
            val keys = synchronized(saved) { saved.keys.toList() }
            for (view in keys) restore(view)
        })

        runCatching {
            scope.hooks.install(dispatch, HookSpec(
                id = "$ID:SideLongPress",
                before = { call ->
                    val view = call.receiver as? View ?: return@HookSpec
                    val event = call.argument(0) as? MotionEvent ?: return@HookSpec
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                        restore(view)
                        if (screenHidden && applies()) {
                            val origMenu = menuField.getBoolean(view)
                            val origClick = clickField.getBoolean(view)
                            saved[view] = origMenu to origClick
                            menuField.setBoolean(view, false)
                            clickField.setBoolean(view, origClick && isSideLongPress(event.x, view.width))
                        }
                    }
                },
                after = { call ->
                    val view = call.receiver ?: return@HookSpec
                    val event = call.argument(0) as? MotionEvent ?: return@HookSpec
                    val action = event.actionMasked
                    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                        restore(view)
                    }
                },
            ))
        }
    }

    companion object : TikTokFeature {
        const val ID = "CleanMode"
        const val KEEP_SEEK_BAR = "keep-seek-bar"
        const val HIDE_DANMAKU = "hide-danmaku"
        const val KEEP_VIDEO_INFO = "keep-video-info"
        const val HIDE_STATUS_BAR = "hide-status-bar"
        const val KEEP_CLICKABLE = "keep-clickable"
        const val SIDE_LONG_PRESS = "side-long-press"
        private const val LONG_PRESS_LAYOUT = "com.ss.android.ugc.aweme.feed.ui.LongPressLayout"
        private const val HIDE = "hide"
        private const val RESTORE = "restore"
        private const val SETTLE_MS = 150L
        private const val RESUME_WINDOW_MS = 300L
        private const val SURFACE_RETRY_ATTEMPTS = 2
        private const val SURFACE_RETRY_MS = 150L
        private val PLAYING_SCREENS = setOf("MainActivity", "DetailActivity", "UltraDetailActivity")
        val OPTIONS = listOf(
            ToggleOption(KEEP_SEEK_BAR), ToggleOption(HIDE_DANMAKU), ToggleOption(KEEP_VIDEO_INFO),
            ToggleOption(HIDE_STATUS_BAR), ToggleOption(KEEP_CLICKABLE), ToggleOption(SIDE_LONG_PRESS),
        )

        override fun create(services: TikTokFeatureServices) = with(services) {
            listOf(CleanMode(events, cleanScreen(), foreground(), systemBars(), scheduler, options(ID, OPTIONS), hostClassLoader = hostClassLoader))
        }
    }
}
