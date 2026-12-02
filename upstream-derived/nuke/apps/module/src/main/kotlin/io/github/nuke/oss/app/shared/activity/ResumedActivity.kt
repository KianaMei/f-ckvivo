package io.github.nuke.oss.app.shared.activity

import android.app.Activity
import android.app.Instrumentation
import com.highcapable.kavaref.KavaRef.Companion.resolve
import io.github.nuke.oss.hook.api.HookHandle
import io.github.nuke.oss.hook.api.HookOwner
import io.github.nuke.oss.hook.api.HookService
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureScope
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.WeakHashMap
import java.util.concurrent.CopyOnWriteArrayList

// The host Activity the user currently sees, followed through Instrumentation's resume and pause calls, which every
// Activity goes through whatever it overrides. Multiple features share one process-wide set of Instrumentation and
// window-focus hooks per HookService, while each instance keeps its own weak reference and lifecycle tied to its scope.
internal class ResumedActivity(
    private val onResumed: (Activity) -> Unit = {},
    private val onPaused: (Activity) -> Unit = {},
    private val onFocusChanged: (Activity, Boolean) -> Unit = { _, _ -> },
    private val trackWindowFocus: Boolean = false,
) {
    @Volatile private var resumed: WeakReference<Activity>? = null
    @Volatile private var windowFocused = true

    fun install(scope: FeatureScope, featureId: String) {
        val hub = hubFor(scope.hookService)
        val subscription = Subscriber(this, trackWindowFocus)
        hub.subscribe(subscription)
        scope.own(AutoCloseable {
            hub.unsubscribe(subscription)
            resumed = null
            windowFocused = false
        })
    }

    fun get(): Activity? = resumed?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }

    fun hasWindowFocus(): Boolean {
        val current = get() ?: return false
        return windowFocused && runCatching { current.hasWindowFocus() }.getOrDefault(windowFocused)
    }

    internal fun dispatchResumed(activity: Activity, focused: Boolean) {
        resumed = WeakReference(activity)
        windowFocused = focused
        onResumed(activity)
    }

    internal fun dispatchPaused(activity: Activity) {
        if (resumed?.get() === activity) {
            resumed = null
            windowFocused = false
            onPaused(activity)
        }
    }

    internal fun dispatchFocusChanged(activity: Activity, hasFocus: Boolean) {
        if (resumed?.get() === activity) {
            windowFocused = hasFocus
            onFocusChanged(activity, hasFocus)
        }
    }

    private class Subscriber(
        val owner: ResumedActivity,
        val trackWindowFocus: Boolean,
    )

    private class ActivityHub(private val service: HookService) {
        private val lock = Any()
        private val subscribers = CopyOnWriteArrayList<Subscriber>()
        private var resumeHandle: HookHandle? = null
        private var pauseHandle: HookHandle? = null
        private var focusHandle: HookHandle? = null
        private var focusSubscribers = 0

        fun subscribe(subscriber: Subscriber) {
            synchronized(lock) {
                if (subscribers.isEmpty()) {
                    resumeHandle = service.install(HUB_OWNER, ON_RESUME, HookSpec(id = "ActivityResumed", after = { call ->
                        (call.argument(0) as? Activity)?.let { activity ->
                            val focused = runCatching { activity.hasWindowFocus() }.getOrDefault(true)
                            for (sub in subscribers) {
                                runCatching { sub.owner.dispatchResumed(activity, focused) }
                            }
                        }
                    }))
                    pauseHandle = service.install(HUB_OWNER, ON_PAUSE, HookSpec(id = "ActivityPaused", before = { call ->
                        val activity = call.argument(0) as? Activity ?: return@HookSpec
                        for (sub in subscribers) {
                            runCatching { sub.owner.dispatchPaused(activity) }
                        }
                    }))
                }
                if (subscriber.trackWindowFocus) {
                    focusSubscribers++
                    val focusMethod = ON_FOCUS
                    if (focusHandle == null && focusMethod != null) {
                        focusHandle = runCatching {
                            service.install(HUB_OWNER, focusMethod, HookSpec(id = "ActivityFocus", after = { call ->
                                val activity = call.receiver as? Activity ?: return@HookSpec
                                val hasFocus = call.argument(0) as? Boolean ?: return@HookSpec
                                for (sub in subscribers) {
                                    if (sub.trackWindowFocus) {
                                        runCatching { sub.owner.dispatchFocusChanged(activity, hasFocus) }
                                    }
                                }
                            }))
                        }.getOrNull()
                    }
                }
                subscribers.add(subscriber)
            }
        }

        fun unsubscribe(subscriber: Subscriber) {
            synchronized(lock) {
                if (!subscribers.remove(subscriber)) return
                if (subscriber.trackWindowFocus) {
                    focusSubscribers = (focusSubscribers - 1).coerceAtLeast(0)
                    if (focusSubscribers == 0) {
                        focusHandle?.close()
                        focusHandle = null
                    }
                }
                if (subscribers.isEmpty()) {
                    resumeHandle?.close()
                    resumeHandle = null
                    pauseHandle?.close()
                    pauseHandle = null
                }
            }
        }
    }

    private companion object {
        val HUB_OWNER = HookOwner("shared:ResumedActivity", "hub")
        val HUBS = WeakHashMap<HookService, ActivityHub>()
        val ON_RESUME: Method by lazy {
            Instrumentation::class.resolve().firstMethod { name = "callActivityOnResume"; parameters(Activity::class) }.self
        }
        val ON_PAUSE: Method by lazy {
            Instrumentation::class.resolve().firstMethod { name = "callActivityOnPause"; parameters(Activity::class) }.self
        }
        val ON_FOCUS: Method? by lazy {
            runCatching {
                Activity::class.java.getDeclaredMethod("onWindowFocusChanged", Boolean::class.javaPrimitiveType)
            }.getOrNull()
        }

        fun hubFor(service: HookService): ActivityHub = synchronized(HUBS) {
            HUBS.getOrPut(service) { ActivityHub(service) }
        }
    }
}
