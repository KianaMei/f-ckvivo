package io.github.nuke.oss.app.tiktok

import com.google.gson.annotations.SerializedName
import com.ss.android.ugc.aweme.feed.model.Aweme
import io.github.nuke.oss.app.tiktok.feature.playback.CommentOverlayGuard
import io.github.nuke.oss.app.tiktok.feature.playback.KeepAutoPlayOn
import io.github.nuke.oss.app.tiktok.feature.playback.ProgressLabel
import io.github.nuke.oss.app.tiktok.feature.playback.ProgressTime
import io.github.nuke.oss.app.tiktok.feature.screen.CleanMode
import io.github.nuke.oss.app.tiktok.query.FeedQueries
import io.github.nuke.oss.app.tiktok.sdk.feed.FeedEvents
import io.github.nuke.oss.app.tiktok.sdk.feed.FeedPager
import io.github.nuke.oss.app.tiktok.sdk.feed.FeedPanelTracker
import io.github.nuke.oss.app.tiktok.sdk.media.DownloadStoragePolicy
import io.github.nuke.oss.app.tiktok.sdk.media.MediaFileType
import io.github.nuke.oss.app.tiktok.sdk.media.MediaSelectors
import io.github.nuke.oss.app.tiktok.sdk.screen.CleanNode
import io.github.nuke.oss.app.tiktok.sdk.screen.isCenteredVideoBounds
import io.github.nuke.oss.app.tiktok.sdk.screen.isCommentContainerClass
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeFeature
import java.lang.ref.WeakReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

// Focused JVM unit tests for 0.1.24 hardening fused from douyim v1.7.8 and Doula 2.0-2.1.1.
class FusionHardeningTest : HookHarness() {
    @After fun clearTracker() {
        FeedPanelTracker.clearTrackedForTest()
    }

    // ---- 1. FeedPanelTracker & FeedEvents (Android 17 AOT & pooled engines)

    class FakeStateEngine(var state: Int = 0) {
        fun play() { state = 1 }
        fun pause() { state = 2 }
        fun stop() { state = 0 }
        fun marker() {}
        fun getPlaybackState(): Int = state
        fun addVideoEngineCallback(callback: Any?) {}
    }

    class SharedEngineCallback {
        fun onPlaybackStateChanged(engine: Any?, state: Int) {}
        fun onRenderStart(engine: Any?) {}
    }

    class PagerAdapter(private val items: List<Any?>) {
        fun getItem(position: Int): Any? = items.getOrNull(position)
    }

    interface FakePageChangeListener {
        fun onPageSelected(position: Int)
    }

    class FakeVerticalViewPager(private val adapter: PagerAdapter) {
        var current = 0
        val smoothMoves = ArrayList<Pair<Int, Boolean>>()
        fun getAdapter(): PagerAdapter = adapter
        fun getCurrentItem(): Int = current
        fun setCurrentItemInternal(item: Int, smooth: Boolean, always: Boolean, velocity: Int) { current = item }
        fun setCurrentItem(item: Int, smooth: Boolean) { smoothMoves += item to smooth }
        fun addOnPageChangeListener(listener: FakePageChangeListener) {}
    }

    class ConcretePageListener : FakePageChangeListener {
        override fun onPageSelected(position: Int) {}
    }

    class FakeBasePanel(var current: Aweme?) {
        fun getCurrentAweme(): Aweme? = current
        fun onPageScrollStateChanged(state: Int) {}
    }

    class DummyPlayer {
        fun change(aweme: Aweme?, from: String?) {}
    }

    class GetterAidAweme(private val id: String) {
        fun getAid(): String = id
    }

    class SerializedAidAweme(@JvmField @SerializedName("aweme_id") val obfuscatedId: String)

    @Test fun `page change requires two different non-empty identities`() {
        assertTrue(FeedPanelTracker.isDifferentKnownPage("101#349", "101#350"))
        assertFalse(FeedPanelTracker.isDifferentKnownPage("101#350", "101#350"))
        assertFalse(FeedPanelTracker.isDifferentKnownPage(null, "101#350"))
        assertFalse(FeedPanelTracker.isDifferentKnownPage("101#350", null))
        assertFalse(FeedPanelTracker.isDifferentKnownPage("", "101#350"))
    }

