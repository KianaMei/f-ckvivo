package dev.ganvivo.powerinsight.ui.components

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.annotation.RequiresApi
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.tanh

data class LiquidDockItem(
    val label: String,
    val icon: ImageVector
)

/**
 * 参照 LiquidTab / Apple iOS 26 光学管线独立实现的真液态玻璃底部悬浮栏：
 * 1. 外壳光学链：28dp 实景出血采样 → Vibrancy(1.38x 饱和度) → 4dp 清透微模糊 → 24dp/-24dp 球面半月板折射
 *    → 轻薄通透玻璃底色（绝不糊成厚奶白）→ 双方向菲涅耳高光边 + 亮色 0.45dp 精细物理暗轮廓线；
 * 2. 选中指示器水滴（LiquidTab 核心技巧）：
 *    - 静息态：克制通透的内嵌柔和胶囊；
 *    - 按压/拖拽/切 Tab 态：在固定基尺寸（slotWidth × 54dp）内以 **0dp 零模糊 + 100% 透明无雾 + 10dp/-26dp 强球面折射
 *      + depthEffect=1.0 + 四角 7 波段彩虹棱镜色散** 完成光学透镜渲染，再整体 `graphicsLayer` 放大至 1.38× 破框悬出，
 *      彻底消除内部底座横线断层，呈现纯水晶水珠放大折射图标与文字的果味质感；
 * 3. 五路弹簧耦合交互：支持点按瞬切 + 按住底栏任意位置横向拖拽滑选 + 速度耦合果冻拉伸回弹 + 左右橡皮筋阻尼 + 外框微随动 + 逐格震动。
 */
