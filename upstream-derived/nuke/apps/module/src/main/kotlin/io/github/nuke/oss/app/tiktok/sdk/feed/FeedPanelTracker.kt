package io.github.nuke.oss.app.tiktok.sdk.feed

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import io.github.nuke.oss.app.shared.reflect.NamedCall
import io.github.nuke.oss.app.shared.reflect.NamedFieldAlias
import io.github.nuke.oss.app.shared.reflect.SerializedField
import io.github.nuke.oss.hook.api.CallOutcome
import io.github.nuke.oss.hook.api.HookCapability
import io.github.nuke.oss.hook.api.HookHandle
import io.github.nuke.oss.hook.api.HookOwner
import io.github.nuke.oss.hook.api.HookService
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureScope
import java.lang.ref.WeakReference
import java.lang.reflect.Executable
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

// Android 17 profile-guided AOT (base.dm) can inline BaseListFragmentPanel.<init> into concrete
// subclasses, leaving constructor-only panel tables empty and missing obfuscated page-selection
// hooks. This tracker provides:
//   1. Runtime panel discovery via getCurrentAweme() / onPageScrollStateChanged(int) plus subclass constructors.
//   2. Dynamic VerticalViewPager.addOnPageChangeListener -> onPageSelected(int) observation.
//   3. Zero-obfuscation currentPageIdentity / Aweme / ViewPager lookup directly from the visible view tree.
internal object FeedPanelTracker {
    const val BASE_PANEL_CLASS = "com.ss.android.ugc.aweme.feed.panel.BaseListFragmentPanel"
    const val VERTICAL_VIEW_PAGER_CLASS = "com.ss.android.ugc.aweme.common.widget.VerticalViewPager"
    val CONCRETE_PANEL_CLASSES = listOf(
        "com.ss.android.ugc.aweme.feed.panel.FullFeedFragmentPanel",
        "com.ss.android.ugc.aweme.feed.panel.FollowFeedFragmentPanel",
        "com.ss.android.ugc.aweme.feed.ui.FamiliarFullFeedFragmentPanel",
    )

    private const val ACTIVE_PROGRESS_MIN_DELTA_MS = 180L
    private const val SCROLL_STATE_IDLE = 0

    private val awemeIdField = NamedFieldAlias("aid", "aweme_id")
    private val awemeIdSerialized = SerializedField("aweme_id")
    private val getAidCall = NamedCall("getAid")
    private val getCurrentAwemeCall = NamedCall("getCurrentAweme")
    private val getCurrentItemCall = NamedCall("getCurrentItem")
    private val getAdapterCall = NamedCall("getAdapter")
    private val getItemMethodCache = object : ClassValue<Method?>() {
        override fun computeValue(type: Class<*>): Method? = runCatching {
            type.getMethod("getItem", Int::class.javaPrimitiveType).apply { isAccessible = true }
        }.getOrNull()
    }
    private val pagerFieldCache = object : ClassValue<Field?>() {
        override fun computeValue(type: Class<*>): Field? {
            var current: Class<*>? = type
            while (current != null && current != Any::class.java) {
                val declared = runCatching { current.declaredFields }.getOrNull().orEmpty()
                val byType = declared.firstOrNull { !Modifier.isStatic(it.modifiers) && isVerticalViewPagerType(it.type) }
                if (byType != null) return byType.apply { isAccessible = true }
                current = current.superclass
            }
            return runCatching { type.getField("f").apply { isAccessible = true } }.getOrNull()
        }
    }
    private val verticalPagerTypes = object : ClassValue<Boolean>() {
        override fun computeValue(type: Class<*>): Boolean {
            var current: Class<*>? = type
            while (current != null) {
                if (current.name == VERTICAL_VIEW_PAGER_CLASS) return true
                current = current.superclass
            }
            return false
        }
    }
    private val awemeTypes = object : ClassValue<Boolean>() {
        override fun computeValue(type: Class<*>): Boolean {
            var current: Class<*>? = type
            while (current != null) {
                if (current.name.endsWith(".Aweme")) return true
                current = current.superclass
            }
            return false
        }
    }