    @Test fun `active watchdog requires genuine clock progress of at least 180ms`() {
        assertTrue(FeedPanelTracker.isActivelyAdvancingPosition(0L, 180L))
        assertTrue(FeedPanelTracker.isActivelyAdvancingPosition(1_200L, 1_500L))
        // Preloaded prepare_only engine frozen at 0 ms must not clear user pause.
        assertFalse(FeedPanelTracker.isActivelyAdvancingPosition(0L, 0L))
        assertFalse(FeedPanelTracker.isActivelyAdvancingPosition(500L, 620L))
        assertFalse(FeedPanelTracker.isActivelyAdvancingPosition(-1L, 300L))
    }

    @Test fun `callback owner prefers engine argument over shared listener map`() {
        val realEngine = FakeStateEngine(1)
        val staleEngine = FakeStateEngine(2)
        val listener = SharedEngineCallback()
        val owners = mapOf<Any, WeakReference<Any>>(listener to WeakReference(staleEngine))

        assertSame(realEngine, FeedEvents.resolveCallbackOwner(listOf(realEngine, 1), listener, owners))
        assertSame(staleEngine, FeedEvents.resolveCallbackOwner(listOf(1), listener, owners))
        assertNull(FeedEvents.resolveCallbackOwner(listOf(1), Any(), owners))
    }

    @Test fun `stale pause from recycled engine is ignored while active engine is playing`() {
        val events = FeedEvents(
            resolver(FeedQueries.VIDEO_ENGINE to listOf(method(FakeStateEngine::class.java, "marker"))),
            loader,
        )
        var plays = 0
        var pauses = 0
        enable(object : RuntimeFeature {
            override val id = "PlaybackPoolTest"
            override fun install(scope: FeatureScope) {
                events.onPlayback(scope, id, onPlay = { plays++ }, onPause = { pauses++ })
            }
        })
        val active = FakeStateEngine(state = 1)
        val recycled = FakeStateEngine(state = 0)
        val callback = SharedEngineCallback()

        backend.call(method(FakeStateEngine::class.java, "addVideoEngineCallback", Any::class.java), active, callback)
        backend.call(method(SharedEngineCallback::class.java, "onRenderStart", Any::class.java), callback, active)
        assertEquals(1, plays)

        // Recycled/preloaded engine stopping or pausing must not fire onPause while active engine has state == 1.
        backend.call(method(SharedEngineCallback::class.java, "onPlaybackStateChanged", Any::class.java, Int::class.javaPrimitiveType!!), callback, recycled, 2)
        backend.call(method(FakeStateEngine::class.java, "stop"), recycled)
        assertEquals(0, pauses)

        // Active engine pausing fires onPause normally.
        active.state = 2
        backend.call(method(SharedEngineCallback::class.java, "onPlaybackStateChanged", Any::class.java, Int::class.javaPrimitiveType!!), callback, active, 2)
        assertEquals(1, pauses)
    }

    @Test fun `VerticalViewPager listener and runtime BaseListFragmentPanel fallbacks deliver Aweme`() {
        val change = method(DummyPlayer::class.java, "change", Aweme::class.java, String::class.java)
        val select = method(
            FakeVerticalViewPager::class.java, "setCurrentItemInternal",
            Int::class.javaPrimitiveType!!, Boolean::class.javaPrimitiveType!!, Boolean::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!,
        )
        val events = FeedEvents(
            resolver(FeedQueries.AWEME_CHANGED to listOf(change), FeedQueries.PAGER_SELECT to listOf(select)),
            loader,
            basePanelName = FakeBasePanel::class.java.name,
            verticalViewPagerName = FakeVerticalViewPager::class.java.name,
        )
        val seen = ArrayList<String>()
        enable(object : RuntimeFeature {
            override val id = "FallbackFeedTest"
            override fun install(scope: FeatureScope) {
                events.onVideoChanged(scope, id) { aweme ->
                    seen += FeedPanelTracker.readAwemeId(aweme).orEmpty()
                }
            }
        })

        // 1. VerticalViewPager.addOnPageChangeListener -> dynamic onPageSelected(int) -> adapter.getItem(pos).
        val pager = FakeVerticalViewPager(PagerAdapter(listOf(Aweme("v1"), Aweme("v2"))))
        val listener = ConcretePageListener()
        backend.call(method(FakeVerticalViewPager::class.java, "addOnPageChangeListener", FakePageChangeListener::class.java), pager, listener)
        backend.call(method(ConcretePageListener::class.java, "onPageSelected", Int::class.javaPrimitiveType!!), listener, 1)
        assertEquals(listOf("v2"), seen)

        // 2. Runtime BaseListFragmentPanel discovery (simulating Android 17 base.dm inlined <init>):
        // without calling constructor hook, getCurrentAweme() + onPageScrollStateChanged(0) registers panel & delivers v3.
        val panel = FakeBasePanel(Aweme("v3"))
        backend.call(method(FakeBasePanel::class.java, "getCurrentAweme"), panel)
        backend.call(method(FakeBasePanel::class.java, "onPageScrollStateChanged", Int::class.javaPrimitiveType!!), panel, 0)
        assertEquals(listOf("v2", "v3"), seen)
    }