@Composable
fun LiquidGlassFloatingDock(
    items: List<LiquidDockItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    backdropLayer: GraphicsLayer,
    backdropOrigin: Offset,
    isDark: Boolean,
    modifier: Modifier = Modifier
) {
    val count = items.size.coerceAtLeast(1)
    val density = LocalDensity.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    val currentSelected by rememberUpdatedState(selectedIndex)
    val currentOnSelect by rememberUpdatedState(onSelect)

    val posAnim = remember { Animatable(selectedIndex.toFloat()) }
    val pressAnim = remember { Animatable(0f) }       // 0 = 静息胶囊, 1 = 晶体破框光学水滴
    val velocityAnim = remember { Animatable(0f) }    // 速度耦合果冻形变（欠阻尼回弹）
    val panelDriftAnim = remember { Animatable(0f) }  // 外框微幅物理随动

    var isFingerDragging by remember { mutableStateOf(false) }
    var activeSlot by remember { mutableIntStateOf(selectedIndex) }
    var hostOrigin by remember { mutableStateOf(Offset.Zero) }

    // 记录完整的底座玻璃 + 图标文字，供顶层水滴透镜零误差采样
    val dockVisualLayer = rememberGraphicsLayer()

    LaunchedEffect(selectedIndex) {
        activeSlot = selectedIndex
        if (!isFingerDragging) {
            val target = selectedIndex.toFloat()
            val dist = target - posAnim.value
            if (abs(dist) > 0.02f) {
                // 参照 LiquidTab 的临界阻尼高速弹簧（stiffness=1050, damping=1.0）：
                // 只在滑行瞬间瞬时鼓起水滴，逼近目标（<=0.15格，约 80~110ms）立刻回落，绝不拖泥带水停在放大态
                val moveJob = launch {
                    posAnim.animateTo(
                        target,
                        spring(dampingRatio = 1.0f, stiffness = 1080f)
                    )
                }
                val popJob = launch {
                    pressAnim.animateTo(
                        0.76f,
                        spring(dampingRatio = 1.0f, stiffness = 1200f)
                    )
                }
                launch {
                    velocityAnim.animateTo(
                        (dist.coerceIn(-2.2f, 2.2f) * 0.42f),
                        spring(dampingRatio = 0.65f, stiffness = 620f)
                    )
                }
                launch {
                    panelDriftAnim.animateTo(
                        sign(dist) * 0.45f,
                        spring(dampingRatio = 0.75f, stiffness = 520f)
                    )
                }

                // 逐帧检测到达阈值（与 LiquidTab releaseWhenSettled 一致），最长不超过 130ms 即刻回缩
                val startNs = System.nanoTime()
                while (!isFingerDragging) {
                    withFrameNanos { }
                    val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                    if (abs(posAnim.value - target) <= 0.15f || elapsedMs >= 130L) {
                        break
                    }
                }
                popJob.cancel()
                if (!isFingerDragging) {
                    launch {
                        pressAnim.animateTo(0f, spring(dampingRatio = 1.0f, stiffness = 1050f))
                    }
                    launch {
                        velocityAnim.animateTo(0f, spring(dampingRatio = 0.65f, stiffness = 520f))
                    }
                    launch {
                        panelDriftAnim.animateTo(0f, spring(dampingRatio = 0.80f, stiffness = 540f))
                    }
                }
                moveJob.join()
            } else {
                posAnim.snapTo(target)
                if (pressAnim.value > 0.01f) {
                    pressAnim.animateTo(0f, spring(dampingRatio = 1.0f, stiffness = 1100f))
                }
            }
        }
    }

    val dockBreathScale by animateFloatAsState(
        targetValue = if (isFingerDragging) 1.020f else 1.0f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 620f),
        label = "dock_breath"
    )

    val dockHeightDp = 62.dp
    val hostHeightDp = 90.dp // 上下各 14dp 破框空间，让 1.42x 放大后的晶体水滴不被任何边界裁切
    val dockShape = RoundedCornerShape(31.dp)

    val activeTint = MaterialTheme.colorScheme.primary
    val inactiveTint = if (isDark) {
        Color.White.copy(alpha = 0.82f)
    } else {
        Color(0xFF1C2026).copy(alpha = 0.78f)
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = 500.dp)
            .height(hostHeightDp)
            .graphicsLayer {
                scaleX = dockBreathScale
                scaleY = dockBreathScale
                translationX = panelDriftAnim.value * 3.5.dp.toPx()
                clip = false
            }
            .onGloballyPositioned { coords ->
                hostOrigin = coords.positionInRoot()
            }
            .pointerInput(count) {
                val padPx = 4.dp.toPx()
                val innerW = (size.width - padPx * 2f).coerceAtLeast(1f)
                val slotW = innerW / count
                val touchSlop = viewConfiguration.touchSlop

                fun xToSlot(x: Float): Float {
                    val raw = ((x - padPx) / slotW) - 0.5f
                    val maxIdx = (count - 1).toFloat()
                    return when {
                        raw < 0f -> -0.26f * tanh((-raw * 2.4f).toDouble()).toFloat()
                        raw > maxIdx -> maxIdx + 0.26f * tanh(((raw - maxIdx) * 2.4f).toDouble()).toFloat()
                        else -> raw
                    }
                }

                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val downX = down.position.x
                    val downSlot = xToSlot(downX).roundToInt().coerceIn(0, count - 1)
                    var dragged = false
                    var lastX = downX
                    var lastNs = System.nanoTime()
                    var lastHapticSlot = currentSelected
                    val pressedActiveSlot = downSlot == currentSelected

                    // 只有按在当前选中槽位上准备拖滑时才在按下瞬间鼓起水滴；点击其他 Tab 保持干脆利落
                    if (pressedActiveSlot) {
                        isFingerDragging = true
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        scope.launch {
                            pressAnim.animateTo(1f, spring(dampingRatio = 1.0f, stiffness = 1050f))
                        }
                    }

                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            val finalSlot = if (dragged) {
                                posAnim.value.roundToInt().coerceIn(0, count - 1)
                            } else {
                                downSlot
                            }
                            isFingerDragging = false
                            activeSlot = finalSlot
                            if (finalSlot != currentSelected) {
                                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                currentOnSelect(finalSlot)
                            } else {
                                // 松手即刻回落，零人为延迟
                                scope.launch {
                                    launch {
                                        posAnim.animateTo(
                                            finalSlot.toFloat(),
                                            spring(dampingRatio = 1.0f, stiffness = 1080f)
                                        )
                                    }
                                    launch {
                                        pressAnim.animateTo(0f, spring(dampingRatio = 1.0f, stiffness = 1050f))
                                    }
                                    launch {
                                        velocityAnim.animateTo(0f, spring(dampingRatio = 0.65f, stiffness = 520f))
                                    }
                                    launch {
                                        panelDriftAnim.animateTo(0f, spring(dampingRatio = 0.80f, stiffness = 540f))
                                    }
                                }
                            }
                            break
                        }

                        val curX = change.position.x
                        if (!dragged && abs(curX - downX) > touchSlop) {
                            dragged = true
                            if (!isFingerDragging) {
                                isFingerDragging = true
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                scope.launch {
                                    pressAnim.animateTo(1f, spring(dampingRatio = 1.0f, stiffness = 1050f))
                                }
                            }
                        }
                        if (dragged) {
                            change.consume()
                            val nowNs = System.nanoTime()
                            val dtSec = ((nowNs - lastNs) / 1_000_000_000f).coerceAtLeast(0.004f)
                            val slotSpeed = ((curX - lastX) / slotW) / dtSec
                            lastX = curX
                            lastNs = nowNs

                            val contSlot = xToSlot(curX)
                            val nearest = contSlot.roundToInt().coerceIn(0, count - 1)
                            activeSlot = nearest
                            if (nearest != lastHapticSlot) {
                                lastHapticSlot = nearest
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                if (nearest != currentSelected) {
                                    currentOnSelect(nearest)
                                }
                            }
                            val driftNorm = ((curX - size.width * 0.5f) / (size.width * 0.5f)).coerceIn(-1f, 1f)
                            scope.launch {
                                posAnim.snapTo(contSlot)
                                velocityAnim.animateTo(
                                    (slotSpeed * 0.055f).coerceIn(-1.2f, 1.2f),
                                    spring(dampingRatio = 0.58f, stiffness = 520f)
                                )
                                panelDriftAnim.animateTo(
                                    driftNorm,
                                    spring(dampingRatio = 0.72f, stiffness = 460f)
                                )
                            }
                        }
                    }
                }
            }
    ) {
        val totalWidthDp = maxWidth
        val innerPad = 4.dp
        val slotWidthDp = (totalWidthDp - innerPad * 2) / count
        val dockTopOffsetDp = (hostHeightDp - dockHeightDp) / 2f
        val dockTopOffsetPx = with(density) { dockTopOffsetDp.toPx() }
        val pressProgress = pressAnim.value.coerceIn(0f, 1.25f)
        val vel = velocityAnim.value

        // ===== 层 1：外框清透液态玻璃 + 静息胶囊 + 全部图标文字（整体录进 dockVisualLayer） =====
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithContent {
                    dockVisualLayer.record {
                        this@drawWithContent.drawContent()
                    }
                    drawLayer(dockVisualLayer)
                }
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .width(totalWidthDp)
                    .height(dockHeightDp)
                    .shadow(
                        elevation = if (isDark) 20.dp else 12.dp,
                        shape = dockShape,
                        ambientColor = Color.Black.copy(alpha = if (isDark) 0.55f else 0.14f),
                        spotColor = Color.Black.copy(alpha = if (isDark) 0.45f else 0.12f)
                    )
                    .clip(dockShape)
            ) {
                // LiquidTab 精确管线：28dp 实景出血 → Vibrancy(1.38x) → 4dp 清透模糊 → 24dp/-24dp 强球面边缘折射
                PaddedOuterLiquidGlass(
                    dockWidth = totalWidthDp,
                    dockHeight = dockHeightDp,
                    cornerRadius = 31.dp,
                    backdropLayer = backdropLayer,
                    dockOffsetInBackdrop = Offset(
                        hostOrigin.x - backdropOrigin.x,
                        hostOrigin.y + dockTopOffsetPx - backdropOrigin.y
                    ),
                    isDark = isDark
                )

                // 轻薄通透玻璃底色 + 顶部微弱玻璃光泽（保留清透水感而非奶白遮罩）
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(
                            Brush.verticalGradient(
                                colors = if (isDark) {
                                    listOf(
                                        Color(0xFF1D232E).copy(alpha = 0.34f),
                                        Color(0xFF12161E).copy(alpha = 0.26f),
                                        Color(0xFF181D27).copy(alpha = 0.30f)
                                    )
                                } else {
                                    listOf(
                                        Color.White.copy(alpha = 0.30f),
                                        Color.White.copy(alpha = 0.16f),
                                        Color.White.copy(alpha = 0.22f)
                                    )
                                }
                            )
                        )
                )

                // LiquidTab 风格双方向菲涅耳高光边 + 亮色 0.45dp 极细物理暗轮廓线
                GlassSpecularRimOverlay(
                    cornerRadius = 31.dp,
                    isDark = isDark,
                    highlightAlpha = 0.92f,
                    modifier = Modifier.matchParentSize()
                )

                // 静息态内嵌柔和胶囊（pressProgress → 1 时迅速淡出，由顶层晶体光学水滴无缝接管）
                val restingAlpha = (1f - pressProgress * 1.25f).coerceIn(0f, 1f)
                if (restingAlpha > 0.01f) {
                    val restX = with(density) {
                        (innerPad + slotWidthDp * posAnim.value).toPx()
                    }.coerceIn(
                        with(density) { innerPad.toPx() },
                        with(density) { (totalWidthDp - innerPad - slotWidthDp).toPx() }.coerceAtLeast(0f)
                    )
                    val restShape = RoundedCornerShape(27.dp)
                    Box(
                        modifier = Modifier
                            .offset { IntOffset(restX.roundToInt(), 0) }
                            .align(Alignment.CenterStart)
                            .width(slotWidthDp)
                            .height(dockHeightDp - 8.dp)
                            .graphicsLayer { alpha = restingAlpha }
                            .clip(restShape)
                            .background(
                                if (isDark) Color.White.copy(alpha = 0.14f)
                                else Color.Black.copy(alpha = 0.06f)
                            )
                            .border(
                                width = 0.65.dp,
                                color = if (isDark) Color.White.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.68f),
                                shape = restShape
                            )
                    )
                }

                // 5 枚大间距 Tab 图标与文字
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = innerPad),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    items.forEachIndexed { idx, item ->
                        val selected = idx == activeSlot
                        val tint by animateColorAsState(
                            targetValue = if (selected) activeTint else inactiveTint,
                            label = "dock_tint_$idx"
                        )
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = item.icon,
                                contentDescription = item.label,
                                tint = tint,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = item.label,
                                color = tint,
                                fontSize = 10.5.sp,
                                lineHeight = 12.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Clip
                            )
                        }
                    }
                }
            }
        }

        // ===== 层 2（LiquidTab 灵魂核心）：基尺寸光学渲染 → 整体 graphicsLayer 放大破框的纯水晶透镜水滴 =====
        if (pressProgress > 0.015f) {
            val baseW = slotWidthDp
            val baseH = dockHeightDp - 8.dp // 54.dp，严格落在底座内部采样，避免采到底座上下硬边缘产生内部裂纹！
            val baseRadius = baseH / 2f
            val baseShape = RoundedCornerShape(baseRadius)

            // 先定位到固定 54dp 基胶囊几何位置
            val centerX = innerPad + slotWidthDp * (posAnim.value + 0.5f)
            val baseLeftDp = (centerX - baseW / 2f).coerceIn(innerPad, (totalWidthDp - innerPad - baseW).coerceAtLeast(innerPad))
            val baseTopDp = (hostHeightDp - baseH) / 2f
            val baseLeftPx = with(density) { baseLeftDp.toPx() }
            val baseTopPx = with(density) { baseTopDp.toPx() }

            // 宽槽位（展开内屏）收敛横向放大倍率，保持垂直透镜光学与比例协调
            val velClamp = (vel * 0.22f).coerceIn(-0.18f, 0.18f)
            val growX = if (slotWidthDp > 84.dp) 0.20f else 0.26f
            val growY = 0.34f
            val targetScaleX = (1f + growX * pressProgress) / (1f - abs(velClamp) * 0.65f)
            val targetScaleY = (1f + growY * pressProgress) * (1f - abs(velClamp) * 0.24f)

            Box(
                modifier = Modifier
                    .offset { IntOffset(baseLeftPx.roundToInt(), baseTopPx.roundToInt()) }
                    .width(baseW)
                    .height(baseH)
                    .graphicsLayer {
                        scaleX = targetScaleX
                        scaleY = targetScaleY
                        alpha = pressProgress.coerceIn(0f, 1f)
                        clip = false
                    }
                    .shadow(
                        elevation = (14.dp * pressProgress).coerceAtLeast(2.dp),
                        shape = baseShape,
                        ambientColor = Color.Black.copy(alpha = if (isDark) 0.55f else 0.20f),
                        spotColor = Color.Black.copy(alpha = if (isDark) 0.45f else 0.16f)
                    )
                    .clip(baseShape)
            ) {
                // 0dp 零模糊 + 10dp/-26dp 强折射 + depthEffect=1.0 + 四角 7 波段彩虹棱镜色散（100% 无雾纯水滴！）
                PaddedDispersionLens(
                    lensWidth = baseW,
                    lensHeight = baseH,
                    cornerRadius = baseRadius,
                    sourceLayer = dockVisualLayer,
                    lensOffsetInSource = Offset(baseLeftPx, baseTopPx),
                    refractionStrength = pressProgress.coerceIn(0.25f, 1.15f)
                )

                // 纯净高光轮廓（不盖任何奶白遮罩，保持纯水晶质感）
                GlassSpecularRimOverlay(
                    cornerRadius = baseRadius,
                    isDark = isDark,
                    highlightAlpha = pressProgress.coerceIn(0f, 1f),
                    modifier = Modifier.matchParentSize()
                )
            }
        }
    }
}

