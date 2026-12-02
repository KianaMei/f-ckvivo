package io.github.offlineglass.hook.adapters.douyin

import io.github.offlineglass.config.GlassConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DouyinSearchPlacementTest {
    @Test
    fun detachedPublishKeepsTopSearchOnHome() {
        val bottomLayout = DouyinAdapter.barLayout(GlassConfig(detachedPublish = true), 360, 56, 1f, 5)

        assertEquals(2, bottomLayout?.actionIndex)
        assertFalse("The publish capsule must leave the top search visible", DouyinAdapter.hasDetachedSearch(bottomLayout))
    }

    @Test
    fun visibleSearchCapsuleTakesOverFromTopSearch() {
        val bottomLayout = DouyinAdapter.barLayout(GlassConfig(douyinDetachedSearch = true), 360, 56, 1f, 5)

        assertEquals(DouyinTopBar.SEARCH_INDEX, bottomLayout?.actionIndex)
        assertTrue(DouyinAdapter.hasDetachedSearch(bottomLayout))
    }

    @Test
    fun topSearchReturnsWhenBottomSearchHasNoVisibleLayout() {
        val bottomLayout = DouyinAdapter.barLayout(GlassConfig(douyinDetachedSearch = true), 360, 56, 1f, 5)
        assertNotNull(bottomLayout)

        assertFalse(DouyinAdapter.hasDetachedSearch(bottomLayout?.copy(actionSize = 0f)))
        assertFalse(DouyinAdapter.hasDetachedSearch(null))
    }
}
