package io.github.nuke.oss.app.tiktok.feature.playback

import com.highcapable.kavaref.KavaRef.Companion.resolve
import com.highcapable.kavaref.extension.makeAccessible
import com.highcapable.kavaref.extension.toClass
import io.github.nuke.oss.app.shared.activity.TaskScheduler
import io.github.nuke.oss.app.shared.activity.Timers
import io.github.nuke.oss.app.shared.dex.UsesDexQueries
import io.github.nuke.oss.app.shared.reflect.NamedField
import io.github.nuke.oss.app.shared.reflect.NamedFieldAlias
import io.github.nuke.oss.app.shared.registry.HookEntry
import io.github.nuke.oss.app.shared.settings.ChoiceOption
import io.github.nuke.oss.app.shared.settings.NumberOption
import io.github.nuke.oss.app.shared.settings.OptionValues
import io.github.nuke.oss.app.shared.settings.ToggleOption
import io.github.nuke.oss.app.tiktok.feature.TikTokFeature
import io.github.nuke.oss.app.tiktok.feature.TikTokFeatureServices
import io.github.nuke.oss.app.tiktok.feature.comment.PauseOnCommentOpen
import io.github.nuke.oss.app.tiktok.feature.feed.HideFeedComponents
import io.github.nuke.oss.app.tiktok.sdk.feed.FeedEvents
import io.github.nuke.oss.app.tiktok.sdk.media.MediaSelectors
import io.github.nuke.oss.hook.api.CallOutcome
import io.github.nuke.oss.hook.api.HookCapability
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeFeature
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

// Floats a draggable autoplay switch over the feed's window. The feed's right-hand bar, which the host has just built,
// says the feed exists and which window it is in. The switch shows what active reports when it is built and when update
// is called, and its click calls onClick on the main thread.
internal interface AutoPlayButton {
    fun attach(bar: Any, active: () -> Boolean, onClick: () -> Unit)
    fun update(active: Boolean)
}

// Checks whether a comment sheet/panel is currently visible over the feed, so autoplay does not swipe behind it.
internal interface CommentOverlayGuard {
    fun install(scope: FeatureScope, featureId: String) {}
    fun isCommentVisible(): Boolean

    companion object {
        val NONE = object : CommentOverlayGuard {
            override fun isCommentVisible(): Boolean = false
        }
    }
}