/**
 * 外壳液态玻璃层：28dp 实景出血 → Vibrancy(1.38x) → 4dp 清透微模糊 → 24dp/-24dp 球面半月板折射。
 */
@Composable
private fun PaddedOuterLiquidGlass(
    dockWidth: Dp,
    dockHeight: Dp,
    cornerRadius: Dp,
    backdropLayer: GraphicsLayer,
    dockOffsetInBackdrop: Offset,
    isDark: Boolean
) {
    val bleed = 28.dp
    val density = LocalDensity.current
    val wPx = with(density) { dockWidth.toPx() }
    val hPx = with(density) { dockHeight.toPx() }
    val rPx = with(density) { cornerRadius.toPx() }
    val bleedPx = with(density) { bleed.toPx() }
    val blurPx = with(density) { 4.dp.toPx() }
    val refractHeightPx = with(density) { 24.dp.toPx() }
    val refractAmountPx = with(density) { -24.dp.toPx() }

    val shader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { RuntimeShader(LIQUID_REFRACTION_AGSL) }.getOrNull()
        } else null
    }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Box(
                modifier = Modifier
                    .requiredSize(dockWidth + bleed * 2, dockHeight + bleed * 2)
                    .graphicsLayer {
                        if (wPx > 4f && hPx > 4f) {
                            renderEffect = buildOuterLiquidEffectApi33(
                                shader = shader,
                                widthPx = wPx,
                                heightPx = hPx,
                                offsetPx = -bleedPx,
                                radiusPx = rPx,
                                blurPx = blurPx,
                                refractHeightPx = refractHeightPx,
                                refractAmountPx = refractAmountPx
                            )?.asComposeRenderEffect()
                        }
                    }
                    .drawBehind {
                        translate(
                            left = -dockOffsetInBackdrop.x + bleedPx,
                            top = -dockOffsetInBackdrop.y + bleedPx
                        ) {
                            drawLayer(backdropLayer)
                        }
                    }
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(if (isDark) Color(0xCC161B22) else Color(0xDDF4F6F9))
            )
        }
    }
}

