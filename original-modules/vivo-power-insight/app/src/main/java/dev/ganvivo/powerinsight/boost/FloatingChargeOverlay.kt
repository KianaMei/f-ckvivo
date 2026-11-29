package dev.ganvivo.powerinsight.boost

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 轻量纯原生 View 悬浮按钮 + 可展开迷你控制卡（零 Compose-in-Service 生命周期负担，完美适配折叠屏展开/折叠）。
 *
 * 交互设计：
 * - 平时折叠为紧凑胶囊悬浮球：实时显示「状态灯 + 功率 + 电池温度」，支持任意拖拽并贴边吸附。
 * - 单击：就近展开/收起迷你控制面板（显示实时协议/VBUS/IBUS/三路真实温度/当前限流 Voter，以及三档模式一键切换）。
 * - 长按悬浮球（600ms）：一键急停恢复原厂策略并触觉反馈。
 */
class FloatingChargeOverlay(
    private val context: Context,
    private val onSelectMode: (BoostMode) -> Unit,
    private val onEmergencyRestore: () -> Unit,
    private val onStopAndClose: () -> Unit,
    private val onOpenApp: () -> Unit
) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var pillView: LinearLayout? = null
    private var pillParams: WindowManager.LayoutParams? = null
    private var pillBg: GradientDrawable? = null
    private var dotView: View? = null
    private var dotBg: GradientDrawable? = null
    private var pillText: TextView? = null

    private var panelView: LinearLayout? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var panelExpanded = false

    // Panel dynamic views
    private var tvPanelBadge: TextView? = null
    private var tvPanelPower: TextView? = null
    private var tvPanelTemps: TextView? = null
    private var tvPanelVoter: TextView? = null
    private var tvPanelReason: TextView? = null
    private var btnStock: TextView? = null
    private var btnConservative: TextView? = null
    private var btnPrecise: TextView? = null

    private var lastState: BoostRuntimeState = ChargeBoostController.state.value
    private var edgeAnimator: ValueAnimator? = null
    private var isRightEdge = true
    private var savedYRatio = 0.36f
    private var lastPanelHideElapsedMs = 0L

    fun show(): Boolean {
        if (pillView != null) return true
        val (yRatio, rightEdge) = ChargeBoostController.loadPillPosition(context)
        savedYRatio = yRatio
        isRightEdge = rightEdge

        val metrics = screenBounds()
        val pill = buildPillView()
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (rightEdge) (metrics.first - dp(126)).coerceAtLeast(dp(8)) else dp(8)
            y = (metrics.second * yRatio).roundToInt().coerceIn(dp(48), (metrics.second - dp(100)).coerceAtLeast(dp(64)))
        }

        return try {
            wm.addView(pill, lp)
            pillView = pill
            pillParams = lp
            render(lastState)
            true
        } catch (_: Throwable) {
            pillView = null
            pillParams = null
            false
        }
    }

    fun dismiss() {
        mainHandler.removeCallbacksAndMessages(null)
        edgeAnimator?.cancel()
        edgeAnimator = null
        hidePanel()
        pillView?.let { v ->
            runCatching { wm.removeViewImmediate(v) }
        }
        pillView = null
        pillParams = null
    }

    fun onDisplayConfigChanged() {
        val pv = pillView ?: return
        val lp = pillParams ?: return
        val (sw, sh) = screenBounds()
        val w = if (pv.width > 0) pv.width else dp(116)
        lp.x = if (isRightEdge) (sw - w - dp(8)).coerceAtLeast(dp(8)) else dp(8)
        lp.y = (sh * savedYRatio).roundToInt().coerceIn(dp(48), (sh - dp(96)).coerceAtLeast(dp(64)))
        runCatching { wm.updateViewLayout(pv, lp) }
        if (panelExpanded) {
            updatePanelPosition()
        }
    }

    fun render(state: BoostRuntimeState) {
        lastState = state
        val accent = accentColorFor(state)
        dotBg?.setColor(accent)
        pillBg?.setStroke(dp(1), Color.argb(170, Color.red(accent), Color.green(accent), Color.blue(accent)))

        val powerStr = state.displayPowerW?.let { String.format(Locale.US, "%.1fW", it) }
            ?: if (state.isCharging) "充电中" else "原厂"
        val tempStr = state.tbatC?.let { String.format(Locale.US, "%.1f℃", it) } ?: "--℃"
        val prefix = when {
            state.cooldownActive -> "🛡 "
            state.isActivelyBoosting -> "⚡ "
            else -> ""
        }
        pillText?.text = "$prefix$powerStr · $tempStr"

        if (!panelExpanded || panelView == null) return

        tvPanelBadge?.text = state.appliedDetail
        (tvPanelBadge?.background as? GradientDrawable)?.setColor(
            Color.argb(56, Color.red(accent), Color.green(accent), Color.blue(accent))
        )
        tvPanelBadge?.setTextColor(accent)

        val vbatS = state.vbatMv?.let { String.format(Locale.US, "%.2fV", it / 1000.0) } ?: "--V"
        val ibatS = state.ibatMa?.let { String.format(Locale.US, "%.2fA", it / 1000.0) } ?: "--A"
        val batW = state.batteryPowerW?.let { String.format(Locale.US, "%.1fW", it) } ?: "--W"
        val inW = state.inputPowerW?.let { String.format(Locale.US, "%.1fW", it) } ?: "--W"
        val vbusS = state.vbusMv?.let { String.format(Locale.US, "%.2fV", it / 1000.0) } ?: "--V"
        val ibusS = state.ibusMa?.let { String.format(Locale.US, "%.2fA", it / 1000.0) } ?: "--A"
        val pathTag = when {
            !state.isCharging -> "未充电"
            state.isWireless && state.isFlashCharge -> "无线闪充"
            state.isWireless -> "无线充"
            state.isFlashCharge -> "电荷泵闪充"
            (state.vbusMv ?: 0) >= 7500 -> "9V 降压充"
            else -> "5V 普通充"
        }
        val socTxt = state.socPct?.let { "$it%" } ?: "--%"
        tvPanelPower?.text = "$pathTag · 实充 $batW ($vbatS×$ibatS) · 输入 $inW ($vbusS×$ibusS) · $socTxt"

        val bT = state.tbatC?.let { String.format(Locale.US, "%.1f℃", it) } ?: "--"
        val rBoardT = state.realBoardTempC?.let { String.format(Locale.US, "%.1f℃", it) } ?: "--"
        val cT = state.chargerTempC?.let { String.format(Locale.US, "%.1f℃", it) } ?: "--"
        val uT = state.usbConnTempC?.let { String.format(Locale.US, "%.1f℃", it) } ?: "--"
        tvPanelTemps?.text = "电池 $bT · 主板(真) $rBoardT · IC $cT · 口 $uT"

        val normTxt = state.normalChgLimitMa?.let { "${it}mA" } ?: "--"
        val intelTxt = state.intellChgLimitMa?.let { "${it}mA" } ?: "--"
        val effTxt = (if (state.isFlashCharge) state.effectiveDchgMa else state.effectiveFccMa)?.let { "${it}mA" } ?: "--"
        val voterTxt = state.limitingVoter.ifBlank { "--" }
        tvPanelVoter?.text = "电芯阶梯 $normTxt · 亮屏表 $intelTxt · 生效 $effTxt ($voterTxt)"

        val remTxt = if (state.configuredMode != BoostMode.STOCK && state.sessionRemainingSec > 0) {
            " · 剩余 ${state.sessionRemainingSec / 60}m"
        } else ""
        tvPanelReason?.text = "${state.statusReason}$remTxt"

        val caps = state.capabilities
        val consAvail = !caps.checked || caps.supportsConservative
        val precAvail = !caps.checked || caps.supportsPreciseFlash || caps.supportsPreciseBuck9v
        btnConservative?.isEnabled = consAvail
        btnConservative?.alpha = if (consAvail) 1f else 0.38f
        btnPrecise?.isEnabled = precAvail
        btnPrecise?.alpha = if (precAvail) 1f else 0.38f

        styleModeButton(btnStock, state.configuredMode == BoostMode.STOCK, Color.parseColor("#90A4AE"))
        styleModeButton(btnConservative, state.configuredMode == BoostMode.CONSERVATIVE, Color.parseColor("#4CAF50"))
        styleModeButton(btnPrecise, state.configuredMode == BoostMode.PRECISE, Color.parseColor("#FFB300"))
    }

    private fun buildPillView(): LinearLayout {
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(20).toFloat()
            setColor(Color.argb(228, 22, 26, 32))
            setStroke(dp(1), Color.argb(140, 144, 164, 174))
        }
        pillBg = bg

        val dotDrawable = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#90A4AE"))
        }
        dotBg = dotDrawable

        val dot = View(context).apply {
            background = dotDrawable
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply {
                marginEnd = dp(6)
            }
        }
        dotView = dot

        val tv = TextView(context).apply {
            text = "原厂 · --℃"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
        }
        pillText = tv

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = bg
            elevation = dp(6).toFloat()
            setPadding(dp(10), dp(7), dp(12), dp(7))
            addView(dot)
            addView(tv)
        }

        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        var longPressFired = false
        val longPressRunnable = Runnable {
            if (!dragging) {
                longPressFired = true
                root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                onEmergencyRestore()
            }
        }

        root.setOnTouchListener { v, event ->
            val lp = pillParams ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    edgeAnimator?.cancel()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = lp.x
                    startY = lp.y
                    dragging = false
                    longPressFired = false
                    mainHandler.postDelayed(longPressRunnable, 600L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                        mainHandler.removeCallbacks(longPressRunnable)
                    }
                    if (dragging) {
                        val (sw, sh) = screenBounds()
                        val w = if (v.width > 0) v.width else dp(116)
                        val h = if (v.height > 0) v.height else dp(34)
                        lp.x = (startX + dx).roundToInt().coerceIn(dp(4), (sw - w - dp(4)).coerceAtLeast(dp(4)))
                        lp.y = (startY + dy).roundToInt().coerceIn(dp(32), (sh - h - dp(32)).coerceAtLeast(dp(32)))
                        runCatching { wm.updateViewLayout(v, lp) }
                        if (panelExpanded) updatePanelPosition()
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    if (dragging) {
                        snapPillToEdge(v, lp)
                    } else if (!longPressFired && event.actionMasked == MotionEvent.ACTION_UP) {
                        togglePanel()
                    }
                    true
                }
                else -> false
            }
        }

        return root
    }

    private fun snapPillToEdge(view: View, lp: WindowManager.LayoutParams) {
        val (sw, sh) = screenBounds()
        val w = if (view.width > 0) view.width else dp(116)
        val center = lp.x + w / 2
        val toRight = center >= sw / 2
        isRightEdge = toRight
        val targetX = if (toRight) (sw - w - dp(8)).coerceAtLeast(dp(8)) else dp(8)
        savedYRatio = (lp.y.toFloat() / sh.coerceAtLeast(1)).coerceIn(0.08f, 0.85f)
        ChargeBoostController.savePillPosition(context, savedYRatio, toRight)

        val fromX = lp.x
        edgeAnimator?.cancel()
        edgeAnimator = ValueAnimator.ofInt(fromX, targetX).apply {
            duration = 200L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                if (pillView == null) return@addUpdateListener
                lp.x = anim.animatedValue as Int
                runCatching { wm.updateViewLayout(view, lp) }
                if (panelExpanded) updatePanelPosition()
            }
            start()
        }
    }

    private fun togglePanel() {
        if (panelExpanded) {
            hidePanel()
        } else if (SystemClock.elapsedRealtime() - lastPanelHideElapsedMs > 260L) {
            showPanel()
        }
    }

    private fun showPanel() {
        if (panelView != null) return
        val panel = buildPanelView()
        val lp = WindowManager.LayoutParams(
            dp(292),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }

        placePanelNearPill(lp)
        try {
            wm.addView(panel, lp)
            panelView = panel
            panelParams = lp
            panelExpanded = true
            render(lastState)
        } catch (_: Throwable) {
            panelView = null
            panelParams = null
            panelExpanded = false
        }
    }

    private fun hidePanel() {
        if (panelExpanded) {
            lastPanelHideElapsedMs = SystemClock.elapsedRealtime()
        }
        panelView?.let { v ->
            runCatching { wm.removeViewImmediate(v) }
        }
        panelView = null
        panelParams = null
        panelExpanded = false
    }

    private fun updatePanelPosition() {
        val pv = panelView ?: return
        val lp = panelParams ?: return
        placePanelNearPill(lp)
        runCatching { wm.updateViewLayout(pv, lp) }
    }

    private fun placePanelNearPill(lp: WindowManager.LayoutParams) {
        val (sw, sh) = screenBounds()
        val pLp = pillParams
        val panelW = dp(292)
        val estPanelH = dp(238)
        val pillX = pLp?.x ?: dp(16)
        val pillY = pLp?.y ?: dp(160)
        val pillH = pillView?.height?.takeIf { it > 0 } ?: dp(34)

        lp.x = if (isRightEdge) {
            (sw - panelW - dp(10)).coerceAtLeast(dp(8))
        } else {
            pillX.coerceIn(dp(8), (sw - panelW - dp(8)).coerceAtLeast(dp(8)))
        }

        val belowY = pillY + pillH + dp(8)
        val aboveY = pillY - estPanelH - dp(8)
        lp.y = if (belowY + estPanelH < sh - dp(24)) {
            belowY
        } else {
            aboveY.coerceAtLeast(dp(36))
        }
    }

    private fun buildPanelView(): LinearLayout {
        val cardBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(18).toFloat()
            setColor(Color.argb(242, 20, 24, 30))
            setStroke(dp(1), Color.argb(95, 255, 255, 255))
        }

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg
            elevation = dp(10).toFloat()
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                    hidePanel()
                    true
                } else {
                    false
                }
            }
        }

        // Header row
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleTv = TextView(context).apply {
            text = "亮屏充电控温"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
        }
        val badgeBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(10).toFloat()
            setColor(Color.argb(56, 144, 164, 174))
        }
        val badgeTv = TextView(context).apply {
            text = "原厂运行"
            setTextColor(Color.parseColor("#B0BEC5"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.DEFAULT_BOLD
            background = badgeBg
            setPadding(dp(7), dp(2), dp(7), dp(2))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8) }
        }
        tvPanelBadge = badgeTv

        val spacer = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }
        val closeTv = TextView(context).apply {
            text = "收起"
            setTextColor(Color.parseColor("#90CAF9"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(8), dp(4), dp(4), dp(4))
            setOnClickListener { hidePanel() }
        }
        header.addView(titleTv)
        header.addView(badgeTv)
        header.addView(spacer)
        header.addView(closeTv)
        root.addView(header)

        // Telemetry lines
        tvPanelPower = makeInfoLine(12f, Color.parseColor("#E3F2FD"), topMarginDp = 8)
        tvPanelTemps = makeInfoLine(11.5f, Color.parseColor("#CFD8DC"), topMarginDp = 4)
        tvPanelVoter = makeInfoLine(11f, Color.parseColor("#B0BEC5"), topMarginDp = 3)
        tvPanelReason = makeInfoLine(11f, Color.parseColor("#FFE082"), topMarginDp = 4)
        root.addView(tvPanelPower)
        root.addView(tvPanelTemps)
        root.addView(tvPanelVoter)
        root.addView(tvPanelReason)

        // Mode buttons row
        val modeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        btnStock = makeModeBtn("原厂", marginEndDp = 6) { onSelectMode(BoostMode.STOCK) }
        btnConservative = makeModeBtn("温和(推荐)", marginEndDp = 6) { onSelectMode(BoostMode.CONSERVATIVE) }
        btnPrecise = makeModeBtn("精准+9V", marginEndDp = 0) { onSelectMode(BoostMode.PRECISE) }
        modeRow.addView(btnStock)
        modeRow.addView(btnConservative)
        modeRow.addView(btnPrecise)
        root.addView(modeRow)

        // Action row
        val actionRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        val restoreBtn = makeActionBtn("立即恢复原厂", Color.parseColor("#EF5350"), marginEndDp = 6) {
            onEmergencyRestore()
        }
        val appBtn = makeActionBtn("设置", Color.parseColor("#64B5F6"), marginEndDp = 6) {
            hidePanel()
            onOpenApp()
        }
        val closeBtn = makeActionBtn("停止关闭", Color.parseColor("#B0BEC5"), marginEndDp = 0) {
            onStopAndClose()
        }
        actionRow.addView(restoreBtn)
        actionRow.addView(appBtn)
        actionRow.addView(closeBtn)
        root.addView(actionRow)

        val hintTv = TextView(context).apply {
            text = "提示：长按悬浮球可随时急停恢复原厂；息屏/拔线/超温自动归零"
            setTextColor(Color.parseColor("#78909C"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        }
        root.addView(hintTv)

        return root
    }

    private fun makeInfoLine(sp: Float, color: Int, topMarginDp: Int): TextView = TextView(context).apply {
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        maxLines = 2
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(topMarginDp) }
    }

    private fun makeModeBtn(label: String, marginEndDp: Int, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(6), dp(8), dp(6), dp(8))
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            if (marginEndDp > 0) marginEnd = dp(marginEndDp)
        }
        setOnClickListener {
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            onClick()
        }
    }

    private fun makeActionBtn(label: String, tint: Int, marginEndDp: Int, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        setTextColor(tint)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(6), dp(7), dp(6), dp(7))
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(10).toFloat()
            setColor(Color.argb(34, Color.red(tint), Color.green(tint), Color.blue(tint)))
            setStroke(dp(1), Color.argb(90, Color.red(tint), Color.green(tint), Color.blue(tint)))
        }
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            if (marginEndDp > 0) marginEnd = dp(marginEndDp)
        }
        setOnClickListener {
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            onClick()
        }
    }

    private fun styleModeButton(btn: TextView?, selected: Boolean, accent: Int) {
        btn ?: return
        btn.setTextColor(if (selected) Color.BLACK else Color.parseColor("#ECEFF1"))
        btn.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(10).toFloat()
            if (selected) {
                setColor(accent)
            } else {
                setColor(Color.argb(36, 255, 255, 255))
                setStroke(dp(1), Color.argb(55, 255, 255, 255))
            }
        }
    }

    private fun accentColorFor(st: BoostRuntimeState): Int = when {
        st.cooldownActive || st.buckDroopLocked -> Color.parseColor("#FF7043")
        st.activeAction == ActiveOverrideAction.BOARD_TEMP_BIAS -> Color.parseColor("#66BB6A")
        st.activeAction == ActiveOverrideAction.FCHG_FCC_OVERRIDE -> Color.parseColor("#FFB300")
        st.activeAction == ActiveOverrideAction.BUCK_9V_LOCK -> Color.parseColor("#29B6F6")
        st.isCharging -> Color.parseColor("#81D4FA")
        else -> Color.parseColor("#90A4AE")
    }

    private fun screenBounds(): Pair<Int, Int> {
        return try {
            val b = wm.currentWindowMetrics.bounds
            b.width() to b.height()
        } catch (_: Throwable) {
            val dm = context.resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
    }

    private fun dp(v: Int): Int = (v * density).roundToInt()
}
