package io.github.nuke.oss.app.tiktok.injector

import io.github.nuke.oss.app.shared.activity.ResumedActivity
import io.github.nuke.oss.app.tiktok.feature.playback.CommentOverlayGuard
import io.github.nuke.oss.runtime.FeatureScope

// Checks the currently resumed host Activity for a visibly open comment sheet/panel.
internal class AndroidCommentOverlayGuard : CommentOverlayGuard {
    private val activities = ResumedActivity()

    override fun install(scope: FeatureScope, featureId: String) {
        activities.install(scope, featureId)
    }

    override fun isCommentVisible(): Boolean =
        isCommentOverlayVisible(activities.get()?.window?.decorView?.rootView)
}
