package io.github.offlineglass.hook.adapters.xhs

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.content.ContextWrapper
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.adapters.AdapterBarLayout
import io.github.offlineglass.hook.adapters.AdapterOwnedOverlay
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import io.github.offlineglass.hook.navigation.EdgeNavigationCollapse
import io.github.offlineglass.hook.navigation.TextNavigationStyle
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.abs

/** Home feed gesture ownership stays with XHS. Observe input without forwarding or consuming it. */
internal class XhsFeedCollapse(private val renderer: XhsNavigationRenderer, initialHost: GlassHostLayout) {
    private val taskId = generateSequence(initialHost.context) { context ->
        (context as? ContextWrapper)?.baseContext?.takeUnless { it === context }
    }.take(12).filterIsInstance<Activity>().firstOrNull()?.taskId?.takeIf { it >= 0 }
    private var host: GlassHostLayout? = initialHost
    private var feed: View? = null
    private var trackingGesture = false
    private var downX = 0f
    private var downLocalX = 0f
    private var downLocalY = 0f
    private var touchSlop = ViewConfiguration.get(initialHost.context).scaledTouchSlop
    private var directionOrigin = 0f
    private var previousY = 0f
    private var vertical = false
    private val state = XhsFeedCollapseState(
        initialHost.config.feedScrollCollapse && taskId?.let(collapsedTasks::get) == true,
    )
    private var animation: ValueAnimator? = null
    private var animatingTarget = false
    private val bounds = Rect()
    private val rootLocation = IntArray(2)
    private var cachedBase: AdapterBarLayout? = null
    private var cachedLayout: AdapterBarLayout? = null
    private var cachedWidth = 0
    private var cachedHeight = 0
    private var cachedCompactWidth = 0f