// Autoplay, in one of two schemes. Douyin's scheme turns the host's own autoplay on every time its view model is
// created; the view model exposes the setting as its only no-argument getter of the host's live data type. The module
// scheme moves the feed on itself: just before a video ends, and after a set time on live rooms and image posts. The
// optional floating button over the feed turns either scheme off and on again until the process ends.
@HookEntry
internal class KeepAutoPlayOn(
    private val hostClassLoader: ClassLoader,
    private val events: FeedEvents,
    private val scheduler: TaskScheduler,
    private val button: () -> AutoPlayButton,
    options: OptionValues,
    private val viewModelName: String = VIEW_MODEL,
    private val liveDataName: String = LIVE_DATA,
    private val rightBarName: String = HideFeedComponents.RIGHT_BAR,
    private val commentPresenterName: String = PauseOnCommentOpen.PRESENTER,
    private val commentOverlay: () -> CommentOverlayGuard = { CommentOverlayGuard.NONE },
) : RuntimeFeature, UsesDexQueries {
    override val id = ID
    override val dexQueries = FeedEvents.VIDEO_CHANGED + FeedEvents.PAGER + FeedEvents.PLAYBACK + FeedEvents.PROGRESS
    private val scheme = options.choice(SCHEME)
    private val showButton = options.toggle(BUTTON)
    private val liveMillis = options.number(LIVE_SECONDS) * 1000
    private val imagesMillis = options.number(IMAGES_SECONDS) * 1000
    private val awemeId = NamedFieldAlias("aid", "aweme_id")
    private val awemeType = NamedField("aweme_type")
    private val images = NamedField("images")
    @Volatile private var current: String? = null
    @Volatile private var playing = false
    @Volatile private var queuedFor: String? = null
    @Volatile private var commentDialogOpen = false
    @Volatile private var pendingWaitMillis = -1L
    // The switch the button flips; autoplay starts on, as it does without the button.
    @Volatile private var switchedOn = true
    @Volatile private var hostSwitch: WeakReference<Any>? = null
    @Volatile private var hostPost: Method? = null

    override fun install(scope: FeatureScope) {
        switchedOn = true
        hostSwitch = null
        hostPost = null
        if (scheme == MODULE) installModuleScheme(scope) else installHostScheme(scope)
        if (showButton) installButton(scope)
    }

    // The switch only acts while the feature is installed; a button the host keeps after that does nothing.
    private fun installButton(scope: FeatureScope) {
        val ui = button()
        val open = AtomicBoolean(true)
        scope.own(AutoCloseable { open.set(false) })
        val bar = rightBarName.toClass(hostClassLoader)
        val constructors = bar.resolve().optional(silent = true).constructor { isSynthetic = false }.map { it.self }
        check(constructors.isNotEmpty()) { "${bar.name} declares no constructor" }
        constructors.forEachIndexed { index, constructor ->
            constructor.isAccessible = true
            scope.hooks.install(constructor, HookSpec(
                id = "RightBar$index",
                requiredCapabilities = setOf(HookCapability.CONSTRUCTOR_OBSERVE_AFTER),
                after = { call ->
                    val view = call.receiver
                    if (call.outcome is CallOutcome.Returned && view != null) {
                        ui.attach(view, { switchedOn }) {
                            if (open.get()) {
                                switchedOn = !switchedOn
                                postToHost(switchedOn)
                                ui.update(switchedOn)
                            }
                        }
                    }
                },
            ))
        }
    }

    // Douyin's scheme keeps its own setting; the module scheme reads the switch itself.
    private fun postToHost(value: Boolean) {
        val target = hostSwitch?.get() ?: return
        hostPost?.invoke(target, value)
    }

    private fun installHostScheme(scope: FeatureScope) {
        val viewModel = viewModelName.toClass(hostClassLoader)
        val liveData = liveDataName.toClass(hostClassLoader)
        val members = viewModel.resolve().optional(silent = true)
        val getters = members.method {
            emptyParameters()
            returnType = liveData
            isSynthetic = false
            isBridge = false
        }
        check(getters.size == 1) { "Expected one ${liveData.simpleName} getter in ${viewModel.name}, found ${getters.size}" }
        val getter = getters.single().self.apply { isAccessible = true }
        val post = postValueOf(liveData)
        hostPost = post
        val constructors = members.constructor { isSynthetic = false }.map { it.self }
        check(constructors.isNotEmpty()) { "${viewModel.name} declares no constructor" }
        constructors.forEachIndexed { index, constructor ->
            constructor.isAccessible = true
            scope.hooks.install(constructor, HookSpec(
                id = "AutoplayOn$index",
                requiredCapabilities = setOf(HookCapability.CONSTRUCTOR_OBSERVE_AFTER),
                after = { call ->
                    val model = call.receiver
                    if (call.outcome is CallOutcome.Returned && model != null) {
                        getter.invoke(model)?.let {
                            hostSwitch = WeakReference(it)
                            post.invoke(it, switchedOn)
                        }
                    }
                },
            ))
        }
    }

    // Only one move is ever queued, for the video it was queued for; a video change, a pause or an open comment
    // panel stops it so autoplay never swipes behind the user's back while reading or writing comments.
    private fun installModuleScheme(scope: FeatureScope) {
        val timers = scope.own(Timers(scheduler))
        val pager = events.pager(scope, ID)
        val overlayGuard = commentOverlay().also { it.install(scope, ID) }
        current = null
        playing = false
        queuedFor = null
        commentDialogOpen = false
        pendingWaitMillis = -1L
        scope.own(AutoCloseable {
            commentDialogOpen = false
            pendingWaitMillis = -1L
        })
        val isCommentBlocking = { commentDialogOpen || overlayGuard.isCommentVisible() }
        val moveOn = { videoId: String?, delay: Long, needsPlaying: Boolean ->
            queuedFor = videoId
            timers.replace(NEXT, delay) {
                if (isCommentBlocking()) {
                    queuedFor = null
                } else if (switchedOn && current == videoId && (!needsPlaying || playing)) {
                    pager.next()
                }
            }
        }
        installCommentDialogGuard(scope, timers, isCommentBlocking, moveOn)
        events.onVideoChanged(scope, ID) { aweme ->
            val videoId = awemeId.of(aweme)?.get(aweme) as? String
            current = videoId
            queuedFor = null
            commentDialogOpen = false
            timers.cancel(NEXT)
            val wait = when {
                awemeType.of(aweme)?.get(aweme) == LIVE_TYPE -> liveMillis
                MediaSelectors.isPhotoPost(aweme) || (images.of(aweme)?.get(aweme) as? List<*>)?.isNotEmpty() == true -> imagesMillis
                else -> -1L
            }
            pendingWaitMillis = wait
            if (wait > 0 && switchedOn && !isCommentBlocking()) moveOn(videoId, wait, false)
        }
        events.onPlayback(scope, ID, onPlay = { playing = true }, onPause = { playing = false })
        events.onProgress(scope, ID) { videoId, position, duration ->
            if (isCommentBlocking()) {
                queuedFor = null
                timers.cancel(NEXT)
                return@onProgress
            }
            val left = duration - position
            val id = videoId ?: current
            if (switchedOn && duration > 0 && left in 0 until END_WINDOW_MS && queuedFor != id) moveOn(id, left, true)
        }
    }

    // Fail-open observation of FeedCommentPresenter.onCommentDialogEvent so opening comments immediately cancels
    // any scheduled auto-advance and closing comments lets live/image timers resume cleanly.
    private fun installCommentDialogGuard(
        scope: FeatureScope,
        timers: Timers,
        isCommentBlocking: () -> Boolean,
        moveOn: (videoId: String?, delay: Long, needsPlaying: Boolean) -> Unit,
    ) {
        runCatching {
            val presenter = Class.forName(commentPresenterName, false, hostClassLoader)
            val events = presenter.resolve().optional(silent = true).method {
                name = "onCommentDialogEvent"
                parameterCount = 1
                isSynthetic = false
            }.map { it.self }
            val dialogEvent = events.singleOrNull()?.apply { isAccessible = true } ?: return
            val stateField = dialogEvent.parameterTypes[0].declaredFields.singleOrNull {
                !Modifier.isStatic(it.modifiers) && Modifier.isFinal(it.modifiers) && it.type == Int::class.javaPrimitiveType
            }?.apply { isAccessible = true } ?: return
            scope.hooks.install(dialogEvent, HookSpec(id = "AutoPlayCommentGuard", after = { call ->
                if (call.outcome !is CallOutcome.Returned) return@HookSpec
                val event = call.argument(0) ?: return@HookSpec
                val opened = stateField.getInt(event) == COMMENT_OPENED
                commentDialogOpen = opened
                if (opened) {
                    queuedFor = null
                    timers.cancel(NEXT)
                } else {
                    val wait = pendingWaitMillis
                    if (wait > 0 && switchedOn && !isCommentBlocking()) {
                        moveOn(current, wait, false)
                    }
                }
            }))
        }
    }

    private fun postValueOf(liveData: Class<*>): Method =
        liveData.resolve().optional(silent = true).firstMethodOrNull { name = "postValue"; parameterCount = 1; superclass() }
            ?.self?.apply { makeAccessible() }
            ?: error("${liveData.name} has no postValue")

    companion object : TikTokFeature {
        const val ID = "KeepAutoplayOn"
        const val SCHEME = "scheme"
        const val HOST = "host"
        const val MODULE = "module"
        const val BUTTON = "button"
        const val LIVE_SECONDS = "live-seconds"
        const val IMAGES_SECONDS = "images-seconds"
        const val VIEW_MODEL = "com.ss.android.ugc.aweme.feed.plato.business.contentconsumption.autoplay.AutoPlayViewModel"
        const val LIVE_DATA = "com.ss.android.ugc.aweme.kiwi.viewmodel.QLiveData"
        private const val NEXT = "next"
        private const val LIVE_TYPE = 101
        private const val END_WINDOW_MS = 5000L
        private const val COMMENT_OPENED = 1
        val OPTIONS = listOf(
            ChoiceOption(SCHEME, listOf(HOST, MODULE)),
            ToggleOption(BUTTON),
            NumberOption(LIVE_SECONDS, default = 15, min = 0, max = 3600),
            NumberOption(IMAGES_SECONDS, default = 15, min = 0, max = 3600),
        )

        override fun create(services: TikTokFeatureServices) = with(services) {
            listOf(KeepAutoPlayOn(hostClassLoader, events, scheduler, autoPlayButton, options(ID, OPTIONS), commentOverlay = commentOverlay))
        }
    }
}
