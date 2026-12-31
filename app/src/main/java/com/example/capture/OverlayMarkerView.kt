package com.example.capture

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Display
import android.view.View
import com.example.engine.BoosterTargetRecommendation
import com.example.engine.BoosterTargetType
import com.example.engine.EvaluationResult
import com.example.model.BoosterActionKind
import com.example.model.CellContent
import com.example.model.CellCoord
import com.example.model.MoveZone
import com.example.vision.NormalizedPipStrip
import com.example.vision.NormalizedRoi
import com.example.vision.RoiTrackingStatus
import com.example.vision.SampledCellInfo
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * Non-touchable tactical overlay marker drawn over the Match Masters board.
 * Uses double-stroke outlines (#0E1116 outer + #38BDF8/#FBBF24/#FB923C inner)
 * restricted to cell perimeters and shared cell borders so tile interiors stay
 * clean for both the player and live screen-capture sampling.
 */
class OverlayMarkerView(context: Context) : View(context) {

    private var state: LiveCaptureState = LiveCaptureState()
    private var config: LiveCaptureConfig = LiveCaptureConfig()

    private val darkStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0E1116")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val innerStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#38BDF8")
        style = Paint.Style.STROKE
        strokeWidth = 3f
        pathEffect = DashPathEffect(floatArrayOf(12f, 8f), 0f)
    }

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#9938BDF8")
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }

    private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#DD0E1116")
        style = Paint.Style.FILL
    }

    private val pillBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F1F5F9")
        textSize = 32f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private val arrowPath = Path()
    private val diamondPath = Path()
    private val cornerPath = Path()
    private val rectF = RectF()
    private val locOnScreen = IntArray(2)
    private var cachedFullW = 0f
    private var cachedFullH = 0f
    private val thinFramePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val boosterBandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val boosterDashEffect = DashPathEffect(floatArrayOf(12f, 8f), 0f)
    private val drawnPills = ArrayList<NormalizedRoi>(6)
    private var lastPushedExcludes: List<NormalizedRoi> = emptyList()

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density
    private fun sp(v: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    init {
        alpha = 0.68f
        dashPaint.strokeWidth = dp(1.5f)
        dashPaint.pathEffect = DashPathEffect(floatArrayOf(dp(6f), dp(4f)), 0f)
        gridPaint.strokeWidth = dp(1f)
        pillBorderPaint.strokeWidth = dp(1.5f)
        textPaint.textSize = sp(12f)
        thinFramePaint.strokeWidth = dp(1.5f)
    }

    private fun refreshDisplayBounds() {
        val dm = DisplayMetrics()
        val disp = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        @Suppress("DEPRECATION")
        disp?.getRealMetrics(dm)
        cachedFullW = dm.widthPixels.toFloat()
        cachedFullH = dm.heightPixels.toFloat()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        refreshDisplayBounds()
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        refreshDisplayBounds()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        pushExcludeRects(emptyList())
    }

    fun render(newState: LiveCaptureState, newConfig: LiveCaptureConfig) {
        val sameVisualState = newConfig == config &&
            newState.copy(markerExcludeRects = state.markerExcludeRects) == state
        state = newState
        config = newConfig
        alpha = newConfig.overlayMarkerAlpha.coerceIn(0.30f, 1.0f)
        if (!sameVisualState) {
            invalidate()
        }
    }

    private fun pushExcludeRects(next: List<NormalizedRoi>) {
        if (next == lastPushedExcludes) return
        val snapshot = if (next.isEmpty()) emptyList() else next.toList()
        lastPushedExcludes = snapshot
        post { LiveCaptureSessionBus.setMarkerExcludeRects(snapshot) }
    }

    private fun recordPillExclude(
        pillRect: RectF,
        offX: Float,
        offY: Float,
        fullW: Float,
        fullH: Float
    ) {
        if (fullW <= 1f || fullH <= 1f) return
        val pad = 0.004f
        val roi = NormalizedRoi(
            left = ((pillRect.left + offX) / fullW - pad).coerceIn(0f, 0.99f),
            top = ((pillRect.top + offY) / fullH - pad).coerceIn(0f, 0.99f),
            right = ((pillRect.right + offX) / fullW + pad).coerceIn(0.01f, 1f),
            bottom = ((pillRect.bottom + offY) / fullH + pad).coerceIn(0.01f, 1f)
        )
        if (roi.isValidExclude()) drawnPills.add(roi)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        drawnPills.clear()
        val viewW = width.toFloat()
        val viewH = height.toFloat()
        if (viewW <= 0f || viewH <= 0f) {
            pushExcludeRects(emptyList())
            return
        }

        // Strict hard-hide: peek toggle, non-game auto-hide, opponent turn, stabilizing, blocked, or L=0
        if (state.isMarkerHidden || state.isNonGameHidden ||
            state.status == CaptureStatus.OPPONENT_TURN ||
            state.status == CaptureStatus.STABILIZING ||
            state.status == CaptureStatus.BLOCKED_SECURE ||
            state.effectiveParams.movesRemaining == 0
        ) {
            pushExcludeRects(emptyList())
            return
        }

        // Align normalized 0..1 coordinates to cached FULL physical display (compensating cutout/status bar offset)
        if (cachedFullW <= 0f || cachedFullH <= 0f) {
            refreshDisplayBounds()
        }
        val fullW = if (cachedFullW > 0f) cachedFullW else viewW
        val fullH = if (cachedFullH > 0f) cachedFullH else viewH
        getLocationOnScreen(locOnScreen)
        val offX = locOnScreen[0].toFloat()
        val offY = locOnScreen[1].toFloat()

        val roi = state.roi.clamped()
        val roiL = roi.left * fullW - offX
        val roiT = roi.top * fullH - offY
        val roiR = roi.right * fullW - offX
        val roiB = roi.bottom * fullH - offY
        val cellW = (roiR - roiL) / config.cols.coerceAtLeast(1)
        val cellH = (roiB - roiT) / config.rows.coerceAtLeast(1)

        val moveZone = state.effectiveParams.moveZone(config.mode)
        val roiTrackColor = when (state.roiTrackingStatus) {
            RoiTrackingStatus.LOCKED -> Color.parseColor("#38BDF8")
            RoiTrackingStatus.SEARCHING,
            RoiTrackingStatus.TRACKING,
            RoiTrackingStatus.HOLDING -> Color.parseColor("#FBBF24")
            RoiTrackingStatus.MANUAL -> Color.parseColor("#CBD5E1")
        }

        // Always draw subtle thin ROI frame & corner ticks so user immediately sees LOCKED vs SEARCHING
        drawThinRoiFrame(canvas, roiL, roiT, roiR, roiB, roiTrackColor, dashed = state.roiTrackingStatus != RoiTrackingStatus.LOCKED && state.roiTrackingStatus != RoiTrackingStatus.MANUAL)

        // Optional calibration preview grid + pip markers
        if (config.showCalibrationOverlay) {
            drawCalibrationGrid(canvas, roiL, roiT, roiR, roiB, config.rows, config.cols)
            state.pipStrip?.let { drawPipOverlay(canvas, fullW, fullH, offX, offY, it) }
        }

        val accentHex = when {
            moveZone == MoveZone.LAST -> "#FB923C"
            state.primaryRecommendation?.isSpecialCombo == true -> "#FBBF24"
            moveZone == MoveZone.CRITICAL -> "#FBBF24"
            else -> "#38BDF8"
        }
        val accentColor = Color.parseColor(accentHex)

        // Draw LAST! corner warning ring around ROI
        if (moveZone == MoveZone.LAST) {
            drawCornerRing(canvas, roiL, roiT, roiR, roiB, accentColor)
        }

        // Hide move arrows & tactical badges when paused (unless frozen for correction), searching, or AutoLoop forbids overlay
        if ((state.status == CaptureStatus.PAUSED && !state.isBoardFrozenForCorrection) ||
            state.roiTrackingStatus == RoiTrackingStatus.SEARCHING ||
            (state.isServiceRunning && !state.autoLoopState.isOverlayAllowed)
        ) {
            pushExcludeRects(emptyList())
            return
        }

        val recEval = state.lastEvaluation as? EvaluationResult.Recommendations
        val deadEval = state.lastEvaluation as? EvaluationResult.DeadBoard
        val timingAdvice = recEval?.timingAdvice
        val perkAdvice = recEval?.perkAdvice ?: deadEval?.perkAdvice
        val boosterTarget = recEval?.boosterTarget ?: deadEval?.boosterTarget
        val perkUrgent = perkAdvice?.useBeforePrimarySwap == true

        // Draw emerald Booster target highlight (#34D399) behind swap arrow and Perk frame
        if (config.showBoosterTargetOverlay && boosterTarget != null) {
            drawBoosterTarget(
                canvas = canvas,
                viewW = viewW,
                viewH = viewH,
                fullW = fullW,
                fullH = fullH,
                offX = offX,
                offY = offY,
                roiL = roiL,
                roiT = roiT,
                roiR = roiR,
                roiB = roiB,
                cellW = cellW,
                cellH = cellH,
                target = boosterTarget,
                isPreview = boosterTarget.isPreviewOnly || perkUrgent
            )
        }

        // Draw targeted Perk cell highlights (#A78BFA inner + #0E1116 dark outer) when suggested
        val perkTargets = perkAdvice?.targetCells.orEmpty()
        if (perkTargets.isNotEmpty()) {
            drawPerkTargetCells(canvas, roiL, roiT, cellW, cellH, perkTargets)
        }

        // Draw subtle corner warning indicators on low-confidence/unknown cells (skipping primary swap pair)
        val best = state.primaryRecommendation
        val primaryCoords = if (best != null) setOf(best.swap.a, best.swap.b) else emptySet()
        if (state.lastAnalysisDetails.isNotEmpty()) {
            drawUncertainCells(canvas, roiL, roiT, cellW, cellH, state.lastAnalysisDetails, primaryCoords)
        }

        if (best != null) {
            val ax = roiL + (best.swap.a.col + 0.5f) * cellW
            val ay = roiT + (best.swap.a.row + 0.5f) * cellH
            val bx = roiL + (best.swap.b.col + 0.5f) * cellW
            val by = roiT + (best.swap.b.row + 0.5f) * cellH
            val baseR = min(cellW, cellH) * 0.30f

            // Edge-only perimeter highlights so cell interiors (< 0.85 radius) stay unobstructed
            drawSwapPerimeterFrame(
                canvas = canvas,
                roiL = roiL,
                roiT = roiT,
                cellW = cellW,
                cellH = cellH,
                coord = best.swap.a,
                accentColor = accentColor,
                emphasized = best.isSpecialCombo
            )
            drawSwapPerimeterFrame(
                canvas = canvas,
                roiL = roiL,
                roiT = roiT,
                cellW = cellW,
                cellH = cellH,
                coord = best.swap.b,
                accentColor = accentColor,
                emphasized = true
            )

            // Boundary-only swap directional connector / combo diamond straddling the shared edge
            val dx = bx - ax
            val dy = by - ay
            val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(1f)
            val ux = dx / dist
            val uy = dy / dist
            val mx = (ax + bx) * 0.5f
            val my = (ay + by) * 0.5f
            val spanHalf = min(cellW, cellH) * 0.085f

            if (best.isSpecialCombo) {
                // Compact double-stroke diamond straddling the shared border edge
                drawDiamond(canvas, mx, my, min(cellW, cellH) * 0.14f, accentColor)
            } else {
                val tailX = mx - ux * spanHalf
                val tailY = my - uy * spanHalf
                val tipX = mx + ux * spanHalf
                val tipY = my + uy * spanHalf
                darkStroke.strokeWidth = dp(4.5f)
                innerStroke.strokeWidth = dp(2.2f)
                innerStroke.color = accentColor
                canvas.drawLine(tailX, tailY, mx + ux * (spanHalf * 0.2f), my + uy * (spanHalf * 0.2f), darkStroke)
                canvas.drawLine(tailX, tailY, mx + ux * (spanHalf * 0.2f), my + uy * (spanHalf * 0.2f), innerStroke)
                drawArrowHead(canvas, tailX, tailY, tipX, tipY, min(cellW, cellH) * 0.16f, accentColor)
            }

            // Badge next to the arrow (LAST! / 0 netto / Combo / 2-Ply / PvP)
            val combinedBadge = buildString {
                if (best.badgeTag.isNotEmpty()) append(best.badgeTag)
                val tag = best.engineTags.firstOrNull { it == "2-Ply" || it == "PvP" }
                if (tag != null) {
                    if (isNotEmpty()) append(" • ")
                    append(tag)
                }
            }
            if (combinedBadge.isNotEmpty()) {
                textPaint.textSize = sp(10.5f)
                val tw = textPaint.measureText(combinedBadge)
                val halfW = tw / 2f + dp(6f)
                val padTop = dp(12f)
                val padBot = dp(4.5f)
                val badgeX = ((ax + bx) * 0.5f).coerceIn(halfW + dp(4f), (viewW - halfW - dp(4f)).coerceAtLeast(halfW + dp(4f)))
                val badgeY = (min(ay, by) - baseR * 1.15f).coerceIn(dp(18f), (viewH - dp(8f)).coerceAtLeast(dp(18f)))
                rectF.set(badgeX - halfW, badgeY - padTop, badgeX + halfW, badgeY + padBot)
                pillBorderPaint.color = accentColor
                canvas.drawRoundRect(rectF, dp(6f), dp(6f), pillBgPaint)
                canvas.drawRoundRect(rectF, dp(6f), dp(6f), pillBorderPaint)
                canvas.drawText(combinedBadge, badgeX - tw / 2f, badgeY, textPaint)
                recordPillExclude(rectF, offX, offY, fullW, fullH)
            }

            // Compact "L:7 [Titik]" pill anchored cleanly along top edge of ROI
            val movesVal = state.effectiveParams.movesRemaining
            val srcBadge = state.effectiveParams.movesSource.badge
            val marginLabel = state.engineTelemetry?.marginLabel?.takeIf { it == "Dominan" || it == "Tipis" }
            val movePillText = if (movesVal != null) {
                buildString {
                    append("L:$movesVal [$srcBadge]")
                    if (marginLabel != null) append(" • $marginLabel")
                }
            } else {
                "L:? [Perkiraan]"
            }
            textPaint.textSize = sp(10.5f)
            val pTw = textPaint.measureText(movePillText)
            val pHalfW = pTw / 2f + dp(7f)
            val pCx = (roiL + pHalfW + dp(3f)).coerceIn(pHalfW + dp(4f), (viewW - pHalfW - dp(4f)).coerceAtLeast(pHalfW + dp(4f)))
            val pCy = (roiT - dp(7f)).coerceIn(dp(16f), (viewH - dp(8f)).coerceAtLeast(dp(16f)))
            rectF.set(pCx - pHalfW, pCy - dp(11.5f), pCx + pHalfW, pCy + dp(4.5f))
            pillBorderPaint.color = accentColor
            canvas.drawRoundRect(rectF, dp(7f), dp(7f), pillBgPaint)
            canvas.drawRoundRect(rectF, dp(7f), dp(7f), pillBorderPaint)
            canvas.drawText(movePillText, pCx - pTw / 2f, pCy, textPaint)
            recordPillExclude(rectF, offX, offY, fullW, fullH)
        }

        // Bottom-edge Booster & Perk action pill (below ROI, pointing toward bottom tray)
        if (timingAdvice != null || perkAdvice != null) {
            val isUrgentPerk = perkAdvice != null &&
                (perkAdvice.useBeforePrimarySwap || deadEval != null) &&
                timingAdvice?.actionKind != BoosterActionKind.ACTIVATE_NOW
            val pillColorHex = when {
                timingAdvice?.actionKind == BoosterActionKind.ACTIVATE_NOW -> "#34D399"
                isUrgentPerk || timingAdvice?.actionKind == BoosterActionKind.HOLD_AFTER_MOVE -> "#A78BFA"
                timingAdvice?.actionKind == BoosterActionKind.HOLD_TIMER_OR_CAP ||
                    timingAdvice?.actionKind == BoosterActionKind.LOCKED_OUT -> "#FB923C"
                else -> "#FBBF24"
            }
            val perkBadge = perkAdvice?.shortBadge.orEmpty()
            val bottomPillText = when {
                timingAdvice?.actionKind == BoosterActionKind.ACTIVATE_NOW ->
                    "▼ ${timingAdvice.pillLabel}" + (perkAdvice?.let { " • ${it.shortBadge}" } ?: "")
                isUrgentPerk ->
                    "★ $perkBadge" + (timingAdvice?.chargeProgressText?.let { " • $it" } ?: "")
                timingAdvice != null ->
                    timingAdvice.pillLabel + (perkAdvice?.let { " • ${it.shortBadge}" } ?: "")
                else -> "★ $perkBadge"
            }
            val pillColor = Color.parseColor(pillColorHex)
            textPaint.textSize = sp(10.5f)
            val bTw = textPaint.measureText(bottomPillText)
            val bHalfW = bTw / 2f + dp(7f)
            val bCx = ((roiL + roiR) * 0.5f).coerceIn(bHalfW + dp(4f), (viewW - bHalfW - dp(4f)).coerceAtLeast(bHalfW + dp(4f)))
            val bCy = (roiB + dp(15f)).coerceIn(dp(18f), (viewH - dp(8f)).coerceAtLeast(dp(18f)))
            rectF.set(bCx - bHalfW, bCy - dp(11.5f), bCx + bHalfW, bCy + dp(4.5f))
            pillBorderPaint.color = pillColor
            canvas.drawRoundRect(rectF, dp(7f), dp(7f), pillBgPaint)
            canvas.drawRoundRect(rectF, dp(7f), dp(7f), pillBorderPaint)
            val oldTextColor = textPaint.color
            textPaint.color = pillColor
            canvas.drawText(bottomPillText, bCx - bTw / 2f, bCy, textPaint)
            textPaint.color = oldTextColor
            recordPillExclude(rectF, offX, offY, fullW, fullH)
        }

        pushExcludeRects(drawnPills)
    }

    private fun drawSwapPerimeterFrame(
        canvas: Canvas,
        roiL: Float,
        roiT: Float,
        cellW: Float,
        cellH: Float,
        coord: CellCoord,
        accentColor: Int,
        emphasized: Boolean
    ) {
        if (coord.row !in 0 until config.rows || coord.col !in 0 until config.cols) return
        val inset = min(cellW, cellH) * 0.045f
        val corner = min(cellW, cellH) * 0.16f
        val l = roiL + coord.col * cellW + inset
        val t = roiT + coord.row * cellH + inset
        val r = roiL + (coord.col + 1) * cellW - inset
        val b = roiT + (coord.row + 1) * cellH - inset
        rectF.set(l, t, r, b)
        darkStroke.strokeWidth = dp(if (emphasized) 4.4f else 3.4f)
        innerStroke.strokeWidth = dp(if (emphasized) 2.3f else 1.7f)
        innerStroke.color = accentColor
        canvas.drawRoundRect(rectF, corner, corner, darkStroke)
        canvas.drawRoundRect(rectF, corner, corner, innerStroke)
    }

    private fun drawPerkTargetCells(
        canvas: Canvas,
        roiL: Float,
        roiT: Float,
        cellW: Float,
        cellH: Float,
        targets: List<CellCoord>
    ) {
        val violet = Color.parseColor("#A78BFA")
        val inset = min(cellW, cellH) * 0.09f
        val corner = min(cellW, cellH) * 0.18f
        darkStroke.strokeWidth = dp(4f)
        innerStroke.strokeWidth = dp(2f)
        innerStroke.color = violet
        for (cell in targets) {
            if (cell.row !in 0 until config.rows || cell.col !in 0 until config.cols) continue
            val l = roiL + cell.col * cellW + inset
            val t = roiT + cell.row * cellH + inset
            val r = roiL + (cell.col + 1) * cellW - inset
            val b = roiT + (cell.row + 1) * cellH - inset
            rectF.set(l, t, r, b)
            canvas.drawRoundRect(rectF, corner, corner, darkStroke)
            canvas.drawRoundRect(rectF, corner, corner, innerStroke)
        }
    }

    private fun drawBoosterTarget(
        canvas: Canvas,
        viewW: Float,
        viewH: Float,
        fullW: Float,
        fullH: Float,
        offX: Float,
        offY: Float,
        roiL: Float,
        roiT: Float,
        roiR: Float,
        roiB: Float,
        cellW: Float,
        cellH: Float,
        target: BoosterTargetRecommendation,
        isPreview: Boolean
    ) {
        if (target.targetType == BoosterTargetType.NONE || target.targetType == BoosterTargetType.LONGEST_MATCH_SWAP) {
            return
        }
        val emeraldBase = Color.parseColor("#34D399")
        val alphaFactor = if (isPreview) 0.45f else 1.0f
        val strokeAlpha = (255 * alphaFactor).toInt().coerceIn(40, 255)
        val bandAlpha = (46 * alphaFactor).toInt().coerceIn(14, 70)
        val emeraldStroke = Color.argb(strokeAlpha, Color.red(emeraldBase), Color.green(emeraldBase), Color.blue(emeraldBase))
        val darkAlphaColor = Color.argb((210 * alphaFactor).toInt(), 14, 17, 22)

        val oldDarkColor = darkStroke.color
        val oldDarkEffect = darkStroke.pathEffect
        val oldInnerEffect = innerStroke.pathEffect
        darkStroke.color = darkAlphaColor
        darkStroke.strokeWidth = dp(if (isPreview) 3.0f else 4.2f)
        innerStroke.color = emeraldStroke
        innerStroke.strokeWidth = dp(if (isPreview) 1.6f else 2.2f)
        val effect = if (isPreview) boosterDashEffect else null
        darkStroke.pathEffect = effect
        innerStroke.pathEffect = effect
        boosterBandPaint.color = Color.argb(bandAlpha, Color.red(emeraldBase), Color.green(emeraldBase), Color.blue(emeraldBase))

        var labelAnchorX = (roiL + roiR) * 0.5f
        var labelAnchorY = roiT + dp(14f)

        when (target.targetType) {
            BoosterTargetType.CELL_CROSS -> {
                val r = target.targetRow
                val c = target.targetCol
                if (r != null && r in 0 until config.rows) {
                    val top = roiT + r * cellH
                    rectF.set(roiL, top, roiR, top + cellH)
                    canvas.drawRect(rectF, boosterBandPaint)
                    canvas.drawRect(rectF, darkStroke)
                    canvas.drawRect(rectF, innerStroke)
                }
                if (c != null && c in 0 until config.cols) {
                    val left = roiL + c * cellW
                    rectF.set(left, roiT, left + cellW, roiB)
                    canvas.drawRect(rectF, boosterBandPaint)
                    canvas.drawRect(rectF, darkStroke)
                    canvas.drawRect(rectF, innerStroke)
                }
                if (r != null && c != null && r in 0 until config.rows && c in 0 until config.cols) {
                    val cx = roiL + (c + 0.5f) * cellW
                    val cy = roiT + (r + 0.5f) * cellH
                    drawDiamond(canvas, cx, cy, min(cellW, cellH) * 0.28f, emeraldStroke)
                    labelAnchorX = cx
                    labelAnchorY = cy - cellH * 0.55f
                }
            }
            BoosterTargetType.ROW -> {
                val r = target.targetRow
                if (r != null && r in 0 until config.rows) {
                    val top = roiT + r * cellH
                    rectF.set(roiL, top, roiR, top + cellH)
                    canvas.drawRect(rectF, boosterBandPaint)
                    canvas.drawRect(rectF, darkStroke)
                    canvas.drawRect(rectF, innerStroke)
                    labelAnchorX = roiR - dp(38f)
                    labelAnchorY = top + cellH * 0.5f
                }
            }
            BoosterTargetType.COL, BoosterTargetType.COPY_COL -> {
                val c = target.targetCol
                if (c != null && c in 0 until config.cols) {
                    val left = roiL + c * cellW
                    rectF.set(left, roiT, left + cellW, roiB)
                    canvas.drawRect(rectF, boosterBandPaint)
                    canvas.drawRect(rectF, darkStroke)
                    canvas.drawRect(rectF, innerStroke)
                    labelAnchorX = left + cellW * 0.5f
                    labelAnchorY = roiT + dp(18f)
                }
            }
            BoosterTargetType.CONVERGE_EDGE -> {
                val edgeY = if (target.convergeToTopEdge) roiT + dp(3f) else roiB - dp(3f)
                canvas.drawLine(roiL, edgeY, roiR, edgeY, darkStroke)
                canvas.drawLine(roiL, edgeY, roiR, edgeY, innerStroke)
                if (!isPreview) {
                    drawColorTargetRings(canvas, roiL, roiT, cellW, cellH, target.targetCells, emeraldStroke)
                }
                labelAnchorX = (roiL + roiR) * 0.5f
                labelAnchorY = if (target.convergeToTopEdge) roiT + dp(16f) else roiB - dp(10f)
            }
            BoosterTargetType.COLOR -> {
                if (!isPreview) {
                    drawColorTargetRings(canvas, roiL, roiT, cellW, cellH, target.targetCells, emeraldStroke)
                }
                labelAnchorX = (roiL + roiR) * 0.5f
                labelAnchorY = roiT + dp(16f)
            }
            BoosterTargetType.AREA_CLUSTER, BoosterTargetType.SPECIAL_COPY -> {
                val inset = min(cellW, cellH) * 0.06f
                val corner = min(cellW, cellH) * 0.16f
                val cells = target.targetCells
                if (cells.isNotEmpty()) {
                    val first = cells.first()
                    if (first.row in 0 until config.rows && first.col in 0 until config.cols) {
                        val l = roiL + first.col * cellW + inset
                        val t = roiT + first.row * cellH + inset
                        val r = roiL + (first.col + 1) * cellW - inset
                        val b = roiT + (first.row + 1) * cellH - inset
                        rectF.set(l, t, r, b)
                        canvas.drawRoundRect(rectF, corner, corner, darkStroke)
                        canvas.drawRoundRect(rectF, corner, corner, innerStroke)
                        labelAnchorX = (l + r) * 0.5f
                        labelAnchorY = t - dp(6f)
                    }
                }
            }
            BoosterTargetType.NONE, BoosterTargetType.LONGEST_MATCH_SWAP -> Unit
        }

        // Clamped compact emerald target pill inside view/ROI bounds
        val label = target.shortLabel.take(20)
        if (label.isNotBlank()) {
            textPaint.textSize = sp(10f)
            val tw = textPaint.measureText(label)
            val halfW = tw / 2f + dp(6f)
            val cx = labelAnchorX.coerceIn(halfW + dp(4f), (viewW - halfW - dp(4f)).coerceAtLeast(halfW + dp(4f)))
            val cy = labelAnchorY.coerceIn(dp(16f), (viewH - dp(8f)).coerceAtLeast(dp(16f)))
            rectF.set(cx - halfW, cy - dp(11f), cx + halfW, cy + dp(4f))
            pillBgPaint.alpha = (220 * alphaFactor).toInt().coerceIn(90, 220)
            pillBorderPaint.color = emeraldStroke
            canvas.drawRoundRect(rectF, dp(6f), dp(6f), pillBgPaint)
            canvas.drawRoundRect(rectF, dp(6f), dp(6f), pillBorderPaint)
            val oldTextColor = textPaint.color
            textPaint.color = emeraldStroke
            canvas.drawText(label, cx - tw / 2f, cy, textPaint)
            textPaint.color = oldTextColor
            pillBgPaint.alpha = 221
            recordPillExclude(rectF, offX, offY, fullW, fullH)
        }

        darkStroke.color = oldDarkColor
        darkStroke.pathEffect = oldDarkEffect
        innerStroke.pathEffect = oldInnerEffect
    }

    private fun drawColorTargetRings(
        canvas: Canvas,
        roiL: Float,
        roiT: Float,
        cellW: Float,
        cellH: Float,
        coords: List<CellCoord>,
        strokeColor: Int
    ) {
        val inset = min(cellW, cellH) * 0.14f
        val tick = min(cellW, cellH) * 0.22f
        thinFramePaint.color = strokeColor
        thinFramePaint.strokeWidth = dp(1.8f)
        thinFramePaint.pathEffect = null
        for (coord in coords) {
            if (coord.row !in 0 until config.rows || coord.col !in 0 until config.cols) continue
            val l = roiL + coord.col * cellW + inset
            val t = roiT + coord.row * cellH + inset
            val r = roiL + (coord.col + 1) * cellW - inset
            val b = roiT + (coord.row + 1) * cellH - inset
            canvas.drawLine(l, t, l + tick, t, thinFramePaint)
            canvas.drawLine(l, t, l, t + tick, thinFramePaint)
            canvas.drawLine(r - tick, t, r, t, thinFramePaint)
            canvas.drawLine(r, t, r, t + tick, thinFramePaint)
            canvas.drawLine(l, b, l + tick, b, thinFramePaint)
            canvas.drawLine(l, b - tick, l, b, thinFramePaint)
            canvas.drawLine(r - tick, b, r, b, thinFramePaint)
            canvas.drawLine(r, b - tick, r, b, thinFramePaint)
        }
    }

    private fun drawUncertainCells(
        canvas: Canvas,
        roiL: Float,
        roiT: Float,
        cellW: Float,
        cellH: Float,
        details: List<SampledCellInfo>,
        skipCoords: Set<CellCoord>
    ) {
        val warnColor = Color.argb(175, 251, 146, 60) // subtle amber/orange
        val inset = min(cellW, cellH) * 0.08f
        val tick = min(cellW, cellH) * 0.22f
        val dotR = dp(2.3f).coerceAtMost(min(cellW, cellH) * 0.08f)
        thinFramePaint.color = warnColor
        thinFramePaint.strokeWidth = dp(1.4f)
        thinFramePaint.pathEffect = null
        fillPaint.color = warnColor

        for (info in details) {
            val coord = info.coord
            if (coord in skipCoords) continue
            if (coord.row !in 0 until config.rows || coord.col !in 0 until config.cols) continue
            val isUncertain = info.content is CellContent.Unknown ||
                (info.content as? CellContent.ColorPiece)?.uncertainKind == true ||
                info.confidence < 0.72f
            if (!isUncertain) continue

            val l = roiL + coord.col * cellW + inset
            val t = roiT + coord.row * cellH + inset
            val r = roiL + (coord.col + 1) * cellW - inset
            val b = roiT + (coord.row + 1) * cellH - inset
            // Thin corner ticks only so center piece color remains completely unobstructed
            canvas.drawLine(l, t, l + tick, t, thinFramePaint)
            canvas.drawLine(l, t, l, t + tick, thinFramePaint)
            canvas.drawLine(r - tick, b, r, b, thinFramePaint)
            canvas.drawLine(r, b - tick, r, b, thinFramePaint)
            // Small amber dot at top-right corner
            canvas.drawCircle(r - dotR * 0.8f, t + dotR * 0.8f, dotR, fillPaint)
        }
    }

    private fun drawThinRoiFrame(
        canvas: Canvas,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
        color: Int,
        dashed: Boolean
    ) {
        rectF.set(l, t, r, b)
        thinFramePaint.color = Color.argb(135, Color.red(color), Color.green(color), Color.blue(color))
        thinFramePaint.strokeWidth = dp(1.2f)
        thinFramePaint.pathEffect = if (dashed) DashPathEffect(floatArrayOf(dp(6f), dp(4f)), 0f) else null
        canvas.drawRect(rectF, thinFramePaint)
        thinFramePaint.pathEffect = null

        // Subtle crisp corner ticks for instant visual lock feedback
        val tick = dp(11f)
        thinFramePaint.color = color
        thinFramePaint.strokeWidth = dp(2.2f)
        canvas.drawLine(l, t, l + tick, t, thinFramePaint)
        canvas.drawLine(l, t, l, t + tick, thinFramePaint)
        canvas.drawLine(r - tick, t, r, t, thinFramePaint)
        canvas.drawLine(r, t, r, t + tick, thinFramePaint)
        canvas.drawLine(l, b, l + tick, b, thinFramePaint)
        canvas.drawLine(l, b - tick, l, b, thinFramePaint)
        canvas.drawLine(r - tick, b, r, b, thinFramePaint)
        canvas.drawLine(r, b - tick, r, b, thinFramePaint)
    }

    private fun drawCalibrationGrid(
        canvas: Canvas,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
        rows: Int,
        cols: Int
    ) {
        rectF.set(l, t, r, b)
        canvas.drawRect(rectF, dashPaint)
        val cw = (r - l) / cols.coerceAtLeast(1)
        val ch = (b - t) / rows.coerceAtLeast(1)
        for (i in 1 until cols) {
            canvas.drawLine(l + i * cw, t, l + i * cw, b, gridPaint)
        }
        for (j in 1 until rows) {
            canvas.drawLine(l, t + j * ch, r, t + j * ch, gridPaint)
        }
    }

    private fun drawPipOverlay(canvas: Canvas, fullW: Float, fullH: Float, offX: Float, offY: Float, strip: NormalizedPipStrip) {
        val radius = (strip.dotRadiusFrac * fullW).coerceIn(dp(4f), dp(12f))
        for (i in 0 until strip.totalSlots) {
            val (fx, fy) = strip.dotCenter(i)
            val cx = fx * fullW - offX
            val cy = fy * fullH - offY
            darkStroke.strokeWidth = dp(2.6f)
            innerStroke.strokeWidth = dp(1.4f)
            innerStroke.color = Color.parseColor("#FBBF24")
            canvas.drawCircle(cx, cy, radius, darkStroke)
            canvas.drawCircle(cx, cy, radius, innerStroke)
        }
    }

    private fun drawCornerRing(canvas: Canvas, l: Float, t: Float, r: Float, b: Float, color: Int) {
        val len = dp(20f)
        darkStroke.strokeWidth = dp(5.5f)
        innerStroke.strokeWidth = dp(2.8f)
        innerStroke.color = color
        val corners = listOf(
            floatArrayOf(l, t + len, l, t, l + len, t),
            floatArrayOf(r - len, t, r, t, r, t + len),
            floatArrayOf(l, b - len, l, b, l + len, b),
            floatArrayOf(r - len, b, r, b, r, b - len)
        )
        for (c in corners) {
            cornerPath.reset()
            cornerPath.moveTo(c[0], c[1])
            cornerPath.lineTo(c[2], c[3])
            cornerPath.lineTo(c[4], c[5])
            canvas.drawPath(cornerPath, darkStroke)
            canvas.drawPath(cornerPath, innerStroke)
        }
    }

    private fun drawDiamond(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        diamondPath.reset()
        diamondPath.moveTo(cx, cy - r)
        diamondPath.lineTo(cx + r, cy)
        diamondPath.lineTo(cx, cy + r)
        diamondPath.lineTo(cx - r, cy)
        diamondPath.close()
        darkStroke.strokeWidth = dp(4.8f)
        innerStroke.strokeWidth = dp(2.2f)
        innerStroke.color = color
        fillPaint.color = Color.argb(180, Color.red(color), Color.green(color), Color.blue(color))
        canvas.drawPath(diamondPath, fillPaint)
        canvas.drawPath(diamondPath, darkStroke)
        canvas.drawPath(diamondPath, innerStroke)
    }

    private fun drawArrowHead(
        canvas: Canvas,
        ax: Float,
        ay: Float,
        bx: Float,
        by: Float,
        headSize: Float,
        color: Int
    ) {
        val angle = atan2((by - ay).toDouble(), (bx - ax).toDouble())
        val p1x = (bx - headSize * cos(angle - 0.55)).toFloat()
        val p1y = (by - headSize * sin(angle - 0.55)).toFloat()
        val p2x = (bx - headSize * cos(angle + 0.55)).toFloat()
        val p2y = (by - headSize * sin(angle + 0.55)).toFloat()

        arrowPath.reset()
        arrowPath.moveTo(bx, by)
        arrowPath.lineTo(p1x, p1y)
        arrowPath.lineTo(p2x, p2y)
        arrowPath.close()

        fillPaint.color = color
        darkStroke.strokeWidth = dp(3.5f)
        canvas.drawPath(arrowPath, darkStroke)
        canvas.drawPath(arrowPath, fillPaint)
    }
}
