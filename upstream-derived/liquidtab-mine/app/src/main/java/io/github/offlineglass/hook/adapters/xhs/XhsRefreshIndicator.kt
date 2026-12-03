package io.github.offlineglass.hook.adapters.xhs

import android.view.View
import android.view.ViewGroup
import android.widget.ImageView

/** Only relocate the native circle; pulling distance, callbacks and content stay native. */
internal class XhsRefreshIndicator {
    private val originals = LinkedHashMap<View, Float>()
    private var circles = emptyList<View>()
    private val location = IntArray(2)
    private val rootLocation = IntArray(2)
    fun discover(root: View) {
        val found = ArrayList<View>()
        fun walk(view: View) {
            if (view is io.github.offlineglass.hook.adapters.AdapterOwnedOverlay || view is io.github.offlineglass.hook.GlassHostLayout) return
            if (view is ViewGroup && swipeRefreshTypes.get(view.javaClass)) {
                var candidate: View? = null
                var matches = 0
                for (i in 0 until view.childCount) {
                    val child = view.getChildAt(i)
                    if (child is ImageView && child.javaClass.name == "androidx.swiperefreshlayout.widget.CircleImageView" &&
                        child.drawable?.let { circularProgressTypes.get(it.javaClass) } == true) {
                        candidate = child
                        matches++
                    }
                }
                if (matches == 1 && candidate != null) found.add(candidate)
            }
            // No need to descend through feed cells to find a refresh container.
            if (XhsTopBinding.isRecycler(view)) return
            if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
        }
        walk(root)
        originals.keys.toList().filter { it !in found }.forEach { old -> originals.remove(old)?.let { old.translationY = it } }
        circles = found
    }
    fun update(root: View, headerBottom: Int, knownRootTop: Int? = null) {
        if (circles.isEmpty()) return
        val rootTop = knownRootTop ?: run { root.getLocationInWindow(rootLocation); rootLocation[1] }
        val floor = headerBottom + 8f * root.resources.displayMetrics.density
        for (circle in circles) {
            if (!circle.isAttachedToWindow || !circle.isShown) continue
            val base = originals.getOrPut(circle) { circle.translationY }
            val parent = circle.parent as? View ?: continue
            parent.getLocationInWindow(location)
            val delta = (floor - (location[1] - rootTop)).coerceAtLeast(0f)
            circle.getLocationInWindow(location)
            val unshiftedY = location[1] - rootTop - circle.translationY + base
            val offset = maxOf(delta, floor - unshiftedY)
            val wanted = base + offset
            if (kotlin.math.abs(circle.translationY - wanted) > .5f) circle.translationY = wanted
        }
    }
    fun restore() {
        originals.forEach { (view, translation) -> view.translationY = translation }
        originals.clear(); circles = emptyList()
    }
    private companion object {
        val swipeRefreshTypes = classNameCache("androidx.swiperefreshlayout.widget.SwipeRefreshLayout")
        val circularProgressTypes = classNameCache("androidx.swiperefreshlayout.widget.CircularProgressDrawable")

        fun classNameCache(target: String) = object : ClassValue<Boolean>() {
            override fun computeValue(type: Class<*>): Boolean {
                var current: Class<*>? = type
                while (current != null) {
                    if (current.name == target) return true
                    current = current.superclass
                }
                return false
            }
        }
    }
}
