package io.github.nuke.oss.app.shared.activity

import io.github.nuke.oss.runtime.FeatureScope
import java.util.concurrent.CopyOnWriteArrayList

// The class name of the host Activity in front, for features whose rules differ per screen.
internal interface Foreground {
    fun install(scope: FeatureScope, featureId: String)
    fun activityName(): String?
    fun hasWindowFocus(): Boolean = true
    fun observe(listener: (activityName: String?, hasWindowFocus: Boolean) -> Unit) {}
}

internal class AndroidForeground : Foreground {
    private val listeners = CopyOnWriteArrayList<(String?, Boolean) -> Unit>()
    private val activities = ResumedActivity(
        onResumed = { activity ->
            val focused = runCatching { activity.hasWindowFocus() }.getOrDefault(true)
            notifyListeners(activity.javaClass.name, focused)
        },
        onPaused = { _ -> notifyListeners(null, false) },
        onFocusChanged = { activity, hasFocus -> notifyListeners(activity.javaClass.name, hasFocus) },
        trackWindowFocus = true,
    )

    override fun install(scope: FeatureScope, featureId: String) = activities.install(scope, featureId)

    override fun activityName(): String? = activities.get()?.javaClass?.name

    override fun hasWindowFocus(): Boolean = activities.hasWindowFocus()

    override fun observe(listener: (activityName: String?, hasWindowFocus: Boolean) -> Unit) {
        listeners += listener
    }

    private fun notifyListeners(name: String?, hasFocus: Boolean) {
        for (listener in listeners) listener(name, hasFocus)
    }
}