    @Test fun `readAwemeId resolves direct field, getter and SerializedName`() {
        assertEquals("a1", FeedPanelTracker.readAwemeId(Aweme("a1")))
        assertEquals("a2", FeedPanelTracker.readAwemeId(GetterAidAweme("a2")))
        assertEquals("a3", FeedPanelTracker.readAwemeId(SerializedAidAweme("a3")))
    }

    @Test fun `FeedPager falls back to setCurrentItem when velocity-opt method is absent`() {
        val pager = FakeVerticalViewPager(PagerAdapter(emptyList())).apply { current = 4 }
        val tracked = FeedPager()
        tracked.seen(pager)
        assertTrue(tracked.next())
        assertTrue(tracked.previous())
        assertEquals(listOf(5 to true, 3 to true), pager.smoothMoves)
    }

    // ---- 2. CleanMode & CleanRules hardening

    private fun cleanRoot() = CleanNode("DecorView", "x.DecorView", null, null, CleanNode.Kind.FRAME, Any()).apply {
        add(CleanNode("FeedRightScaleView", "x.FeedRightScaleView", null, null, CleanNode.Kind.LINEAR, Any()))
    }

    @Test fun `centered video bounds accepts 3-4, upper-shifted 16-9, and 2-39 cinema surfaces while rejecting banners and avatars`() {
        // 1216 x 2640 portrait screen (centerX=608, centerY=1320)
        // 1. Standard 3:4 video
        assertTrue(isCenteredVideoBounds(0, 1216, 2640, 608, 1320, 0, 423, 1216, 2044, true))
        // 2. Upper-shifted 16:9 horizontal video (bottom < centerY)
        assertTrue(isCenteredVideoBounds(0, 1216, 2640, 608, 1320, 0, 569, 1216, 1253, true))
        // 3. 2.39:1 cinema video (area < screenArea / 5)
        assertTrue(isCenteredVideoBounds(0, 1216, 2640, 608, 1320, 0, 950, 1216, 1458, true))
        // 4. Top banner ImageView with allowWidescreenBand=false must fail
        assertFalse(isCenteredVideoBounds(0, 1216, 2640, 608, 1320, 0, 0, 1216, 684, false))
        // 5. Right-bar avatar / icon must fail even with allowWidescreenBand=true
        assertFalse(isCenteredVideoBounds(0, 1216, 2640, 608, 1320, 1000, 1000, 1180, 1180, true))
        // 6. Comment class detection
        assertTrue(isCommentContainerClass("com.ss.android.ugc.aweme.comment.widget.CommentNestedLayout"))
        assertTrue(isCommentContainerClass("x.CommentListRecyclerView"))
        assertFalse(isCommentContainerClass("com.ss.android.ugc.aweme.feed.ui.FeedRightScaleView"))
    }

    @Test fun `focus loss cancels pending pause and prevents stuck userPaused state`() {
        val scheduler = ManualScheduler()
        val bars = RecordingBars()
        val screen = RecordingCleanScreen().apply {
            root = cleanRoot()
            pageIdentity = "100#1"
        }
        val foreground = FakeForeground("com.ss.android.ugc.aweme.main.MainActivity", focused = true)
        val events = FeedEvents(resolver(FeedQueries.VIDEO_ENGINE to listOf(method(FakeStateEngine::class.java, "marker"))), loader)
        val cleanMode = CleanMode(events, screen, foreground, bars, scheduler, values(CleanMode.ID, CleanMode.OPTIONS), scheduler::now)
        enable(cleanMode)

        val engine = FakeStateEngine(1)
        backend.call(method(FakeStateEngine::class.java, "play"), engine)
        scheduler.advance(500)
        assertEquals(1, screen.hidden.size)

        // Host pauses player right as user navigates away / loses focus.
        backend.call(method(FakeStateEngine::class.java, "pause"), engine)
        foreground.transition("com.ss.android.ugc.aweme.profile.ui.UserProfileActivity", hasFocus = false)
        scheduler.advance(1000)

        // Controls restored once immediately on focus loss; pending pause timer cancelled so userPaused is NOT stuck.
        assertEquals(1, screen.restores)
        assertFalse(cleanMode.isUserPausedForTest())

        // Returning to feed and playing immediately hides controls again.
        foreground.transition("com.ss.android.ugc.aweme.main.MainActivity", hasFocus = true)
        backend.call(method(FakeStateEngine::class.java, "play"), engine)
        scheduler.advance(10)
        assertEquals(2, screen.hidden.size)
    }