/**
 * 选中水滴的纯水晶 7 波段彩虹色散光学透镜（0dp 零模糊、无雾纯透、10dp/-26dp 强曲面折射 + 四角色散）。
 */
@Composable
private fun PaddedDispersionLens(
    lensWidth: Dp,
    lensHeight: Dp,
    cornerRadius: Dp,
    sourceLayer: GraphicsLayer,
    lensOffsetInSource: Offset,
    refractionStrength: Float
) {
    val bleed = 18.dp
    val density = LocalDensity.current
    val wPx = with(density) { lensWidth.toPx() }
    val hPx = with(density) { lensHeight.toPx() }
    val rPx = with(density) { cornerRadius.toPx() }
    val bleedPx = with(density) { bleed.toPx() }
    val refractHeightPx = with(density) { 10.dp.toPx() }
    val refractAmountPx = with(density) { -26.dp.toPx() } * refractionStrength

    val shader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { RuntimeShader(LIQUID_DISPERSION_LENS_AGSL) }.getOrNull()
        } else null
    }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Box(
                modifier = Modifier
                    .requiredSize(lensWidth + bleed * 2, lensHeight + bleed * 2)
                    .graphicsLayer {
                        if (wPx > 4f && hPx > 4f) {
                            renderEffect = buildDispersionLensEffectApi33(
                                shader = shader,
                                widthPx = wPx,
                                heightPx = hPx,
                                offsetPx = -bleedPx,
                                radiusPx = rPx,
                                refractHeightPx = refractHeightPx,
                                refractAmountPx = refractAmountPx,
                                depthEffect = 1.0f,
                                chromaticAberration = 0.55f
                            )?.asComposeRenderEffect()
                        }
                    }
                    .drawBehind {
                        translate(
                            left = -lensOffsetInSource.x + bleedPx,
                            top = -lensOffsetInSource.y + bleedPx
                        ) {
                            drawLayer(sourceLayer)
                        }
                    }
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.White.copy(alpha = 0.16f))
            )
        }
    }
}