    // Live BaseListFragmentPanel instances observed via constructors or runtime method calls.
    private val panels: MutableSet<Any> = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap()))
    @Volatile private var lastPanelRef: WeakReference<Any> = WeakReference(null)
    @Volatile private var selectedPanel: WeakReference<Any> = WeakReference(null)
    @Volatile private var lastPager: WeakReference<Any> = WeakReference(null)

    private val HUB_OWNER = HookOwner("shared:FeedPanelTracker", "hub")
    private val hubs = WeakHashMap<HookService, HashMap<HubKey, FallbackHub>>()

    private data class HubKey(
        val basePanelClassName: String,
        val concretePanelClassNames: List<String>,
        val verticalViewPagerClassName: String,
    )

    private class FallbackSubscriber(
        val onPageSelected: (pager: Any?, position: Int, pageIdentity: String?) -> Unit,
        val onPanelAweme: (aweme: Any) -> Unit,
    )

    private class FallbackHub(
        private val service: HookService,
        private val key: HubKey,
    ) {
        private val lock = Any()
        private val subscribers = CopyOnWriteArrayList<FallbackSubscriber>()
        private val handles = ArrayList<HookHandle>()
        private val hookedTargets = ConcurrentHashMap.newKeySet<Executable>()
        private val hookedListenerTypes = ConcurrentHashMap.newKeySet<String>()
        private val listenerPagers = Collections.synchronizedMap(WeakHashMap<Any, WeakReference<Any>>())
        @Volatile private var active = false

        fun subscribe(hostClassLoader: ClassLoader, subscriber: FallbackSubscriber) {
            synchronized(lock) {
                val first = subscribers.isEmpty()
                subscribers.add(subscriber)
                if (first) {
                    active = true
                    installPagerListenerHook(hostClassLoader)
                    installPanelDiscoveryHooks(hostClassLoader)
                }
            }
        }

        fun unsubscribe(subscriber: FallbackSubscriber) {
            val toClose = synchronized(lock) {
                if (!subscribers.remove(subscriber)) return
                if (subscribers.isNotEmpty()) return
                active = false
                hookedTargets.clear()
                hookedListenerTypes.clear()
                listenerPagers.clear()
                handles.toList().also { handles.clear() }
            }
            for (handle in toClose) runCatching { handle.close() }
        }

        private fun installSharedHook(target: Executable, spec: HookSpec) {
            if (!hookedTargets.add(target)) return
            runCatching {
                val handle = service.install(HUB_OWNER, target, spec)
                synchronized(lock) {
                    if (active) handles += handle else runCatching { handle.close() }
                }
            }.onFailure {
                hookedTargets.remove(target)
            }
        }

        private fun installPagerListenerHook(hostClassLoader: ClassLoader) {
            val pagerClass = runCatching { Class.forName(key.verticalViewPagerClassName, false, hostClassLoader) }.getOrNull() ?: return
            val methods = runCatching { pagerClass.declaredMethods }.getOrNull() ?: return
            for (method in methods) {
                if (method.isSynthetic || Modifier.isAbstract(method.modifiers) || Modifier.isStatic(method.modifiers)) continue
                if (method.name != "addOnPageChangeListener" || method.parameterCount != 1) continue
                method.isAccessible = true
                installSharedHook(method, HookSpec(
                    id = "VvpAddListener:${pagerClass.name}:${method.parameterTypes[0].simpleName}",
                    after = { call ->
                        if (call.outcome !is CallOutcome.Returned) return@HookSpec
                        val pager = call.receiver
                        if (pager != null) rememberPager(pager)
                        val listener = call.argument(0) ?: return@HookSpec
                        if (pager != null) listenerPagers[listener] = WeakReference(pager)
                        val type = listener.javaClass
                        if (active && hookedListenerTypes.add(type.name)) {
                            hookPageChangeListenerType(type)
                        }
                    },
                ))
            }
        }

        private fun hookPageChangeListenerType(listenerType: Class<*>) {
            val onSelected = runCatching {
                listenerType.getMethod("onPageSelected", Int::class.javaPrimitiveType)
            }.getOrNull() ?: return
            if (Modifier.isAbstract(onSelected.modifiers) || Modifier.isNative(onSelected.modifiers)) return
            onSelected.isAccessible = true
            installSharedHook(onSelected, HookSpec(
                id = "VvpSelected:${listenerType.name}",
                after = { call ->
                    if (call.outcome !is CallOutcome.Returned) return@HookSpec
                    val position = call.argument(0) as? Int ?: return@HookSpec
                    val pager = call.receiver?.let { listenerPagers[it]?.get() } ?: lastPager.get()
                    if (pager != null) rememberPager(pager)
                    val identity = pager?.let { pageIdentityOf(it, position) }
                    for (sub in subscribers) {
                        runCatching { sub.onPageSelected(pager, position, identity) }
                    }
                },
            ))
        }

        private fun installPanelDiscoveryHooks(hostClassLoader: ClassLoader) {
            val basePanel = runCatching { Class.forName(key.basePanelClassName, false, hostClassLoader) }.getOrNull() ?: return
            hookPanelConstructors(basePanel)
            for (subclassName in key.concretePanelClassNames) {
                val subclass = runCatching { Class.forName(subclassName, false, hostClassLoader) }.getOrNull() ?: continue
                if (basePanel.isAssignableFrom(subclass)) {
                    hookPanelConstructors(subclass)
                }
            }

            // Runtime panel discovery: survives Android 17 base.dm AOT constructor inlining.
            runCatching { basePanel.getDeclaredMethod("getCurrentAweme") }.getOrNull()?.let { method ->
                if (!Modifier.isAbstract(method.modifiers)) {
                    method.isAccessible = true
                    installSharedHook(method, HookSpec(
                        id = "PanelGetCurrentAweme:${basePanel.name}",
                        before = { call -> rememberPanel(call.receiver) },
                    ))
                }
            }
            runCatching {
                basePanel.getDeclaredMethod("onPageScrollStateChanged", Int::class.javaPrimitiveType)
            }.getOrNull()?.let { method ->
                if (!Modifier.isAbstract(method.modifiers)) {
                    method.isAccessible = true
                    installSharedHook(method, HookSpec(
                        id = "PanelScrollState:${basePanel.name}",
                        after = { call ->
                            if (call.outcome !is CallOutcome.Returned) return@HookSpec
                            val panel = call.receiver ?: return@HookSpec
                            markSelectedPanel(panel)
                            val scrollState = call.argument(0) as? Int
                            if (scrollState == SCROLL_STATE_IDLE) {
                                val aweme = runCatching { getCurrentAwemeCall.of(panel)?.invoke(panel) }.getOrNull()
                                if (aweme != null) {
                                    for (sub in subscribers) {
                                        runCatching { sub.onPanelAweme(aweme) }
                                    }
                                }
                            }
                        },
                    ))
                }
            }
        }

        private fun hookPanelConstructors(type: Class<*>) {
            val constructors = runCatching { type.declaredConstructors }.getOrNull() ?: return
            constructors.forEachIndexed { index, constructor ->
                if (constructor.isSynthetic) return@forEachIndexed
                constructor.isAccessible = true
                installSharedHook(constructor, HookSpec(
                    id = "PanelInit:${type.name}:$index",
                    requiredCapabilities = setOf(HookCapability.CONSTRUCTOR_OBSERVE_AFTER),
                    after = { call ->
                        if (call.outcome is CallOutcome.Returned) rememberPanel(call.receiver)
                    },
                ))
            }
        }
    }

    internal fun rememberPanel(panel: Any?) {
        if (panel == null) return
        if (lastPanelRef.get() === panel) return
        lastPanelRef = WeakReference(panel)
        panels.add(panel)
    }

    internal fun markSelectedPanel(panel: Any?) {
        if (panel == null) return
        rememberPanel(panel)
        if (selectedPanel.get() !== panel) {
            selectedPanel = WeakReference(panel)
        }
    }

    internal fun rememberPager(pager: Any?) {
        if (pager == null) return
        if (lastPager.get() !== pager) {
            lastPager = WeakReference(pager)
        }
    }

    internal fun clearTrackedForTest() {
        panels.clear()
        lastPanelRef = WeakReference(null)
        selectedPanel = WeakReference(null)
        lastPager = WeakReference(null)
    }

    // Best-effort, fail-open installation of runtime panel discovery and VerticalViewPager page-change
    // hooks multiplexed per HookService. Never throws if any optional host class is absent.
    fun installFallbacks(
        scope: FeatureScope,
        featureId: String,
        hostClassLoader: ClassLoader,
        basePanelClassName: String = BASE_PANEL_CLASS,
        concretePanelClassNames: List<String> = CONCRETE_PANEL_CLASSES,
        verticalViewPagerClassName: String = VERTICAL_VIEW_PAGER_CLASS,
        onPageSelected: (pager: Any?, position: Int, pageIdentity: String?) -> Unit = { _, _, _ -> },
        onPanelAweme: (aweme: Any) -> Unit = {},
    ) {
        val key = HubKey(basePanelClassName, concretePanelClassNames, verticalViewPagerClassName)
        val hub = synchronized(hubs) {
            hubs.getOrPut(scope.hookService) { HashMap() }.getOrPut(key) { FallbackHub(scope.hookService, key) }
        }
        val subscriber = FallbackSubscriber(onPageSelected, onPanelAweme)
        hub.subscribe(hostClassLoader, subscriber)
        scope.own(AutoCloseable { hub.unsubscribe(subscriber) })
    }

    // Stable "pagerHash#currentItem" identity read directly from the visible VerticalViewPager.
    fun currentPageIdentity(decor: View?): String? {
        if (decor == null) return null
        val decorVisible = Rect()
        if (!decor.getGlobalVisibleRect(decorVisible)) return null
        val pager = findVisibleVerticalViewPager(decor, decor, decorVisible.centerX(), decorVisible.centerY())
            ?: return null
        val item = (runCatching { getCurrentItemCall.of(pager)?.invoke(pager) }.getOrNull() as? Number)?.toInt()
            ?: return null
        return pageIdentityOf(pager, item)
    }

    fun currentPager(decor: View?): Any? {
        val panel = selectedPanel.get()
        if (panel != null) {
            val field = pagerFieldCache.get(panel.javaClass)
            val candidate = runCatching { field?.get(panel) }.getOrNull()
            if (candidate is View && candidate.isAttachedToWindow && (decor == null || candidate.rootView === decor)) {
                return candidate
            }
        }
        if (decor != null) {
            val decorVisible = Rect()
            if (decor.getGlobalVisibleRect(decorVisible)) {
                findVisibleVerticalViewPager(decor, decor, decorVisible.centerX(), decorVisible.centerY())?.let { return it }
            }
        }
        return lastPager.get()
    }

    fun currentAweme(decor: View?, isAweme: (Any) -> Boolean = ::isAwemeInstance): Any? {
        val snapshot = synchronized(panels) { panels.toList() }
        val preferred = selectedPanel.get()
        val ordered = if (preferred != null) listOf(preferred) + snapshot.filter { it !== preferred } else snapshot
        for (panel in ordered) {
            val pager = runCatching { pagerFieldCache.get(panel.javaClass)?.get(panel) }.getOrNull()
            if (pager is View && decor != null && (!pager.isAttachedToWindow || pager.rootView !== decor || !isEffectivelyVisible(pager, decor))) {
                continue
            }
            val aweme = runCatching { getCurrentAwemeCall.of(panel)?.invoke(panel) }.getOrNull()
            if (aweme != null && isAweme(aweme)) return aweme
        }
        if (decor == null) return null
        val decorVisible = Rect()
        if (!decor.getGlobalVisibleRect(decorVisible)) return null
        val pager = findVisibleVerticalViewPager(decor, decor, decorVisible.centerX(), decorVisible.centerY())
            ?: return null
        return resolveAwemeFromPager(pager, isAweme = isAweme)
    }

    fun hasVisibleVerticalViewPager(decor: View?): Boolean {
        if (decor == null) return false
        val decorVisible = Rect()
        if (!decor.getGlobalVisibleRect(decorVisible)) return false
        return findVisibleVerticalViewPager(decor, decor, decorVisible.centerX(), decorVisible.centerY()) != null
    }

    internal fun findVisibleVerticalViewPager(node: View?, decor: View, centerX: Int, centerY: Int): View? {
        if (node == null || !node.isAttachedToWindow || node.visibility != View.VISIBLE || node.alpha <= 0.05f) {
            return null
        }
        var best: View? = null
        var bestArea = 0L
        if (isVerticalViewPagerType(node.javaClass) && isEffectivelyVisible(node, decor)) {
            val visible = Rect()
            if (node.getGlobalVisibleRect(visible) && visible.contains(centerX, centerY)) {
                val area = visible.width().toLong() * visible.height().toLong()
                val decorArea = decor.width.toLong() * decor.height.toLong()
                if (decorArea > 0L && area >= decorArea / 5L) {
                    best = node
                    bestArea = area
                }
            }
        }
        if (node is ViewGroup) {
            for (index in 0 until node.childCount) {
                val childBest = findVisibleVerticalViewPager(node.getChildAt(index), decor, centerX, centerY)
                if (childBest != null) {
                    val childArea = childBest.width.toLong() * childBest.height.toLong()
                    // Prefer the innermost matching VerticalViewPager (e.g. RTViewPager) when nested.
                    if (best == null || childArea <= bestArea) {
                        best = childBest
                        bestArea = childArea
                    }
                }
            }
        }
        return best
    }

    private fun isEffectivelyVisible(view: View, decor: View): Boolean {
        var current: View? = view
        while (current != null) {
            if (current.visibility != View.VISIBLE || current.alpha <= 0.05f) return false
            if (current === decor) return true
            current = current.parent as? View
        }
        return true
    }

    internal fun isVerticalViewPagerType(type: Class<*>): Boolean = verticalPagerTypes.get(type)

    // Pure JVM-testable helpers below.

    internal fun pageIdentityOf(pager: Any, position: Int): String = "${System.identityHashCode(pager)}#$position"

    internal fun isDifferentKnownPage(previousPage: String?, currentPage: String?): Boolean =
        !previousPage.isNullOrEmpty() && !currentPage.isNullOrEmpty() && previousPage != currentPage

    // A genuinely playing engine advances its clock by >= 180 ms; a prepare_only preloaded engine stays frozen at 0 ms.
    internal fun isActivelyAdvancingPosition(baselinePos: Long, currentPos: Long): Boolean =
        baselinePos >= 0L && currentPos - baselinePos >= ACTIVE_PROGRESS_MIN_DELTA_MS

    internal fun isAwemeInstance(candidate: Any?): Boolean =
        candidate != null && awemeTypes.get(candidate.javaClass)

    internal fun readAwemeId(aweme: Any): String? {
        val fromAlias = runCatching { awemeIdField.of(aweme)?.get(aweme) as? String }.getOrNull()
        if (!fromAlias.isNullOrEmpty()) return fromAlias
        val fromGetter = runCatching { getAidCall.of(aweme)?.invoke(aweme) as? String }.getOrNull()
        if (!fromGetter.isNullOrEmpty()) return fromGetter
        val fromSerialized = runCatching { awemeIdSerialized.of(aweme)?.get(aweme) as? String }.getOrNull()
        return fromSerialized?.takeIf { it.isNotEmpty() }
    }

    internal fun resolveAwemeFromPager(
        pager: Any,
        position: Int? = null,
        isAweme: (Any) -> Boolean = ::isAwemeInstance,
    ): Any? {
        val index = position ?: (runCatching { getCurrentItemCall.of(pager)?.invoke(pager) }.getOrNull() as? Number)?.toInt()
            ?: return null
        if (index < 0) return null
        val adapter = runCatching { getAdapterCall.of(pager)?.invoke(pager) }.getOrNull() ?: return null
        val item = runCatching { getItemMethodCache.get(adapter.javaClass)?.invoke(adapter, index) }.getOrNull() ?: return null
        return item.takeIf(isAweme)
    }
}
