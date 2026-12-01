package io.github.nuke.oss.app.tiktok.feature.feed

import io.github.nuke.oss.app.shared.dex.DexQuery
import io.github.nuke.oss.app.shared.dex.DexResolver
import io.github.nuke.oss.app.shared.dex.UsesDexQueries
import io.github.nuke.oss.app.shared.dex.fields
import io.github.nuke.oss.app.shared.dex.methods
import io.github.nuke.oss.app.shared.registry.HookEntry
import io.github.nuke.oss.app.tiktok.feature.TikTokFeature
import io.github.nuke.oss.app.tiktok.feature.TikTokFeatureServices
import io.github.nuke.oss.app.tiktok.query.DownloadQueries
import io.github.nuke.oss.hook.api.CallOutcome
import io.github.nuke.oss.hook.api.HookCapability
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeFeature
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method

// Restores the host's native save-to-album entry on 24-hour story (in-today-publish / Story25) share and long-press
// panels: ensures the "download" button exists in SharePanelFuncConfig's button lines, includes it in Story25's
// other/self function allowlists, and strips it from the self out-of-TTL function blocklist.
@HookEntry
internal class UnfilterStoryDownload(
    private val resolver: DexResolver,
    private val hostClassLoader: ClassLoader,
) : RuntimeFeature, UsesDexQueries {
    override val id = ID
    override val dexQueries = REQUIRED_QUERIES + OPTIONAL_QUERIES
    override fun unusable(missing: List<DexQuery>) = REQUIRED_QUERIES.any { it in missing }

    override fun install(scope: FeatureScope) {
        val (getId, getFuncConfig, getOtherWhiteList) = resolver.methods(
            hostClassLoader,
            DownloadQueries.LPP_CONFIG_MODULE_ID_GET_ID,
            DownloadQueries.SHARE_PANEL_FUNC_CONFIG,
            DownloadQueries.STORY25_OTHER_WHITE_LIST,
        )
        val (lineField, keyField) = resolver.fields(
            hostClassLoader,
            DownloadQueries.SHARE_PANEL_LINE_FIELD,
            DownloadQueries.SHARE_PANEL_BTN_KEY_FIELD,
        )
        listOf(getId, getFuncConfig, getOtherWhiteList).forEach { it.isAccessible = true }
        listOf(lineField, keyField).forEach { it.isAccessible = true }

        val downloadId = resolveDownloadId(getId)
        val lineConstructor = lineField.declaringClass.getDeclaredConstructor().apply { isAccessible = true }
        val btnConstructor = keyField.declaringClass.getDeclaredConstructor().apply { isAccessible = true }

        scope.hooks.install(getFuncConfig, HookSpec(
            id = "SharePanelFuncConfig",
            requiredCapabilities = setOf(HookCapability.OUTCOME_REWRITE),
            after = { call ->
                val shareLines = (call.outcome as? CallOutcome.Returned)?.value as? List<*> ?: return@HookSpec
                val updated = ensureDownloadInFuncConfig(
                    shareLines, downloadId, lineField, keyField, lineConstructor, btnConstructor,
                )
                if (updated !== shareLines) call.returnValue(updated)
            },
        ))

        scope.hooks.install(getOtherWhiteList, HookSpec(
            id = "StoryOtherWhiteList",
            requiredCapabilities = setOf(HookCapability.OUTCOME_REWRITE),
            after = { call ->
                val whiteList = (call.outcome as? CallOutcome.Returned)?.value as? List<*> ?: return@HookSpec
                val updated = ensureInAllowlist(whiteList, downloadId)
                if (updated !== whiteList) call.returnValue(updated)
            },
        ))

        val getSelfWhiteList = runCatching {
            resolver.methods(hostClassLoader, DownloadQueries.STORY25_SELF_WHITE_LIST).single()
        }.getOrNull()
        if (getSelfWhiteList != null) {
            getSelfWhiteList.isAccessible = true
            scope.hooks.install(getSelfWhiteList, HookSpec(
                id = "StorySelfWhiteList",
                requiredCapabilities = setOf(HookCapability.OUTCOME_REWRITE),
                after = { call ->
                    val whiteList = (call.outcome as? CallOutcome.Returned)?.value as? List<*> ?: return@HookSpec
                    val updated = ensureInAllowlist(whiteList, downloadId)
                    if (updated !== whiteList) call.returnValue(updated)
                },
            ))
        }

        val getSelfOutOfTtlBlackList = runCatching {
            resolver.methods(hostClassLoader, DownloadQueries.STORY25_SELF_OUT_OF_TTL_BLACK_LIST).single()
        }.getOrNull()
        if (getSelfOutOfTtlBlackList != null) {
            getSelfOutOfTtlBlackList.isAccessible = true
            scope.hooks.install(getSelfOutOfTtlBlackList, HookSpec(
                id = "StorySelfOutOfTtlBlackList",
                requiredCapabilities = setOf(HookCapability.OUTCOME_REWRITE),
                after = { call ->
                    val blackList = (call.outcome as? CallOutcome.Returned)?.value as? List<*> ?: return@HookSpec
                    val updated = removeFromBlocklist(blackList, downloadId)
                    if (updated !== blackList) call.returnValue(updated)
                },
            ))
        }
    }

    companion object : TikTokFeature {
        const val ID = "UnfilterStoryDownload"
        internal const val FALLBACK_DOWNLOAD_ID = "download"
        private val REQUIRED_QUERIES = listOf(
            DownloadQueries.LPP_CONFIG_MODULE_ID_GET_ID,
            DownloadQueries.SHARE_PANEL_FUNC_CONFIG,
            DownloadQueries.SHARE_PANEL_LINE_FIELD,
            DownloadQueries.SHARE_PANEL_BTN_KEY_FIELD,
            DownloadQueries.STORY25_OTHER_WHITE_LIST,
        )
        private val OPTIONAL_QUERIES = listOf(
            DownloadQueries.STORY25_SELF_WHITE_LIST,
            DownloadQueries.STORY25_SELF_OUT_OF_TTL_BLACK_LIST,
        )

        override fun create(services: TikTokFeatureServices) = with(services) {
            listOf(UnfilterStoryDownload(resolver, hostClassLoader))
        }

        internal fun resolveDownloadId(getId: Method): String {
            val constants = getId.declaringClass.enumConstants ?: return FALLBACK_DOWNLOAD_ID
            val byName = constants.firstOrNull { (it as? Enum<*>)?.name == "DOWNLOAD" }
                ?.let { runCatching { getId.invoke(it) as? String }.getOrNull() }
                ?.takeIf(String::isNotBlank)
            if (byName != null) return byName
            val byValue = constants.asSequence()
                .mapNotNull { runCatching { getId.invoke(it) as? String }.getOrNull() }
                .firstOrNull { it == FALLBACK_DOWNLOAD_ID }
            return byValue ?: FALLBACK_DOWNLOAD_ID
        }

        internal fun ensureDownloadInFuncConfig(
            shareLines: List<*>,
            downloadId: String,
            lineField: Field,
            keyField: Field,
            lineConstructor: Constructor<*>,
            btnConstructor: Constructor<*>,
        ): List<*> {
            val alreadyPresent = shareLines.any { shareLine ->
                val buttons = shareLine?.let { runCatching { lineField.get(it) as? List<*> }.getOrNull() }
                buttons?.any { btn -> btn?.let { runCatching { keyField.get(it) }.getOrNull() } == downloadId } == true
            }
            if (alreadyPresent) return shareLines
            val downloadBtn = btnConstructor.newInstance().also { keyField.set(it, downloadId) }
            val downloadLine = lineConstructor.newInstance().also { lineField.set(it, listOf(downloadBtn)) }
            return ArrayList<Any?>(shareLines.size + 1).apply {
                addAll(shareLines)
                add(downloadLine)
            }
        }

        internal fun ensureInAllowlist(allowlist: List<*>, downloadId: String): List<*> {
            if (allowlist.isEmpty() || downloadId in allowlist) return allowlist
            return ArrayList<Any?>(allowlist.size + 1).apply {
                addAll(allowlist)
                add(downloadId)
            }
        }

        internal fun removeFromBlocklist(blocklist: List<*>, downloadId: String): List<*> {
            if (downloadId !in blocklist) return blocklist
            return blocklist.filterNot { it == downloadId }
        }
    }
}
