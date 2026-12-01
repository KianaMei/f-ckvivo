package io.github.nuke.oss.app.tiktok

import io.github.nuke.oss.app.tiktok.feature.feed.UnfilterStoryDownload
import io.github.nuke.oss.app.tiktok.query.DownloadQueries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class UnfilterStoryDownloadTest : HookHarness() {
    enum class ModuleId(private val wireId: String) {
        DISLIKE("dislike"),
        DOWNLOAD("download"),
        REPORT("report"),
        ;

        fun getId(): String = wireId
    }

    enum class ObfuscatedModuleId(private val wireId: String) {
        A("dislike"),
        B("download"),
        ;

        fun id(): String = wireId
    }

    class FakeSharePanelBtn {
        @JvmField var a: String? = null
    }

    class FakeSharePanelLine {
        @JvmField var a: List<FakeSharePanelBtn>? = null
    }

    class FakeSharePanelFuncConfig(private val lines: List<FakeSharePanelLine>?) {
        fun getFuncConfig(): List<FakeSharePanelLine>? = lines
    }

    class FakeStory25SharePanelConfig(
        private val otherWhiteList: List<String>?,
        private val selfWhiteList: List<String>?,
        private val selfOutOfTtlBlackList: List<String>?,
    ) {
        fun getOtherWhiteList(): List<String>? = otherWhiteList
        fun getSelfWhiteList(): List<String>? = selfWhiteList
        fun getSelfOutOfTtlBlackList(): List<String>? = selfOutOfTtlBlackList
    }

    private val getId = method(ModuleId::class.java, "getId")
    private val getFuncConfig = method(FakeSharePanelFuncConfig::class.java, "getFuncConfig")
    private val lineField = FakeSharePanelLine::class.java.getDeclaredField("a")
    private val keyField = FakeSharePanelBtn::class.java.getDeclaredField("a")
    private val getOtherWhiteList = method(FakeStory25SharePanelConfig::class.java, "getOtherWhiteList")
    private val getSelfWhiteList = method(FakeStory25SharePanelConfig::class.java, "getSelfWhiteList")
    private val getSelfOutOfTtlBlackList = method(FakeStory25SharePanelConfig::class.java, "getSelfOutOfTtlBlackList")

    private fun feature(includeOptional: Boolean = true): UnfilterStoryDownload {
        val entries = mutableListOf<Pair<io.github.nuke.oss.app.shared.dex.DexQuery, java.lang.reflect.Member>>(
            DownloadQueries.LPP_CONFIG_MODULE_ID_GET_ID to getId,
            DownloadQueries.SHARE_PANEL_FUNC_CONFIG to getFuncConfig,
            DownloadQueries.SHARE_PANEL_LINE_FIELD to lineField,
            DownloadQueries.SHARE_PANEL_BTN_KEY_FIELD to keyField,
            DownloadQueries.STORY25_OTHER_WHITE_LIST to getOtherWhiteList,
        )
        if (includeOptional) {
            entries += DownloadQueries.STORY25_SELF_WHITE_LIST to getSelfWhiteList
            entries += DownloadQueries.STORY25_SELF_OUT_OF_TTL_BLACK_LIST to getSelfOutOfTtlBlackList
        }
        return UnfilterStoryDownload(resolverOf(*entries.toTypedArray()), loader)
    }

    @Test fun `appends download line to immutable func config without duplicating existing download`() {
        enable(feature())
        val existingBtn = FakeSharePanelBtn().apply { a = "report" }
        val existingLine = FakeSharePanelLine().apply { a = listOf(existingBtn) }
        val immutableLines = listOf(existingLine)
        val result = backend.call(getFuncConfig, FakeSharePanelFuncConfig(immutableLines)) as List<*>
        assertEquals(2, result.size)
        val addedLine = result[1] as FakeSharePanelLine
        assertEquals(listOf("download"), addedLine.a?.map { it.a })

        // Already having "download" returns the original list instance untouched.
        val withDownloadBtn = FakeSharePanelBtn().apply { a = "download" }
        val withDownloadLine = FakeSharePanelLine().apply { a = listOf(withDownloadBtn) }
        val already = listOf(withDownloadLine)
        assertSame(already, backend.call(getFuncConfig, FakeSharePanelFuncConfig(already)))

        // Null config stays null.
        assertNull(backend.call(getFuncConfig, FakeSharePanelFuncConfig(null)))
    }

    @Test fun `unfilters other and self allowlists and removes download from out-of-ttl blocklist`() {
        enable(feature())
        val config = FakeStory25SharePanelConfig(
            otherWhiteList = listOf("report", "dislike"),
            selfWhiteList = listOf("delete", "permission"),
            selfOutOfTtlBlackList = listOf("download", "share_to_story"),
        )
        assertEquals(listOf("report", "dislike", "download"), backend.call(getOtherWhiteList, config))
        assertEquals(listOf("delete", "permission", "download"), backend.call(getSelfWhiteList, config))
        assertEquals(listOf("share_to_story"), backend.call(getSelfOutOfTtlBlackList, config))

        // Null or empty allowlists stay untouched so host default fallback behavior is preserved.
        val emptyConfig = FakeStory25SharePanelConfig(emptyList(), null, listOf("reedit"))
        assertEquals(emptyList<String>(), backend.call(getOtherWhiteList, emptyConfig))
        assertNull(backend.call(getSelfWhiteList, emptyConfig))
        assertEquals(listOf("reedit"), backend.call(getSelfOutOfTtlBlackList, emptyConfig))
    }

    @Test fun `resolves download id even when enum constant names are obfuscated`() {
        assertEquals("download", UnfilterStoryDownload.resolveDownloadId(getId))
        assertEquals(
            "download",
            UnfilterStoryDownload.resolveDownloadId(method(ObfuscatedModuleId::class.java, "id")),
        )
    }

    @Test fun `optional self and out-of-ttl queries do not lock the feature on older hosts`() {
        val partial = feature(includeOptional = false)
        assertFalse(partial.unusable(listOf(DownloadQueries.STORY25_SELF_WHITE_LIST, DownloadQueries.STORY25_SELF_OUT_OF_TTL_BLACK_LIST)))
        assertTrue(partial.unusable(listOf(DownloadQueries.STORY25_OTHER_WHITE_LIST)))
        enable(partial)
        val config = FakeStory25SharePanelConfig(listOf("report"), listOf("delete"), listOf("download"))
        assertEquals(listOf("report", "download"), backend.call(getOtherWhiteList, config))
        assertEquals(listOf("delete"), backend.call(getSelfWhiteList, config))
    }
}