    @Test fun `page jump and advancing playback clock self-heal stale userPaused while frozen engine does not`() {
        val scheduler = ManualScheduler()
        val bars = RecordingBars()
        val screen = RecordingCleanScreen().apply {
            root = cleanRoot()
            pageIdentity = "100#10"
        }
        val foreground = FakeForeground("com.ss.android.ugc.aweme.main.MainActivity", focused = true)
        val events = FeedEvents(resolver(FeedQueries.VIDEO_ENGINE to listOf(method(FakeStateEngine::class.java, "marker"))), loader)
        val cleanMode = CleanMode(events, screen, foreground, bars, scheduler, values(CleanMode.ID, CleanMode.OPTIONS), scheduler::now)
        enable(cleanMode)

        val engine = FakeStateEngine(1)
        backend.call(method(FakeStateEngine::class.java, "play"), engine)
        scheduler.advance(500)
        backend.call(method(FakeStateEngine::class.java, "pause"), engine)
        scheduler.advance(500)
        assertTrue(cleanMode.isUserPausedForTest())
        assertEquals(1, screen.hidden.size)

        // Frozen preloaded engine at 0 ms does not clear user pause.
        cleanMode.onPlaybackProgress(0L)
        cleanMode.onPlaybackProgress(0L)
        scheduler.advance(200)
        assertTrue(cleanMode.isUserPausedForTest())
        assertEquals(1, screen.hidden.size)

        // Genuine clock advance (>= 180 ms) clears stale user pause and re-hides controls.
        cleanMode.onPlaybackProgress(200L)
        scheduler.advance(50)
        assertFalse(cleanMode.isUserPausedForTest())
        assertEquals(2, screen.hidden.size)

        // Pause again, then swipe to next page -> page jump clears userPaused and hides controls.
        scheduler.advance(500)
        backend.call(method(FakeStateEngine::class.java, "pause"), engine)
        scheduler.advance(500)
        assertTrue(cleanMode.isUserPausedForTest())
        screen.pageIdentity = "100#11"
        cleanMode.onPageJumped("100#11")
        scheduler.advance(50)
        assertFalse(cleanMode.isUserPausedForTest())
        assertEquals(3, screen.hidden.size)
    }

    @Test fun `comment overlay prevents latching userPaused and missing media surface skips hiding`() {
        val scheduler = ManualScheduler()
        val bars = RecordingBars()
        val screen = RecordingCleanScreen().apply {
            root = cleanRoot()
            hasMediaSurface = false
        }
        val foreground = FakeForeground("com.ss.android.ugc.aweme.main.MainActivity", focused = true)
        val events = FeedEvents(resolver(FeedQueries.VIDEO_ENGINE to listOf(method(FakeStateEngine::class.java, "marker"))), loader)
        val cleanMode = CleanMode(events, screen, foreground, bars, scheduler, values(CleanMode.ID, CleanMode.OPTIONS), scheduler::now)
        enable(cleanMode)

        val engine = FakeStateEngine(1)
        backend.call(method(FakeStateEngine::class.java, "play"), engine)
        scheduler.advance(1000)
        // Non-video tab (no centered media surface) must not hide UI.
        assertTrue(screen.hidden.isEmpty())

        // Once media surface appears, controls hide; pausing with comment overlay open must not latch userPaused.
        screen.hasMediaSurface = true
        backend.call(method(FakeStateEngine::class.java, "play"), engine)
        scheduler.advance(500)
        assertEquals(1, screen.hidden.size)
        screen.commentVisible = true
        backend.call(method(FakeStateEngine::class.java, "pause"), engine)
        scheduler.advance(500)
        assertEquals(1, screen.restores)
        assertFalse(cleanMode.isUserPausedForTest())
    }

