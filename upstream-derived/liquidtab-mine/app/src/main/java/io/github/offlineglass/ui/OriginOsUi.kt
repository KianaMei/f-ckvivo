package io.github.offlineglass.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.targets.OriginOsSystemTargets
import io.github.offlineglass.targets.TargetSpec
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.WindowDropdownPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

/** One-tap optical presets for OriginOS 7 native Liquid Glass (SystemUI & Launcher2). */
internal enum class OriginOsOpticalPreset(
    val label: String,
    val tint: Float,
    val blur: Float,
    val sat: Float,
    val alpha: Float,
    val refr: Float,
    val refrRange: Float,
    val light: Float,
    val lightWidth: Float,
    val dispersion: Float,
) {
    STOCK("原厂默认", 1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 0.0f),
    CLEAR_LIQUID("通透液态", 0.55f, 0.25f, 1.25f, 1.0f, 1.45f, 1.20f, 1.25f, 1.0f, 0.25f),
    CRYSTAL("强折射水晶", 0.35f, 0.05f, 1.35f, 1.0f, 2.00f, 1.45f, 1.50f, 1.15f, 0.65f),
    ICE_FROST("冰透微磨砂", 0.70f, 0.75f, 1.15f, 1.0f, 1.25f, 1.00f, 1.15f, 1.0f, 0.15f),
    ;

    fun applyTo(config: GlassConfig): GlassConfig = config.copy(
        originGlassTint = tint,
        originGlassBlur = blur,
        originGlassSat = sat,
        originGlassAlpha = alpha,
        originGlassRefraction = refr,
        originGlassRefractionRange = refrRange,
        originGlassLight = light,
        originGlassLightWidth = lightWidth,
        originGlassDispersion = dispersion,
    )
}

private val islandStyleKeys = listOf("strong", "dark_strong", "medium", "folder")
private val islandStyleLabels = listOf(
    "强玻璃（亮底自动熏黑）",
    "全天候深色玻璃（411）",
    "中等玻璃（亮底自动熏黑）",
    "桌面文件夹同款",
)
private val islandFpsValues = listOf(0, 60, 90, 120, 144)
private val islandFpsLabels = listOf("跟随屏幕刷新率", "60 Hz", "90 Hz", "120 Hz", "144 Hz")

private fun pct(value: Float): String = "${(value * 100f).roundToInt()}%"

internal fun originOsTargetSummary(target: TargetSpec): String? = when (target.key) {
    OriginOsSystemTargets.KEY_SYSTEMUI -> "${target.packageName} · 通知中心与控制中心液态玻璃"
    OriginOsSystemTargets.KEY_ISLAND -> "${target.packageName} · 原生液态玻璃胶囊与亮底文字保护"
    OriginOsSystemTargets.KEY_LAUNCHER -> "${target.packageName} · Dock、文件夹与小组件液态玻璃"
    else -> null
}