    fun update(view: View, enabled: Boolean, selected: Int) {
        val bar = view as? GlassHostLayout ?: return
        if (host !== bar) {
            host = bar
            touchSlop = ViewConfiguration.get(bar.context).scaledTouchSlop
        }
        val animationMatchesTarget = animation?.isRunning == true && animatingTarget == state.isTargetCollapsed
        val result = state.onPreDraw(
            bar.config.feedScrollCollapse,
            enabled,
            selected,
            bar.hasWindowFocus(),
            bar.isShown,
            XhsSidebar.progress(bar) == 0f,
            bar.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) != true,
            bar.width > 0 && bar.height > 0,
            animationMatchesTarget,
        )
        if (!bar.config.feedScrollCollapse) {
            pauseScrollObservation()
            cancelAnimation()
            taskId?.let(collapsedTasks::remove)
            cachedLayout = null
            host = null
            if (result.motion == XhsFeedCollapseState.MotionAction.SNAP_EXPAND) {
                bar.refreshAnimatedBarGeometry()
            }
            return
        }
        if (result.clearTaskCollapse) {
            taskId?.let(collapsedTasks::remove)
        }
        if (result.observeScroll) {
            if (owners[bar.rootView]?.get() !== this) owners[bar.rootView] = WeakReference(this)
        } else {
            pauseScrollObservation()
        }
        applyMotion(bar, result.motion)
    }

    fun layout(base: AdapterBarLayout?, width: Int, height: Int): AdapterBarLayout? {
        val progress = state.progress()
        if (progress <= 0f || width <= height || height <= 0) return base
        val bar = host ?: return base
        val metrics = bar.resources.displayMetrics
        val labelWidth = renderer.compactLabelWidth(metrics.scaledDensity, bar.config.managerEnglishNavigationLabels)
        val compactWidth = TextNavigationStyle.compactCapsuleWidth(
            labelWidth, height, base?.mainHeight ?: height.toFloat(), metrics.density,
        )
        cachedLayout?.let {
            if (cachedBase === base && cachedWidth == width && cachedHeight == height &&
                cachedCompactWidth == compactWidth && it.collapseProgress == progress) return it
        }
        val expanded = base ?: AdapterBarLayout(
            mainWidth = width.toFloat(), actionLeft = width.toFloat(), actionSize = 0f,
            actionIndex = -1,
            navigationIndices = homeIndices,
        )
        return EdgeNavigationCollapse.layout(expanded, width, height, progress, compactWidth, metrics.density).also {
            cachedBase = base
            cachedWidth = width
            cachedHeight = height
            cachedCompactWidth = compactWidth
            cachedLayout = it
        }
    }

    fun indicator(center: Float, width: Float): Pair<Float, Float>? {
        val layout = host?.animatedNavigationLayout() ?: return null
        val p = layout.collapseProgress
        if (p <= 0f) return null
        val inset = 4f * (host?.resources?.displayMetrics?.density ?: return null)
        val innerWidth = (layout.mainWidth - 2f * inset).coerceAtLeast(1f)
        return EdgeNavigationCollapse.selectedCenter(layout, (center - inset) / innerWidth, inset) to
            EdgeNavigationCollapse.selectedWidth(layout, innerWidth / width, inset)
    }

    private fun applyMotion(bar: GlassHostLayout?, motion: XhsFeedCollapseState.MotionAction) {
        when (motion) {
            XhsFeedCollapseState.MotionAction.NONE -> return
            XhsFeedCollapseState.MotionAction.ANIMATE_COLLAPSE -> {
                taskId?.let { collapsedTasks[it] = true }
                if (bar != null) animateTo(bar, collapsed = true)
            }
            XhsFeedCollapseState.MotionAction.ANIMATE_EXPAND -> {
                taskId?.let(collapsedTasks::remove)
                if (bar != null) animateTo(bar, collapsed = false)
            }
            XhsFeedCollapseState.MotionAction.SNAP_EXPAND -> {
                taskId?.let(collapsedTasks::remove)
                cancelAnimation()
                cachedLayout = null
                bar?.refreshAnimatedBarGeometry()
            }
        }
    }

    private fun animateTo(bar: GlassHostLayout, collapsed: Boolean) {
        if (animation?.isRunning == true && animatingTarget == collapsed) return
        cancelAnimation()
        animatingTarget = collapsed
        val end = if (collapsed) 1f else 0f
        val animator = EdgeNavigationCollapse.animatePanels(state.progress(), end) { next ->
            if (state.setProgress(next)) {
                bar.refreshAnimatedBarGeometry()
            }
        }
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(anim: Animator) {
                if (animation === anim) animation = null
            }

            override fun onAnimationCancel(anim: Animator) {
                if (animation === anim) animation = null
            }
        })
        animation = animator
        animator.start()
    }

    private fun cancelAnimation() {
        val current = animation
        animation = null
        current?.cancel()
    }

    private fun canAnimate(bar: GlassHostLayout?): Boolean =
        bar != null && bar.isAttachedToWindow && bar.isShown && bar.hasWindowFocus() &&
            bar.width > 0 && bar.height > 0

    private fun observe(event: MotionEvent) {
        val bar = host ?: return
        if (!state.isScrollObserving || !XhsFeedCollapseState.isCollapsiblePage(state.page())) {
            pauseScrollObservation()
            return
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                feed = null
                vertical = false
                bar.rootView.getLocationOnScreen(rootLocation)
                val localX = event.rawX - rootLocation[0]
                val localY = event.rawY - rootLocation[1]
                trackingGesture = !bar.getGlobalVisibleRect(bounds) || localY < bounds.top
                if (!trackingGesture) return
                downX = event.rawX
                downLocalX = localX
                downLocalY = localY
                directionOrigin = event.rawY
                previousY = event.rawY
            }
            MotionEvent.ACTION_MOVE -> {
                if (!trackingGesture) return
                val slop = touchSlop
                val y = event.rawY
                val dy = y - directionOrigin
                if (!vertical && abs(event.rawX - downX) > slop && abs(event.rawX - downX) > abs(dy)) {
                    trackingGesture = false
                    return
                }
                if (vertical && ((y > previousY && dy < 0) || (y < previousY && dy > 0))) {
                    directionOrigin = previousY
                }
                previousY = y
                if (abs(y - directionOrigin) < slop * 2) return
                if (!vertical) {
                    feed = findFeed(bar.rootView, downLocalX.toInt(), downLocalY.toInt())
                    vertical = true
                }
                val source = feed?.takeIf { it.isAttachedToWindow && it.isShown }
                if (source == null) {
                    trackingGesture = false
                    return
                }
                val scrollDown = y < directionOrigin
                val action = state.onFeedScroll(scrollDown, source.canScrollVertically(1))
                applyMotion(bar, action)
                directionOrigin = y
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                trackingGesture = false
                feed = null
            }
        }
    }

    private fun findFeed(root: View, x: Int, y: Int): View? {
        val queue = ArrayDeque<View>()
        queue.add(root)
        repeat(160) {
            val view = queue.removeFirstOrNull() ?: return null
            if (!view.isShown || view is AdapterOwnedOverlay || view is GlassHostLayout ||
                !view.getGlobalVisibleRect(bounds) || !bounds.contains(x, y)) return@repeat
            if (XhsTopBinding.isRecycler(view)) {
                if (view.height >= root.height / 3 && view.width >= root.width / 2 &&
                    (view.canScrollVertically(1) || view.canScrollVertically(-1))) return view
                // A horizontal pager may itself use RecyclerView and contain a vertical feed.
                if (!view.canScrollHorizontally(1) && !view.canScrollHorizontally(-1)) return@repeat
            }
            if (view is ViewGroup) for (index in view.childCount - 1 downTo 0) queue.add(view.getChildAt(index))
        }
        return null
    }

    fun intercept(view: View, event: MotionEvent): Boolean? {
        val bar = view as? GlassHostLayout
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val layout = bar?.animatedNavigationLayout()
            val insideCompact = layout != null &&
                EdgeNavigationCollapse.containsMain(layout, view.height, event.x, event.y)
            val active = state.onCompactTouchDown(event.x, event.y, insideCompact)
            if (active && bar != null && host !== bar) {
                host = bar
                touchSlop = ViewConfiguration.get(bar.context).scaledTouchSlop
            }
        }
        if (!state.isCompactTouchActive) return null
        when (event.actionMasked) {
            MotionEvent.ACTION_UP -> {
                val layout = bar?.animatedNavigationLayout()
                val insideCompact = layout != null &&
                    EdgeNavigationCollapse.containsMain(layout, view.height, event.x, event.y)
                val targetBar = bar ?: host
                val action = state.onCompactTouchUp(
                    event.x, event.y, touchSlop.toFloat(), insideCompact, canAnimate(targetBar),
                )
                applyMotion(targetBar, action)
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> state.onCompactTouchCancel()
        }
        return true
    }

    fun onTabSwitched(index: Int) {
        pauseScrollObservation()
        val bar = host
        if (!XhsFeedCollapseState.isCollapsiblePage(index)) {
            taskId?.let(collapsedTasks::remove)
        }
        val action = state.onTabSwitched(index, canAnimate(bar))
        applyMotion(bar, action)
    }

    fun onWindowFocusLost() {
        pauseScrollObservation()
        state.onWindowFocusLost()
    }

    private fun pauseScrollObservation() {
        host?.rootView?.let { if (owners[it]?.get() === this) owners.remove(it) }
        feed = null
        trackingGesture = false
        vertical = false
    }

    fun detach(reset: Boolean = true) {
        val oldHost = host
        pauseScrollObservation()
        cancelAnimation()
        host = null
        if (reset) {
            taskId?.let(collapsedTasks::remove)
        }
        cachedLayout = null
        if (state.detach(reset)) {
            oldHost?.refreshAnimatedBarGeometry()
        }
    }

    companion object {
        // Window transitions may dispose of a host and create another one in
        // the same Android task. Retain only the intent, never views or animators.
        private val collapsedTasks = object : LinkedHashMap<Int, Boolean>(16, .75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Boolean>?): Boolean = size > 16
        }
        private val homeIndices = (0..4).toList()
        private val owners = WeakHashMap<View, WeakReference<XhsFeedCollapse>>()

        fun install() {
            XposedBridge.hookAllMethods(Activity::class.java, "dispatchTouchEvent", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val activity = param.thisObject as? Activity ?: return
                    val root = activity.window?.peekDecorView() ?: return
                    val owner = owners[root]?.get() ?: return
                    (param.args.firstOrNull() as? MotionEvent)?.let(owner::observe)
                }
            })
        }
    }
}