    // ---- 3. KeepAutoPlayOn comment guard

    class CommentDialogEvent(@JvmField val state: Int)
    class FakeCommentPresenter {
        fun onCommentDialogEvent(event: CommentDialogEvent?) {}
    }

    class FakeProgress {
        fun onProgress(videoId: String?, position: Long, duration: Long) {}
    }

    class LiveAweme(@JvmField var aweme_id: String?, @JvmField var aweme_type: Int = 0)
    class LivePlayer {
        fun change(aweme: LiveAweme?, from: String?) {}
    }

    @Test fun `comment dialog open cancels pending auto-advance and blocks swipe until closed`() {
        val scheduler = ManualScheduler()
        val change = method(DummyPlayer::class.java, "change", Aweme::class.java, String::class.java)
        val select = method(
            FakeVerticalViewPager::class.java, "setCurrentItemInternal",
            Int::class.javaPrimitiveType!!, Boolean::class.javaPrimitiveType!!, Boolean::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!,
        )
        val progress = method(FakeProgress::class.java, "onProgress", String::class.java, Long::class.javaPrimitiveType!!, Long::class.javaPrimitiveType!!)
        val events = FeedEvents(
            resolver(
                FeedQueries.AWEME_CHANGED to listOf(change),
                FeedQueries.PAGER_SELECT to listOf(select),
                FeedQueries.VIDEO_ENGINE to listOf(method(FakeStateEngine::class.java, "marker")),
                FeedQueries.PLAY_PROGRESS to listOf(progress),
            ),
            loader,
        )
        enable(KeepAutoPlayOn(
            loader, events, scheduler, { RecordingAutoPlayButton() },
            values(KeepAutoPlayOn.ID, KeepAutoPlayOn.OPTIONS, "scheme" to KeepAutoPlayOn.MODULE),
            commentPresenterName = FakeCommentPresenter::class.java.name,
        ))
        val pager = FakeVerticalViewPager(PagerAdapter(listOf(Aweme("a"), Aweme("b"))))
        val presenter = FakeCommentPresenter()
        val dialogMethod = method(FakeCommentPresenter::class.java, "onCommentDialogEvent", CommentDialogEvent::class.java)

        backend.call(select, pager, 0, true, false, 0)
        backend.call(method(FakeStateEngine::class.java, "play"), FakeStateEngine(1))
        // Video enters end window -> next move scheduled in 3000 ms.
        backend.call(progress, FakeProgress(), "a", 27_000L, 30_000L)
        // User opens comment sheet before swipe fires -> move is cancelled!
        backend.call(dialogMethod, presenter, CommentDialogEvent(1))
        scheduler.advance(10_000)
        assertTrue(pager.smoothMoves.isEmpty())
        // Further progress ticks while comments stay open still do not swipe.
        backend.call(progress, FakeProgress(), "a", 28_000L, 30_000L)
        scheduler.advance(10_000)
        assertTrue(pager.smoothMoves.isEmpty())

        // User closes comment sheet -> next end-window progress tick resumes auto-advance cleanly.
        backend.call(dialogMethod, presenter, CommentDialogEvent(0))
        backend.call(progress, FakeProgress(), "a", 28_000L, 30_000L)
        scheduler.advance(2_000)
        assertEquals(listOf(1 to true), pager.smoothMoves)
    }