@OptIn(ExperimentalLayoutApi::class)
internal fun LazyListScope.miuixOriginOsItems(
    target: TargetSpec,
    config: GlassConfig,
    actions: UiActions,
) {
    val pkg = target.packageName
    when (target.key) {
        OriginOsSystemTargets.KEY_SYSTEMUI -> {
            item {
                MiuixOriginPresetCard(config) { updated -> actions.setAppConfig(pkg, updated) }
            }
            item {
                ManagerStyleCard(Modifier.fillMaxWidth()) {
                    ManagerStyleSwitchPreference(
                        title = "排除音量条与浮窗菜单",
                        summary = "仅作用于状态栏、通知中心与控制中心，自动保护生物识别、分屏弹窗与工作台入口。",
                        checked = config.originExcludeOtherWindows,
                        onCheckedChange = { actions.setAppConfig(pkg, config.copy(originExcludeOtherWindows = it)) },
                    )
                    ManagerStyleSwitchPreference(
                        title = "通知中心液态玻璃时钟字形",
                        summary = "在通知中心时间与日期笔画内渲染原生液态玻璃折射与高光（实验性）。",
                        checked = config.originNcTextGlass,
                        onCheckedChange = { actions.setAppConfig(pkg, config.copy(originNcTextGlass = it)) },
                    )
                }
            }
            item {
                ManagerSliderGroup {
                    MiuixEffectSlider("模糊半径倍率", config.originGlassBlur * 100f, 0f..300f, pct(config.originGlassBlur)) {
                        actions.setAppConfig(pkg, config.copy(originGlassBlur = it / 100f))
                    }
                    MiuixEffectSlider("底色浓度倍率", config.originGlassTint * 100f, 0f..300f, pct(config.originGlassTint)) {
                        actions.setAppConfig(pkg, config.copy(originGlassTint = it / 100f))
                    }
                    MiuixEffectSlider("色彩饱和度倍率", config.originGlassSat * 100f, 0f..300f, pct(config.originGlassSat)) {
                        actions.setAppConfig(pkg, config.copy(originGlassSat = it / 100f))
                    }
                    MiuixEffectSlider("整体不透明度", config.originGlassAlpha * 100f, 0f..100f, pct(config.originGlassAlpha)) {
                        actions.setAppConfig(pkg, config.copy(originGlassAlpha = it / 100f))
                    }
                }
            }
            item {
                ManagerSliderGroup {
                    MiuixEffectSlider("折射强度倍率", config.originGlassRefraction * 100f, 0f..300f, pct(config.originGlassRefraction)) {
                        actions.setAppConfig(pkg, config.copy(originGlassRefraction = it / 100f))
                    }
                    MiuixEffectSlider("折射范围倍率", config.originGlassRefractionRange * 100f, 0f..300f, pct(config.originGlassRefractionRange)) {
                        actions.setAppConfig(pkg, config.copy(originGlassRefractionRange = it / 100f))
                    }
                    MiuixEffectSlider("边缘高光强度", config.originGlassLight * 100f, 0f..300f, pct(config.originGlassLight)) {
                        actions.setAppConfig(pkg, config.copy(originGlassLight = it / 100f))
                    }
                    MiuixEffectSlider("边缘高光宽度", config.originGlassLightWidth * 100f, 0f..300f, pct(config.originGlassLightWidth)) {
                        actions.setAppConfig(pkg, config.copy(originGlassLightWidth = it / 100f))
                    }
                    MiuixEffectSlider("硬件色散强度", config.originGlassDispersion * 100f, 0f..200f, pct(config.originGlassDispersion)) {
                        actions.setAppConfig(pkg, config.copy(originGlassDispersion = it / 100f))
                    }
                }
            }
            item {
                ManagerSliderGroup {
                    MiuixEffectSlider("控制中心底色倍率", config.originCcTint * 100f, 0f..300f, pct(config.originCcTint)) {
                        actions.setAppConfig(pkg, config.copy(originCcTint = it / 100f))
                    }
                    MiuixEffectSlider("控制中心模糊倍率", config.originCcBlur * 100f, 0f..300f, pct(config.originCcBlur)) {
                        actions.setAppConfig(pkg, config.copy(originCcBlur = it / 100f))
                    }
                    MiuixEffectSlider("下拉背景模糊倍率", config.originBgBlur * 100f, 0f..200f, pct(config.originBgBlur)) {
                        actions.setAppConfig(pkg, config.copy(originBgBlur = it / 100f))
                    }
                }
            }
            item {
                ManagerMiuixText(
                    "实时生效，无需重启系统界面。下拉背景模糊内置防崩溃下限（≥5%），不会触发 SystemUI 异常。",
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }

        OriginOsSystemTargets.KEY_ISLAND -> {
            val styleIdx = islandStyleKeys.indexOf(config.originIslandStyle).coerceAtLeast(0)
            val fpsIdx = islandFpsValues.indexOf(config.originIslandFps).coerceAtLeast(0)
            item {
                ManagerStyleCard(Modifier.fillMaxWidth()) {
                    WindowDropdownPreference(
                        modifier = Modifier.fillMaxWidth(),
                        title = managerText("原子岛液态玻璃样式"),
                        summary = managerText("调用 OriginOS 7 原生材质管线，支持强/中玻璃亮底自动熏黑、全天候深色玻璃（411）与桌面文件夹同款配方。"),
                        items = islandStyleLabels.map { managerText(it) },
                        selectedIndex = styleIdx,
                        onSelectedIndexChange = { idx ->
                            actions.setAppConfig(pkg, config.copy(originIslandStyle = islandStyleKeys.getOrElse(idx) { "strong" }))
                        },
                    )
                    WindowDropdownPreference(
                        modifier = Modifier.fillMaxWidth(),
                        title = managerText("材质采样刷新率"),
                        summary = managerText("同步胶囊动效与背景折射帧率，减少快速伸缩时的撕裂感。"),
                        items = islandFpsLabels.map { managerText(it) },
                        selectedIndex = fpsIdx,
                        onSelectedIndexChange = { idx ->
                            actions.setAppConfig(pkg, config.copy(originIslandFps = islandFpsValues.getOrElse(idx) { 0 }))
                        },
                    )
                    ManagerStyleSwitchPreference(
                        title = "亮底文字保护",
                        summary = "亮底用轻量底色和细文字暗影，保留折射和原生前景颜色。",
                        checked = config.originIslandContrastProtection,
                        onCheckedChange = { actions.setAppConfig(pkg, config.copy(originIslandContrastProtection = it)) },
                    )
                    ManagerStyleSwitchPreference(
                        title = "亮背景自动熏黑玻璃",
                        summary = "亮底下强、中玻璃切到 411，文件夹样式切到深色配方。",
                        checked = config.originIslandAutoInvert,
                        onCheckedChange = { actions.setAppConfig(pkg, config.copy(originIslandAutoInvert = it)) },
                    )
                }
            }
            item {
                ManagerSliderGroup {
                    MiuixEffectSlider("胶囊模糊半径", config.originIslandBlur * 100f, 0f..(io.github.offlineglass.hook.adapters.originos.OriginOsGlassMath.ISLAND_MAX_BLUR * 100f), "${(config.originIslandBlur * 100f).roundToInt()}%") {
                        actions.setAppConfig(pkg, config.copy(originIslandBlur = it / 100f))
                    }
                    MiuixEffectSlider(
                        title = "胶囊折射强度",
                        value = if (config.originIslandRefraction < 0f) 120f else config.originIslandRefraction,
                        range = 0f..300f,
                        valueText = if (config.originIslandRefraction < 0f) managerText("系统默认") else "${config.originIslandRefraction.roundToInt()} px",
                    ) {
                        actions.setAppConfig(pkg, config.copy(originIslandRefraction = it))
                    }
                    MiuixEffectSlider(
                        title = "胶囊折射范围",
                        value = if (config.originIslandRefractionRange < 0f) 32f else config.originIslandRefractionRange,
                        range = 0f..120f,
                        valueText = if (config.originIslandRefractionRange < 0f) managerText("系统默认") else "${config.originIslandRefractionRange.roundToInt()} px",
                    ) {
                        actions.setAppConfig(pkg, config.copy(originIslandRefractionRange = it))
                    }
                    MiuixEffectSlider("胶囊边缘高光", config.originIslandLight * 100f, 0f..100f, pct(config.originIslandLight)) {
                        actions.setAppConfig(pkg, config.copy(originIslandLight = it / 100f))
                    }
                }
            }
            item {
                TextButton(
                    text = "恢复原子岛默认光学参数",
                    onClick = {
                        actions.setAppConfig(
                            pkg,
                            config.copy(
                                originIslandStyle = "strong",
                                originIslandBlur = io.github.offlineglass.hook.adapters.originos.OriginOsGlassMath.ISLAND_DEFAULT_BLUR,
                                originIslandRefraction = -1f,
                                originIslandRefractionRange = -1f,
                                originIslandLight = 0.2f,
                                originIslandFps = 0,
                                originIslandAutoInvert = true,
                                originIslandContrastProtection = true,
                            ),
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            item {
                ManagerMiuixText(
                    "实时生效，无需重启系统界面。挖孔圆点状态自动保持黑色，音乐黑底与充电黑底自动清理。",
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }

        OriginOsSystemTargets.KEY_LAUNCHER -> {
            item {
                MiuixOriginPresetCard(config) { updated -> actions.setAppConfig(pkg, updated) }
            }
            item {
                ManagerStyleCard(Modifier.fillMaxWidth()) {
                    ManagerStyleSwitchPreference(
                        title = "Dock 栏液态玻璃调节",
                        summary = "作用于内外屏底栏背景（NinePatchInsideBlurView）。",
                        checked = config.originLauncherDockGlass,
                        onCheckedChange = { actions.setAppConfig(pkg, config.copy(originLauncherDockGlass = it)) },
                    )
                    ManagerStyleSwitchPreference(
                        title = "桌面文件夹液态玻璃调节",
                        summary = "作用于桌面大文件夹与图标文件夹（OriginFolderIconBlurView）。",
                        checked = config.originLauncherFolderGlass,
                        onCheckedChange = { actions.setAppConfig(pkg, config.copy(originLauncherFolderGlass = it)) },
                    )
                    ManagerStyleSwitchPreference(
                        title = "小组件与弹窗液态玻璃调节",
                        summary = "作用于桌面小组件、长按菜单背景与抽屉模糊视图。",
                        checked = config.originLauncherOtherGlass,
                        onCheckedChange = { actions.setAppConfig(pkg, config.copy(originLauncherOtherGlass = it)) },
                    )
                }
            }
            item {
                ManagerSliderGroup {
                    if (config.originLauncherOtherGlass) {
                        MiuixEffectSlider(
                            managerText("小组件暗底强度"), config.originLauncherWidgetShade * 100f,
                            0f..60f, valueSuffix = "%",
                        ) { actions.setAppConfig(pkg, config.copy(originLauncherWidgetShade = it / 100f)) }
                        ManagerMiuixText(
                            "适用于使用原生玻璃的桌面小组件，0% 关闭附加暗底。",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    MiuixEffectSlider("Dock 栏圆角倍率", config.originLauncherDockRadius * 100f, 50f..150f, pct(config.originLauncherDockRadius)) {
                        actions.setAppConfig(pkg, config.copy(originLauncherDockRadius = it / 100f))
                    }
                    MiuixEffectSlider("模糊半径倍率", config.originGlassBlur * 100f, 0f..300f, pct(config.originGlassBlur)) {
                        actions.setAppConfig(pkg, config.copy(originGlassBlur = it / 100f))
                    }
                    MiuixEffectSlider("底色浓度倍率", config.originGlassTint * 100f, 0f..300f, pct(config.originGlassTint)) {
                        actions.setAppConfig(pkg, config.copy(originGlassTint = it / 100f))
                    }
                    MiuixEffectSlider("色彩饱和度倍率", config.originGlassSat * 100f, 0f..300f, pct(config.originGlassSat)) {
                        actions.setAppConfig(pkg, config.copy(originGlassSat = it / 100f))
                    }
                    MiuixEffectSlider("整体不透明度", config.originGlassAlpha * 100f, 0f..100f, pct(config.originGlassAlpha)) {
                        actions.setAppConfig(pkg, config.copy(originGlassAlpha = it / 100f))
                    }
                }
            }
            item {
                ManagerSliderGroup {
                    MiuixEffectSlider("折射强度倍率", config.originGlassRefraction * 100f, 0f..300f, pct(config.originGlassRefraction)) {
                        actions.setAppConfig(pkg, config.copy(originGlassRefraction = it / 100f))
                    }
                    MiuixEffectSlider("折射范围倍率", config.originGlassRefractionRange * 100f, 0f..300f, pct(config.originGlassRefractionRange)) {
                        actions.setAppConfig(pkg, config.copy(originGlassRefractionRange = it / 100f))
                    }
                    MiuixEffectSlider("边缘高光强度", config.originGlassLight * 100f, 0f..300f, pct(config.originGlassLight)) {
                        actions.setAppConfig(pkg, config.copy(originGlassLight = it / 100f))
                    }
                    MiuixEffectSlider("边缘高光宽度", config.originGlassLightWidth * 100f, 0f..300f, pct(config.originGlassLightWidth)) {
                        actions.setAppConfig(pkg, config.copy(originGlassLightWidth = it / 100f))
                    }
                    MiuixEffectSlider("硬件色散强度", config.originGlassDispersion * 100f, 0f..200f, pct(config.originGlassDispersion)) {
                        actions.setAppConfig(pkg, config.copy(originGlassDispersion = it / 100f))
                    }
                }
            }
            item {
                ManagerMiuixText(
                    "直接挂接 OriginOS 7 底层硬件玻璃管线（含隐藏色散着色器），松手即时回放，无需重启桌面。",
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MiuixOriginPresetCard(config: GlassConfig, onApply: (GlassConfig) -> Unit) {
    ManagerStyleCard(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ManagerMiuixText(
                "一键液态玻璃预设",
                style = MiuixTheme.textStyles.body1,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OriginOsOpticalPreset.entries.forEach { preset ->
                    TextButton(
                        text = managerText(preset.label),
                        onClick = { onApply(preset.applyTo(config)) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
internal fun LazyListScope.materialOriginOsItems(
    target: TargetSpec,
    config: GlassConfig,
    actions: UiActions,
) {
    val pkg = target.packageName
    when (target.key) {
        OriginOsSystemTargets.KEY_SYSTEMUI -> {
            item { MaterialOriginPresetCard(config) { updated -> actions.setAppConfig(pkg, updated) } }
            item {
                Card(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge) {
                    MaterialSwitchRow(
                        "排除音量条与浮窗菜单",
                        "仅作用于状态栏、通知中心与控制中心，自动保护生物识别、分屏弹窗与工作台入口。",
                        config.originExcludeOtherWindows,
                    ) { actions.setAppConfig(pkg, config.copy(originExcludeOtherWindows = it)) }
                    MaterialSwitchRow(
                        "通知中心液态玻璃时钟字形",
                        "在通知中心时间与日期笔画内渲染原生液态玻璃折射与高光（实验性）。",
                        config.originNcTextGlass,
                    ) { actions.setAppConfig(pkg, config.copy(originNcTextGlass = it)) }
                }
            }
            item {
                Card(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge) {
                    Column(Modifier.padding(16.dp)) {
                        MaterialEffectSlider("模糊半径倍率", config.originGlassBlur * 100f, 0f..300f, pct(config.originGlassBlur)) {
                            actions.setAppConfig(pkg, config.copy(originGlassBlur = it / 100f))
                        }
                        MaterialEffectSlider("底色浓度倍率", config.originGlassTint * 100f, 0f..300f, pct(config.originGlassTint)) {
                            actions.setAppConfig(pkg, config.copy(originGlassTint = it / 100f))
                        }
                        MaterialEffectSlider("色彩饱和度倍率", config.originGlassSat * 100f, 0f..300f, pct(config.originGlassSat)) {
                            actions.setAppConfig(pkg, config.copy(originGlassSat = it / 100f))
                        }
                        MaterialEffectSlider("整体不透明度", config.originGlassAlpha * 100f, 0f..100f, pct(config.originGlassAlpha)) {
                            actions.setAppConfig(pkg, config.copy(originGlassAlpha = it / 100f))
                        }
                        MaterialEffectSlider("折射强度倍率", config.originGlassRefraction * 100f, 0f..300f, pct(config.originGlassRefraction)) {
                            actions.setAppConfig(pkg, config.copy(originGlassRefraction = it / 100f))
                        }
                        MaterialEffectSlider("折射范围倍率", config.originGlassRefractionRange * 100f, 0f..300f, pct(config.originGlassRefractionRange)) {
                            actions.setAppConfig(pkg, config.copy(originGlassRefractionRange = it / 100f))
                        }
                        MaterialEffectSlider("边缘高光强度", config.originGlassLight * 100f, 0f..300f, pct(config.originGlassLight)) {
                            actions.setAppConfig(pkg, config.copy(originGlassLight = it / 100f))
                        }
                        MaterialEffectSlider("边缘高光宽度", config.originGlassLightWidth * 100f, 0f..300f, pct(config.originGlassLightWidth)) {
                            actions.setAppConfig(pkg, config.copy(originGlassLightWidth = it / 100f))
                        }
                        MaterialEffectSlider("硬件色散强度", config.originGlassDispersion * 100f, 0f..200f, pct(config.originGlassDispersion)) {
                            actions.setAppConfig(pkg, config.copy(originGlassDispersion = it / 100f))
                        }
                        MaterialEffectSlider("控制中心底色倍率", config.originCcTint * 100f, 0f..300f, pct(config.originCcTint)) {
                            actions.setAppConfig(pkg, config.copy(originCcTint = it / 100f))
                        }
                        MaterialEffectSlider("控制中心模糊倍率", config.originCcBlur * 100f, 0f..300f, pct(config.originCcBlur)) {
                            actions.setAppConfig(pkg, config.copy(originCcBlur = it / 100f))
                        }
                        MaterialEffectSlider("下拉背景模糊倍率", config.originBgBlur * 100f, 0f..200f, pct(config.originBgBlur)) {
                            actions.setAppConfig(pkg, config.copy(originBgBlur = it / 100f))
                        }
                    }
                }
            }
            item {
                Text(
                    "实时生效，无需重启系统界面。下拉背景模糊内置防崩溃下限（≥5%），不会触发 SystemUI 异常。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }
        }

        OriginOsSystemTargets.KEY_ISLAND -> {
            item {
                Card(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("原子岛液态玻璃样式", style = MaterialTheme.typography.titleSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            islandStyleKeys.forEachIndexed { idx, key ->
                                FilterChip(
                                    selected = config.originIslandStyle == key,
                                    onClick = { actions.setAppConfig(pkg, config.copy(originIslandStyle = key)) },
                                    label = { Text(islandStyleLabels[idx]) },
                                )
                            }
                        }
                        Text("材质采样刷新率", style = MaterialTheme.typography.titleSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            islandFpsValues.forEachIndexed { idx, fps ->
                                FilterChip(
                                    selected = config.originIslandFps == fps,
                                    onClick = { actions.setAppConfig(pkg, config.copy(originIslandFps = fps)) },
                                    label = { Text(islandFpsLabels[idx]) },
                                )
                            }
                        }
                    }
                }
            }
            item {
                Card(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge) {
                    MaterialSwitchRow(
                        managerText("亮底文字保护"),
                        managerText("亮底用轻量底色和细文字暗影，保留折射和原生前景颜色。"),
                        config.originIslandContrastProtection,
                    ) { actions.setAppConfig(pkg, config.copy(originIslandContrastProtection = it)) }
                    MaterialSwitchRow(
                        managerText("亮背景自动熏黑玻璃"),
                        managerText("亮底下强、中玻璃切到 411，文件夹样式切到深色配方。"),
                        config.originIslandAutoInvert,
                    ) { actions.setAppConfig(pkg, config.copy(originIslandAutoInvert = it)) }
                }
            }
            item {
                Card(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge) {
                    Column(Modifier.padding(16.dp)) {
                        MaterialEffectSlider("胶囊模糊半径", config.originIslandBlur * 100f, 0f..(io.github.offlineglass.hook.adapters.originos.OriginOsGlassMath.ISLAND_MAX_BLUR * 100f), "${(config.originIslandBlur * 100f).roundToInt()}%") {
                            actions.setAppConfig(pkg, config.copy(originIslandBlur = it / 100f))
                        }
                        MaterialEffectSlider(
                            title = "胶囊折射强度",
                            value = if (config.originIslandRefraction < 0f) 120f else config.originIslandRefraction,
                            range = 0f..300f,
                            valueText = if (config.originIslandRefraction < 0f) managerText("系统默认") else "${config.originIslandRefraction.roundToInt()} px",
                        ) { actions.setAppConfig(pkg, config.copy(originIslandRefraction = it)) }
                        MaterialEffectSlider(
                            title = "胶囊折射范围",
                            value = if (config.originIslandRefractionRange < 0f) 32f else config.originIslandRefractionRange,
                            range = 0f..120f,
                            valueText = if (config.originIslandRefractionRange < 0f) managerText("系统默认") else "${config.originIslandRefractionRange.roundToInt()} px",
                        ) { actions.setAppConfig(pkg, config.copy(originIslandRefractionRange = it)) }
                        MaterialEffectSlider("胶囊边缘高光", config.originIslandLight * 100f, 0f..100f, pct(config.originIslandLight)) {
                            actions.setAppConfig(pkg, config.copy(originIslandLight = it / 100f))
                        }
                    }
                }
            }
            item {
                Text(
                    "实时生效，无需重启系统界面。挖孔圆点状态自动保持黑色，音乐黑底与充电黑底自动清理。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }
        }

        OriginOsSystemTargets.KEY_LAUNCHER -> {
            item { MaterialOriginPresetCard(config) { updated -> actions.setAppConfig(pkg, updated) } }
            item {
                Card(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge) {
                    MaterialSwitchRow(
                        "Dock 栏液态玻璃调节",
                        "作用于内外屏底栏背景（NinePatchInsideBlurView）。",
                        config.originLauncherDockGlass,
                    ) { actions.setAppConfig(pkg, config.copy(originLauncherDockGlass = it)) }
                    MaterialSwitchRow(
                        "桌面文件夹液态玻璃调节",
                        "作用于桌面大文件夹与图标文件夹（OriginFolderIconBlurView）。",
                        config.originLauncherFolderGlass,
                    ) { actions.setAppConfig(pkg, config.copy(originLauncherFolderGlass = it)) }
                    MaterialSwitchRow(
                        "小组件与弹窗液态玻璃调节",
                        "作用于桌面小组件、长按菜单背景与抽屉模糊视图。",
                        config.originLauncherOtherGlass,
                    ) { actions.setAppConfig(pkg, config.copy(originLauncherOtherGlass = it)) }
                }
            }
            item {
                Card(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge) {
                    Column(Modifier.padding(16.dp)) {
                        if (config.originLauncherOtherGlass) {
                            MaterialEffectSlider(
                                managerText("小组件暗底强度"), config.originLauncherWidgetShade * 100f,
                                0f..60f, valueSuffix = "%",
                            ) { actions.setAppConfig(pkg, config.copy(originLauncherWidgetShade = it / 100f)) }
                            Text(
                                managerText("适用于使用原生玻璃的桌面小组件，0% 关闭附加暗底。"),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        MaterialEffectSlider("Dock 栏圆角倍率", config.originLauncherDockRadius * 100f, 50f..150f, pct(config.originLauncherDockRadius)) {
                            actions.setAppConfig(pkg, config.copy(originLauncherDockRadius = it / 100f))
                        }
                        MaterialEffectSlider("模糊半径倍率", config.originGlassBlur * 100f, 0f..300f, pct(config.originGlassBlur)) {
                            actions.setAppConfig(pkg, config.copy(originGlassBlur = it / 100f))
                        }
                        MaterialEffectSlider("底色浓度倍率", config.originGlassTint * 100f, 0f..300f, pct(config.originGlassTint)) {
                            actions.setAppConfig(pkg, config.copy(originGlassTint = it / 100f))
                        }
                        MaterialEffectSlider("色彩饱和度倍率", config.originGlassSat * 100f, 0f..300f, pct(config.originGlassSat)) {
                            actions.setAppConfig(pkg, config.copy(originGlassSat = it / 100f))
                        }
                        MaterialEffectSlider("整体不透明度", config.originGlassAlpha * 100f, 0f..100f, pct(config.originGlassAlpha)) {
                            actions.setAppConfig(pkg, config.copy(originGlassAlpha = it / 100f))
                        }
                        MaterialEffectSlider("折射强度倍率", config.originGlassRefraction * 100f, 0f..300f, pct(config.originGlassRefraction)) {
                            actions.setAppConfig(pkg, config.copy(originGlassRefraction = it / 100f))
                        }
                        MaterialEffectSlider("折射范围倍率", config.originGlassRefractionRange * 100f, 0f..300f, pct(config.originGlassRefractionRange)) {
                            actions.setAppConfig(pkg, config.copy(originGlassRefractionRange = it / 100f))
                        }
                        MaterialEffectSlider("边缘高光强度", config.originGlassLight * 100f, 0f..300f, pct(config.originGlassLight)) {
                            actions.setAppConfig(pkg, config.copy(originGlassLight = it / 100f))
                        }
                        MaterialEffectSlider("边缘高光宽度", config.originGlassLightWidth * 100f, 0f..300f, pct(config.originGlassLightWidth)) {
                            actions.setAppConfig(pkg, config.copy(originGlassLightWidth = it / 100f))
                        }
                        MaterialEffectSlider("硬件色散强度", config.originGlassDispersion * 100f, 0f..200f, pct(config.originGlassDispersion)) {
                            actions.setAppConfig(pkg, config.copy(originGlassDispersion = it / 100f))
                        }
                    }
                }
            }
            item {
                Text(
                    "直接挂接 OriginOS 7 底层硬件玻璃管线（含隐藏色散着色器），松手即时回放，无需重启桌面。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MaterialOriginPresetCard(config: GlassConfig, onApply: (GlassConfig) -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("一键液态玻璃预设", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OriginOsOpticalPreset.entries.forEach { preset ->
                    FilterChip(
                        selected = false,
                        onClick = { onApply(preset.applyTo(config)) },
                        label = { Text(preset.label) },
                    )
                }
            }
        }
    }
}
