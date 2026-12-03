package io.github.offlineglass.hook.adapters.xhs

import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.adapters.AdapterOwnedOverlay

/** Target-local semantic and structural lookup. */
internal object XhsTopBinding {
    private val recyclerTypes = object : ClassValue<Boolean>() {
        override fun computeValue(type: Class<*>): Boolean {
            var current: Class<*>? = type
            while (current != null) {
                val name = current.name
                if (name == "androidx.recyclerview.widget.RecyclerView" ||
                    name == "android.support.v7.widget.RecyclerView") return true
                current = current.superclass
            }
            return false
        }
    }
    fun isRecycler(view: View): Boolean = recyclerTypes.get(view.javaClass)
    fun find(root: View, matches: (View) -> Boolean): View? {
        if (root is AdapterOwnedOverlay || root is GlassHostLayout) return null
        if (matches(root)) return root
        if (isRecycler(root)) return null
        if (root is ViewGroup) for (i in 0 until root.childCount)
            find(root.getChildAt(i), matches)?.let { return it }
        return null
    }

    fun headerAction(tabs: View, right: Boolean): View? {
        val position = IntArray(2)
        tabs.getLocationInWindow(position)
        val tabX = position[0]; val tabY = position[1]
        val density = tabs.resources.displayMetrics.density
        fun valid(view: View): Boolean {
            if (view !is ImageView || view.width <= 0 || view.height <= 0) return false
            view.getLocationInWindow(position)
            return kotlin.math.abs(position[1] + view.height / 2 - tabY - tabs.height / 2) < 32 * density &&
                if (right) position[0] >= tabX + tabs.width else position[0] + view.width <= tabX
        }
        // Ascend only the home header; never borrow a search icon from the feed.
        var parent = tabs.parent as? ViewGroup
        repeat(4) {
            val scope = parent ?: return null
            find(scope) { valid(it) && it.hasOnClickListeners() }?.let { return it }
            parent = scope.parent as? ViewGroup
        }
        return null
    }

    // Wide/fold layouts replace the search icon with a clickable hot-word
    // capsule TextView at the same header row. Bind it the same structural
    // way as the icon: right of the tabs, vertically aligned, clickable.
    fun headerText(tabs: View): View? {
        val position = IntArray(2)
        tabs.getLocationInWindow(position)
        val tabX = position[0]; val tabY = position[1]
        val density = tabs.resources.displayMetrics.density
        fun valid(view: View): Boolean {
            if (view !is TextView || view.width <= 0 || view.height <= 0 || !view.hasOnClickListeners()) return false
            view.getLocationInWindow(position)
            return kotlin.math.abs(position[1] + view.height / 2 - tabY - tabs.height / 2) < 32 * density &&
                position[0] >= tabX + tabs.width
        }
        var parent = tabs.parent as? ViewGroup
        repeat(4) {
            val scope = parent ?: return null
            find(scope) { valid(it) }?.let { return it }
            parent = scope.parent as? ViewGroup
        }
        return null
    }

    fun channelRow(root: View): View? = find(root) {
        it.javaClass.name == "com.xingin.xhs.homepage.explorefeed.smoothexplore.SmoothExploreView"
    }?.let { smooth ->
        find(smooth) { it.javaClass.name == "com.xingin.matrix.widgets.NewTabLayout" }?.parent as? View
    }

    fun sheet(root: ViewGroup, category: View?): ViewGroup? {
        if (category == null || !category.isShown) return null
        var child: View = category
        while (child.parent is View && child.parent !== root) child = child.parent as View
        return (child as? ViewGroup)?.takeIf { it !== root && it.parent === root }
    }

    fun spacer(sheet: ViewGroup?): View? = sheet?.let {
        // Verified native sheet: LinearLayout(spacer View, FrameLayout(category)).
        if (it.childCount >= 2) it.getChildAt(0).takeIf { child ->
            child.javaClass == View::class.java && child.hasOnClickListeners()
        } else null
    }
}