    @Test fun `comment guard blocks live room auto-advance and visible comment overlay also blocks`() {
        val scheduler = ManualScheduler()
        val change = method(LivePlayer::class.java, "change", LiveAweme::class.java, String::class.java)
        val select = method(
            FakeVerticalViewPager::class.java, "setCurrentItemInternal",
            Int::class.javaPrimitiveType!!, Boolean::class.javaPrimitiveType!!, Boolean::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!,
        )
        val progress = method(FakeProgress::class.java, "onProgress", String::class.java, Long::class.javaPrimitiveType!!, Long::class.javaPrimitiveType!!)
        val events = FeedEvents(
            resolver(
                FeedQueries.AWEME_CHANGED to listOf(change),
                FeedQueries.PAGER_SELECT to listOf(select),
                FeedQueries.VIDEO_ENGINE to listOf(method(FakeStateEngine::class.java, "marker")),
                FeedQueries.PLAY_PROGRESS to listOf(progress),
            ),
            loader,
            awemeName = LiveAweme::class.java.name,
        )
        var overlayOpen = true
        val overlayGuard = object : CommentOverlayGuard {
            override fun isCommentVisible(): Boolean = overlayOpen
        }
        enable(KeepAutoPlayOn(
            loader, events, scheduler, { RecordingAutoPlayButton() },
            values(KeepAutoPlayOn.ID, KeepAutoPlayOn.OPTIONS, "scheme" to KeepAutoPlayOn.MODULE, "live-seconds" to 10L),
            commentPresenterName = FakeCommentPresenter::class.java.name,
            commentOverlay = { overlayGuard },
        ))
        val pager = FakeVerticalViewPager(PagerAdapter(emptyList()))
        backend.call(select, pager, 2, true, false, 0)
        backend.call(change, LivePlayer(), LiveAweme("live1", aweme_type = 101), "")
        scheduler.advance(30_000)
        assertTrue(pager.smoothMoves.isEmpty())

        // Closing overlay & comment dialog re-arms live timer and advances after 10 s.
        overlayOpen = false
        backend.call(method(FakeCommentPresenter::class.java, "onCommentDialogEvent", CommentDialogEvent::class.java), FakeCommentPresenter(), CommentDialogEvent(0))
        scheduler.advance(10_000)
        assertEquals(listOf(3 to true), pager.smoothMoves)
    }

    // ---- 4. Download hardening (GIF/animated WebP preservation, storage checks, photo/video classification)

    @Test fun `native GIF and animated WebP are preserved while static HEIC, AVIF and WebP transcode`() {
        val gifHeader = "GIF89a\u0001\u0000\u0001\u0000".toByteArray(Charsets.US_ASCII)
        val gifType = MediaFileType.detect(gifHeader)
        assertEquals("image/gif", gifType.mime)
        assertFalse(MediaFileType.shouldTranscodeToJpeg(gifType, gifHeader))

        // Extended WebP (VP8X) with animation flag bit 0x02 at byte 20.
        val animWebpVp8x = ByteArray(24).apply {
            "RIFF".toByteArray().copyInto(this, 0)
            "WEBP".toByteArray().copyInto(this, 8)
            "VP8X".toByteArray().copyInto(this, 12)
            this[20] = 0x02
        }
        val animWebpType = MediaFileType.detect(animWebpVp8x)
        assertEquals("image/webp", animWebpType.mime)
        assertTrue(MediaFileType.isAnimatedWebp(animWebpVp8x))
        assertFalse(MediaFileType.shouldTranscodeToJpeg(animWebpType, animWebpVp8x))

        // Static WebP (VP8 ) has no animation flag -> transcodes to JPEG.
        val staticWebp = ByteArray(24).apply {
            "RIFF".toByteArray().copyInto(this, 0)
            "WEBP".toByteArray().copyInto(this, 8)
            "VP8 ".toByteArray().copyInto(this, 12)
        }
        assertFalse(MediaFileType.isAnimatedWebp(staticWebp))
        assertTrue(MediaFileType.shouldTranscodeToJpeg(MediaFileType.detect(staticWebp), staticWebp))

        // Animated AVIF (avis) is distinct from static AVIF (avif).
        val ftyp = { brand: String -> byteArrayOf(0, 0, 0, 0x18) + "ftyp$brand".toByteArray() + ByteArray(8) }
        val avisHeader = ftyp("avis")
        val avisType = MediaFileType.detect(avisHeader)
        assertEquals("image/avif-sequence", avisType.mime)
        assertFalse(MediaFileType.shouldTranscodeToJpeg(avisType, avisHeader))

        val avifHeader = ftyp("avif")
        val avifType = MediaFileType.detect(avifHeader)
        assertEquals("image/avif", avifType.mime)
        assertTrue(MediaFileType.shouldTranscodeToJpeg(avifType, avifHeader))

        val heicHeader = ftyp("heic")
        assertTrue(MediaFileType.shouldTranscodeToJpeg(MediaFileType.detect(heicHeader), heicHeader))
    }

    @Test fun `resolveFileName replaces mismatched media extension without doubling`() {
        assertEquals("alice_42.gif", MediaFileType.resolveFileName("alice_42.png", "image", "gif"))
        assertEquals("alice_42.jpg", MediaFileType.resolveFileName("alice_42.heic", "image", "jpg"))
        assertEquals("alice_42.gif", MediaFileType.resolveFileName("alice_42.GIF", "image", "gif"))
        assertEquals("clip.v2.mp4", MediaFileType.resolveFileName("clip.v2", "video", "mp4"))
        assertEquals("clip.mp4", MediaFileType.resolveFileName("clip", "video", "mp4"))
    }