/**
 * LiquidTab 风格双光菲涅耳镜面高光边 + 亮色模式 0.45dp 精细物理暗轮廓线。
 */
@Composable
private fun GlassSpecularRimOverlay(
    cornerRadius: Dp,
    isDark: Boolean,
    highlightAlpha: Float,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val r = cornerRadius.toPx().coerceAtMost(minOf(size.width, size.height) * 0.5f)
        val strokePx = 1.25.dp.toPx()
        val inset = strokePx * 0.5f
        val rectSize = Size((size.width - strokePx).coerceAtLeast(1f), (size.height - strokePx).coerceAtLeast(1f))

        // 主双方向镜面高光（左上 45° 主光 + 右下反光）
        val rimBrush = Brush.linearGradient(
            colors = if (isDark) {
                listOf(
                    Color.White.copy(alpha = 0.56f * highlightAlpha),
                    Color.White.copy(alpha = 0.10f * highlightAlpha),
                    Color.White.copy(alpha = 0.04f * highlightAlpha),
                    Color.White.copy(alpha = 0.36f * highlightAlpha)
                )
            } else {
                listOf(
                    Color.White.copy(alpha = 0.96f * highlightAlpha),
                    Color.White.copy(alpha = 0.28f * highlightAlpha),
                    Color.White.copy(alpha = 0.14f * highlightAlpha),
                    Color.White.copy(alpha = 0.78f * highlightAlpha)
                )
            },
            start = Offset(0f, 0f),
            end = Offset(size.width, size.height)
        )
        drawRoundRect(
            brush = rimBrush,
            topLeft = Offset(inset, inset),
            size = rectSize,
            cornerRadius = CornerRadius(r, r),
            style = Stroke(width = strokePx)
        )

        // 亮色模式极细外轮廓暗线（让清透玻璃在浅灰/白底卡片上拥有锐利的物理边界感）
        if (!isDark) {
            val hairlinePx = 0.48.dp.toPx()
            drawRoundRect(
                color = Color.Black.copy(alpha = 0.16f * highlightAlpha),
                topLeft = Offset(hairlinePx * 0.5f, hairlinePx * 0.5f),
                size = Size((size.width - hairlinePx).coerceAtLeast(1f), (size.height - hairlinePx).coerceAtLeast(1f)),
                cornerRadius = CornerRadius(r, r),
                style = Stroke(width = hairlinePx)
            )
        }
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun buildOuterLiquidEffectApi33(
    shader: RuntimeShader?,
    widthPx: Float,
    heightPx: Float,
    offsetPx: Float,
    radiusPx: Float,
    blurPx: Float,
    refractHeightPx: Float,
    refractAmountPx: Float
): AndroidRenderEffect? {
    val satMatrix = ColorMatrix().apply { setSaturation(1.45f) }
    val vibrancy = AndroidRenderEffect.createColorFilterEffect(ColorMatrixColorFilter(satMatrix))
    val blur = AndroidRenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP)
    val baseChain = AndroidRenderEffect.createChainEffect(blur, vibrancy)
    if (shader == null) return baseChain
    return runCatching {
        shader.setFloatUniform("size", widthPx, heightPx)
        shader.setFloatUniform("offset", offsetPx, offsetPx)
        shader.setFloatUniform("radius", radiusPx)
        shader.setFloatUniform("refractionHeight", refractHeightPx)
        shader.setFloatUniform("refractionAmount", refractAmountPx)
        val lens = AndroidRenderEffect.createRuntimeShaderEffect(shader, "content")
        AndroidRenderEffect.createChainEffect(lens, baseChain)
    }.getOrElse { baseChain }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun buildDispersionLensEffectApi33(
    shader: RuntimeShader?,
    widthPx: Float,
    heightPx: Float,
    offsetPx: Float,
    radiusPx: Float,
    refractHeightPx: Float,
    refractAmountPx: Float,
    depthEffect: Float,
    chromaticAberration: Float
): AndroidRenderEffect? {
    if (shader == null) return null
    return runCatching {
        shader.setFloatUniform("size", widthPx, heightPx)
        shader.setFloatUniform("offset", offsetPx, offsetPx)
        shader.setFloatUniform("radius", radiusPx)
        shader.setFloatUniform("refractionHeight", refractHeightPx)
        shader.setFloatUniform("refractionAmount", refractAmountPx)
        shader.setFloatUniform("depthEffect", depthEffect)
        shader.setFloatUniform("chromaticAberration", chromaticAberration)
        AndroidRenderEffect.createRuntimeShaderEffect(shader, "content")
    }.getOrNull()
}

// 外壳液态玻璃球面半月板折射（纯清透折射，不加雾白，由上层控制极轻通透底色）
private const val LIQUID_REFRACTION_AGSL = """
uniform shader content;
uniform float2 size;
uniform float2 offset;
uniform float radius;
uniform float refractionHeight;
uniform float refractionAmount;

float sdCapsule(float2 p, float2 halfSize, float r) {
    float2 q = abs(p) - (halfSize - float2(r));
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}

float2 safeSign(float2 v) {
    return float2(v.x < 0.0 ? -1.0 : 1.0, v.y < 0.0 ? -1.0 : 1.0);
}

float2 gradCapsule(float2 p, float2 halfSize, float r) {
    float2 q = abs(p) - (halfSize - float2(r));
    if (q.x >= 0.0 || q.y >= 0.0) {
        float2 clamped = max(q, float2(0.0001));
        return safeSign(p) * normalize(clamped);
    }
    float gx = step(q.y, q.x);
    return safeSign(p) * float2(gx, 1.0 - gx);
}

float meniscus(float x) {
    float t = clamp(x, 0.0, 0.996);
    return 1.0 - sqrt(1.0 - t * t);
}

half4 main(float2 coord) {
    float2 halfSize = max(size * 0.5, float2(1.0));
    float2 centered = (coord + offset) - halfSize;
    float r = min(radius, min(halfSize.x, halfSize.y));
    float sd = sdCapsule(centered, halfSize, r);
    float h = max(refractionHeight, 1.0);
    if (-sd >= h) return content.eval(coord);

    sd = min(sd, 0.0);
    float d = meniscus(1.0 + sd / h) * refractionAmount;
    float gradR = min(r * 1.45, min(halfSize.x, halfSize.y));
    float2 radialDir = normalize(centered + float2(0.0001, 0.0001));
    float2 rawG = gradCapsule(centered, halfSize, gradR) + 0.22 * radialDir;
    float2 g = length(rawG) > 0.0001 ? normalize(rawG) : radialDir;
    return content.eval(coord + d * g);
}
"""

// 选中水滴的 7 波段彩虹棱镜色散光学透镜（四角出现苹果级彩虹色散，直边保持锐利清晰）
private const val LIQUID_DISPERSION_LENS_AGSL = """
uniform shader content;
uniform float2 size;
uniform float2 offset;
uniform float radius;
uniform float refractionHeight;
uniform float refractionAmount;
uniform float depthEffect;
uniform float chromaticAberration;

float sdCapsule(float2 p, float2 halfSize, float r) {
    float2 q = abs(p) - (halfSize - float2(r));
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}

float2 safeSign(float2 v) {
    return float2(v.x < 0.0 ? -1.0 : 1.0, v.y < 0.0 ? -1.0 : 1.0);
}

float2 gradCapsule(float2 p, float2 halfSize, float r) {
    float2 q = abs(p) - (halfSize - float2(r));
    if (q.x >= 0.0 || q.y >= 0.0) {
        float2 clamped = max(q, float2(0.0001));
        return safeSign(p) * normalize(clamped);
    }
    float gx = step(q.y, q.x);
    return safeSign(p) * float2(gx, 1.0 - gx);
}

float meniscus(float x) {
    float t = clamp(x, 0.0, 0.996);
    return 1.0 - sqrt(1.0 - t * t);
}

half4 main(float2 coord) {
    float2 halfSize = max(size * 0.5, float2(1.0));
    float2 centered = (coord + offset) - halfSize;
    float r = min(radius, min(halfSize.x, halfSize.y));
    float sd = sdCapsule(centered, halfSize, r);
    float h = max(refractionHeight, 1.0);
    if (-sd >= h) return content.eval(coord);

    sd = min(sd, 0.0);
    float d = meniscus(1.0 + sd / h) * refractionAmount;
    float gradR = min(r * 1.45, min(halfSize.x, halfSize.y));
    float2 radialDir = normalize(centered + float2(0.0001, 0.0001));
    float2 rawG = gradCapsule(centered, halfSize, gradR) + depthEffect * radialDir;
    float2 g = length(rawG) > 0.0001 ? normalize(rawG) : radialDir;

    float2 refracted = coord + d * g;
    float cornerFactor = chromaticAberration * ((centered.x * centered.y) / (halfSize.x * halfSize.y));
    float2 disp = d * g * cornerFactor;

    half4 acc = half4(0.0);
    half4 cRed = content.eval(refracted + disp);
    acc.r += cRed.r / 3.5; acc.a += cRed.a / 7.0;

    half4 cOrange = content.eval(refracted + disp * (2.0 / 3.0));
    acc.r += cOrange.r / 3.5; acc.g += cOrange.g / 7.0; acc.a += cOrange.a / 7.0;

    half4 cYellow = content.eval(refracted + disp * (1.0 / 3.0));
    acc.r += cYellow.r / 3.5; acc.g += cYellow.g / 3.5; acc.a += cYellow.a / 7.0;

    half4 cGreen = content.eval(refracted);
    acc.g += cGreen.g / 3.5; acc.a += cGreen.a / 7.0;

    half4 cCyan = content.eval(refracted - disp * (1.0 / 3.0));
    acc.g += cCyan.g / 3.5; acc.b += cCyan.b / 3.0; acc.a += cCyan.a / 7.0;

    half4 cBlue = content.eval(refracted - disp * (2.0 / 3.0));
    acc.b += cBlue.b / 3.0; acc.a += cBlue.a / 7.0;

    half4 cViolet = content.eval(refracted - disp);
    acc.r += cViolet.r / 7.0; acc.b += cViolet.b / 3.0; acc.a += cViolet.a / 7.0;

    return acc;
}
"""
