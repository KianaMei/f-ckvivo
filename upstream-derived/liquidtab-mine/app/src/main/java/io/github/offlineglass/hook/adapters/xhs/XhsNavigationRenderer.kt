package io.github.offlineglass.hook.adapters.xhs

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import io.github.offlineglass.hook.adapters.AdapterNavigationFrame
import io.github.offlineglass.hook.adapters.NavigationLabelLocalization
import io.github.offlineglass.hook.adapters.localizeNavigationLabel
import io.github.offlineglass.hook.navigation.EdgeNavigationCollapse
import io.github.offlineglass.hook.navigation.TextNavigationStyle

/** Immutable snapshot of a native Xiaohongshu tab badge read on the UI thread. */
internal data class XhsTabBadge(val text: String?, val dotOnly: Boolean)

/** Artwork state belongs to the optical pass, never to the current page index. */
internal class XhsNavigationRenderer {
    private val labelPaint = TextNavigationStyle.labelPaint()
    private val badgeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = BRAND_RED
    }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = Color.WHITE
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val actionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val rect = RectF()
    private val badgeRect = RectF()
    private var measuredDensity = 0f
    private var measuredEnglish = false
    private var measuredWidth = 0f

    fun compactLabelWidth(scaledDensity: Float, english: Boolean): Float {
        if (measuredDensity != scaledDensity || measuredEnglish != english) {
            val previousSize = labelPaint.textSize
            labelPaint.textSize = TextNavigationStyle.compactTextSize(scaledDensity)
            measuredWidth = (0..1).maxOf { index ->
                val label = LABELS[index]
                labelPaint.measureText(if (english) NavigationLabelLocalization.toEnglish("xhs", label) else label)
            }
            labelPaint.textSize = previousSize
            measuredDensity = scaledDensity
            measuredEnglish = english
        }
        return measuredWidth
    }

    fun draw(
        canvas: Canvas,
        frame: AdapterNavigationFrame,
        messageBadge: XhsTabBadge? = null,
        highlightSelected: Boolean = false,
    ): Unit = with(frame) {
        if (slotCount != 5 || width <= 0 || height <= 0) return
        val normal = if (darkGlass) Color.rgb(232, 230, 235) else Color.rgb(40, 40, 40)
        labelPaint.textSize = TextNavigationStyle.expandedTextSize(scaledDensity)
        val metrics = labelPaint.fontMetrics
        val mainCenterY = barLayout?.mainCenterY(height.toFloat()) ?: height / 2f
        val baseline = mainCenterY - (metrics.ascent + metrics.descent) / 2f
        val labelVisualTop = mainCenterY - (metrics.descent - metrics.ascent) * 0.36f
        barLayout?.let { layout ->
            // The shared host already draws this action's own glass and shadow.
            // Match the glass radius so the untinted face does not form a ring.
            if (!hideSelectedForOptics && layout.actionSize > 0f) {
                val cx = layout.actionLeft + layout.actionSize / 2f
                val cy = layout.actionCenterY(height.toFloat())
                val actionCanvas = canvas.save()
                val actionScale = layout.actionSize / height
                canvas.scale(actionScale, actionScale, cx, cy)
                if (layout.actionIndex == XhsSearch.INDEX) {
                    val d = density
                    actionPaint.style = Paint.Style.STROKE
                    actionPaint.strokeWidth = 2f * d
                    actionPaint.color = normal
                    canvas.drawCircle(cx - 1.5f * d, cy - 1.5f * d, 6f * d, actionPaint)
                    canvas.drawLine(cx + 3f * d, cy + 3f * d, cx + 7f * d, cy + 7f * d, actionPaint)
                } else {
                actionPaint.style = Paint.Style.FILL
                // White backdrops wash a low-alpha red into pastel pink. Keep
                // the same brand hue but increase coverage in light mode;
                // the remaining transparency still exposes the live optics.
                val tintAlpha = if (darkGlass) 70 else 190
                actionPaint.color = (BRAND_RED and 0x00FFFFFF) or (tintAlpha shl 24)
                canvas.drawCircle(cx, cy, height / 2f, actionPaint)
                drawPlus(canvas, cx, cy, 9f * density, density)
                }
                canvas.restoreToCount(actionCanvas)
            }
        }
        val collapse = barLayout?.collapseProgress ?: 0f
        val collapsingLayout = barLayout?.takeIf { collapse > 0f }
        val inset = 4f * density
        for ((visualIndex, index) in enabledIndices.withIndex()) {
            val isSelected = index == selectedIndex
            val opacity = if (isSelected) 1f else (1f - collapse * 2f).coerceAtLeast(0f)
            if (opacity <= 0f) continue
            val cx = if (isSelected && collapsingLayout != null) {
                EdgeNavigationCollapse.selectedCenter(
                    collapsingLayout, (visualIndex + .5f) / enabledIndices.size, inset,
                )
            } else inset + (visualIndex + .5f) * slotWidth
            val saved = canvas.save()
            val scale = TextNavigationStyle.labelScale(extraScale, collapse)
            canvas.scale(scale, scale, cx, mainCenterY)
            if (index == 2) {
                val half = 20f * density
                rect.set(cx - half, mainCenterY - half, cx + half, mainCenterY + half)
                actionPaint.style = Paint.Style.FILL
                actionPaint.color = BRAND_RED
                actionPaint.alpha = (255f * opacity).toInt()
                canvas.drawRoundRect(rect, 12f * density, 12f * density, actionPaint)
                drawPlus(canvas, cx, mainCenterY, 7f * density, density, opacity)
            } else {
                val label = localizeNavigationLabel(LABELS[index])
                labelPaint.color = XhsNavigationLogic.labelColor(
                    hideSelectedForOptics, highlightSelected || drawSelectedArtworkDirectly,
                    index, selectedIndex, accentColor, normal,
                )
                labelPaint.alpha = (255f * opacity).toInt()
                canvas.drawText(label, cx, baseline, labelPaint)
                if (index == MESSAGE_INDEX && messageBadge != null) {
                    drawMessageBadge(canvas, cx, slotWidth, height.toFloat(), label, labelVisualTop,
                        messageBadge, density, scaledDensity, opacity)
                }
            }
            canvas.restoreToCount(saved)
        }
    }
    private fun drawMessageBadge(
        canvas: Canvas,
        cx: Float,
        slotWidth: Float,
        barHeight: Float,
        label: String,
        labelVisualTop: Float,
        badge: XhsTabBadge,
        density: Float,
        scaledDensity: Float,
        opacity: Float = 1f,
    ) {
        val labelWidth = labelPaint.measureText(label)
        val badgeText = badge.text
        val dotOnly = badge.dotOnly || badgeText.isNullOrEmpty()
        val numberWidth = if (!dotOnly) {
            badgeTextPaint.textSize = 9.5f * scaledDensity
            badgeTextPaint.measureText(badgeText)
        } else 0f
        val bounds = XhsNavigationLogic.computeBadgeBounds(
            cx, slotWidth, barHeight, labelWidth, labelVisualTop, numberWidth, dotOnly, density,
        )
        badgeRect.set(bounds[0], bounds[1], bounds[2], bounds[3])
        val radius = badgeRect.height() / 2f
        val alpha = (255f * opacity).toInt().coerceIn(0, 255)
        badgeFillPaint.alpha = alpha
        canvas.drawRoundRect(badgeRect, radius, radius, badgeFillPaint)
        if (!dotOnly && badgeText != null) {
            badgeTextPaint.alpha = alpha
            val fm = badgeTextPaint.fontMetrics
            val textBaseline = badgeRect.centerY() - (fm.ascent + fm.descent) / 2f
            canvas.drawText(badgeText, badgeRect.centerX(), textBaseline, badgeTextPaint)
        }
    }

    private fun drawPlus(canvas: Canvas, x: Float, y: Float, half: Float, density: Float, opacity: Float = 1f) {
        actionPaint.style = Paint.Style.STROKE
        actionPaint.strokeWidth = 3.2f * density
        actionPaint.color = Color.WHITE
        actionPaint.alpha = (255f * opacity).toInt()
        canvas.drawLine(x - half, y, x + half, y, actionPaint)
        canvas.drawLine(x, y - half, x, y + half, actionPaint)
        actionPaint.style = Paint.Style.FILL
    }
    companion object {
        const val BRAND_RED = 0xFFFF2442.toInt()
        const val MESSAGE_INDEX = 3
        private val LABELS = arrayOf("首页", "市集", "", "消息", "我")
    }
}