    @Test fun `storage policy allows large HD videos with sufficient free space and fails fast when low on space`() {
        val video500MiB = 500L * 1024 * 1024
        val free2GiB = 2L * 1024 * 1024 * 1024
        val free100MiB = 100L * 1024 * 1024

        // 500 MiB video previously exceeded the old 128 MiB cap; now allowed when free storage covers size + 64 MiB reserve.
        DownloadStoragePolicy.checkExpectedSize(video500MiB, free2GiB, audio = false, isVideo = true)

        // Insufficient free space fails fast before downloading.
        assertThrows(IllegalStateException::class.java) {
            DownloadStoragePolicy.checkExpectedSize(video500MiB, free100MiB, audio = false, isVideo = true)
        }
        // Video exceeding 2 GiB hard ceiling is rejected.
        assertThrows(IllegalArgumentException::class.java) {
            DownloadStoragePolicy.checkExpectedSize(DownloadStoragePolicy.MAX_VIDEO_BYTES + 1, 10L * 1024 * 1024 * 1024, audio = false, isVideo = true)
        }
        // Streaming download checks free-space reserve.
        assertThrows(IllegalStateException::class.java) {
            DownloadStoragePolicy.checkDownloadedSize(10L * 1024 * 1024, 16L * 1024 * 1024, audio = false, isVideo = true)
        }
    }

    class UrlHolder(@JvmField var urlList: List<String>)
    class PlayableVideo(@JvmField var play_addr: UrlHolder)
    class CoverThumb(@JvmField var urlList: List<String>)
    class NormalVideoWithImageInfos(
        @JvmField @SerializedName("aweme_type") val awemeType: Int = 0,
        @JvmField val video: PlayableVideo = PlayableVideo(UrlHolder(listOf("https://v/real.mp4"))),
        @JvmField @SerializedName("image_infos") val imageInfos: List<Any> = listOf(CoverThumb(listOf("https://v/cover.jpg"))),
        @JvmField val images: List<Any>? = null,
    )
    class ObfuscatedTypeVideoWithImageInfos(
        @JvmField val video: PlayableVideo = PlayableVideo(UrlHolder(listOf("https://v/real.mp4"))),
        @JvmField @SerializedName("image_infos") val imageInfos: List<Any> = listOf(CoverThumb(listOf("https://v/cover.jpg"))),
    )
    class RealPhotoPostWithBgm(
        @JvmField @SerializedName("aweme_type") val awemeType: Int = 68,
        @JvmField val video: PlayableVideo = PlayableVideo(UrlHolder(listOf("https://v/bgm.mp4"))),
        @JvmField val images: List<Any> = listOf(CoverThumb(listOf("https://v/photo1.jpg"))),
    )

    @Test fun `normal videos with image_infos or placeholder images are not misclassified as photo posts`() {
        // Explicit aweme_type=0 video with image_infos cover thumbnails -> normal video (false).
        assertFalse(MediaSelectors.isPhotoPost(NormalVideoWithImageInfos(awemeType = 0)))
        // Explicit aweme_type=4 video with both images and image_infos -> normal video (false).
        assertFalse(MediaSelectors.isPhotoPost(NormalVideoWithImageInfos(awemeType = 4, images = listOf(CoverThumb(listOf("https://v/frame.jpg"))))))
        // Obfuscated/missing aweme_type video with only image_infos -> normal video (false).
        assertFalse(MediaSelectors.isPhotoPost(ObfuscatedTypeVideoWithImageInfos()))
        // Genuine photo post (aweme_type=68) carrying dummy BGM video -> photo post (true).
        assertTrue(MediaSelectors.isPhotoPost(RealPhotoPostWithBgm()))
    }

    // ---- 5. ProgressTime cleanup when leaving feed

    class SeekBarStub {
        fun setProgress(progress: Int) {}
    }

    private class TrackingProgressLabel : ProgressLabel {
        val attached = ArrayList<Any>()
        val shown = ArrayList<String>()
        var hides = 0
        override fun attach(seekBar: Any) { attached += seekBar }
        override fun show(text: String) { shown += text }
        override fun hide() { hides++ }
    }

    @Test fun `navigating from feed to UserProfileActivity hides ProgressTime and blocks late ticks until return`() {
        val label = TrackingProgressLabel()
        val foreground = FakeForeground("com.ss.android.ugc.aweme.main.MainActivity", focused = true)
        val progress = method(FakeProgress::class.java, "onProgress", String::class.java, Long::class.javaPrimitiveType!!, Long::class.javaPrimitiveType!!)
        val events = FeedEvents(resolver(FeedQueries.PLAY_PROGRESS to listOf(progress)), loader)
        val feature = ProgressTime(loader, events, { label }, listOf(SeekBarStub::class.java.name), foreground = foreground)
        enable(feature)

        val bar = SeekBarStub()
        val setProgress = method(SeekBarStub::class.java, "setProgress", Int::class.javaPrimitiveType!!)
        backend.call(setProgress, bar, 10)
        backend.call(progress, FakeProgress(), "v1", 15_000L, 60_000L)
        assertEquals(listOf("0:15/1:00"), label.shown)
        assertEquals(0, label.hides)

        // Tap author avatar -> enter UserProfileActivity: hides immediately and ignores late progress tick.
        foreground.transition("com.ss.android.ugc.aweme.profile.ui.UserProfileActivity", hasFocus = true)
        assertEquals(1, label.hides)
        backend.call(progress, FakeProgress(), "v1", 16_000L, 60_000L)
        assertEquals(listOf("0:15/1:00"), label.shown)
        assertEquals(2, label.hides)

        // Lose window focus on MainActivity -> hides.
        foreground.transition("com.ss.android.ugc.aweme.main.MainActivity", hasFocus = false)
        assertEquals(3, label.hides)

        // Return to MainActivity with focus -> progress displays again cleanly.
        foreground.transition("com.ss.android.ugc.aweme.main.MainActivity", hasFocus = true)
        backend.call(progress, FakeProgress(), "v1", 17_000L, 60_000L)
        assertEquals(listOf("0:15/1:00", "0:17/1:00"), label.shown)

        // Disabling ProgressTime hides label.
        disable(feature)
        assertEquals(4, label.hides)
    }

    @Test fun `isSeekBarVisiblyOnScreen rejects offscreen, hidden, detached and unfocused bars`() {
        // Normal visible SeekBar at bottom of 1080x2400 screen.
        assertTrue(ProgressTime.isSeekBarVisiblyOnScreen(
            attached = true, shown = true, visibility = 0, alpha = 1f,
            width = 1000, height = 40, windowFocused = true,
            hasVisibleRect = true, visibleLeft = 40, visibleTop = 2200, visibleRight = 1040, visibleBottom = 2240,
            rootWidth = 1080, rootHeight = 2400,
        ))
        // Slid offscreen horizontally (swiped left to embedded author profile in MainActivity).
        assertFalse(ProgressTime.isSeekBarVisiblyOnScreen(
            attached = true, shown = true, visibility = 0, alpha = 1f,
            width = 1000, height = 40, windowFocused = true,
            hasVisibleRect = true, visibleLeft = -950, visibleTop = 2200, visibleRight = 50, visibleBottom = 2240,
            rootWidth = 1080, rootHeight = 2400,
        ))
        // Window lost focus.
        assertFalse(ProgressTime.isSeekBarVisiblyOnScreen(
            attached = true, shown = true, visibility = 0, alpha = 1f,
            width = 1000, height = 40, windowFocused = false,
            hasVisibleRect = true, visibleLeft = 40, visibleTop = 2200, visibleRight = 1040, visibleBottom = 2240,
            rootWidth = 1080, rootHeight = 2400,
        ))
        // Hidden / detached / zero alpha.
        assertFalse(ProgressTime.isSeekBarVisiblyOnScreen(
            attached = false, shown = true, visibility = 0, alpha = 1f,
            width = 1000, height = 40, windowFocused = true,
            hasVisibleRect = true, visibleLeft = 40, visibleTop = 2200, visibleRight = 1040, visibleBottom = 2240,
            rootWidth = 1080, rootHeight = 2400,
        ))
        assertFalse(ProgressTime.isSeekBarVisiblyOnScreen(
            attached = true, shown = true, visibility = 8, alpha = 1f,
            width = 1000, height = 40, windowFocused = true,
            hasVisibleRect = true, visibleLeft = 40, visibleTop = 2200, visibleRight = 1040, visibleBottom = 2240,
            rootWidth = 1080, rootHeight = 2400,
        ))
    }
}
