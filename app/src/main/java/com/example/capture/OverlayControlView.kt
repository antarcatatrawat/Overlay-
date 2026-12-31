package com.example.capture

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.example.engine.EvaluationResult
import com.example.engine.StrategyProfileResolver
import com.example.model.BoosterActionKind
import com.example.model.BoosterCatalog
import com.example.model.CellContent
import com.example.model.CellCoord
import com.example.model.ModeConfidenceStatus
import com.example.model.ModifierId
import com.example.model.OfficialModifierCatalog
import com.example.model.PermanentMutation
import com.example.model.PerkCatalog
import com.example.model.PieceColor
import com.example.vision.ColorProfileKind
import com.example.vision.RoiTrackingStatus
import kotlin.math.abs

/**
 * Touchable, draggable overlay control bar snapped outside the board ROI:
 *  - Compact 5-button primary bar (Jeda, Intip, Mode, Sinyal Booster/Perk, Stop) + drag/fold handle (⋮⋮)
 *  - 1-tap fold into compact Mini Capsule (`🔒 Mode • Aktif!/Tahan x/y`)
 *  - Auto-expiring 3-second confirmation Toast banner when Match Context locks
 *  - Quick 2-tab expandable panel (`Strategi` | `Koreksi`)
 */
@SuppressLint("SetTextI18n")
class OverlayControlView(
    context: Context,
    private val onDragMoved: (dxPx: Float, dyPx: Float) -> Unit,
    private val onDragFinished: () -> Unit,
    private val onStopRequested: () -> Unit,
    private val onPanelToggled: () -> Unit,
    private val onFreezeCellCorrected: (CellCoord, PieceColor) -> Unit = { _, _ -> }
) : LinearLayout(context) {

    private val density = resources.displayMetrics.density
    private fun dp(value: Int): Int = (value * density).toInt()

    // Top compact bar & Mini-capsule
    private val barContainer: LinearLayout
    private val miniCapsuleContainer: LinearLayout
    private val miniCapsuleText: TextView

    // 5 primary bar buttons
    private val pauseBtn: TextView
    private val peekBtn: TextView
    private val modeBtn: TextView
    private val boosterBadgeBtn: TextView
    private val stopBtn: TextView

    // 3-second confirmation toast banner
    private val lockToastBanner: LinearLayout
    private val lockToastText: TextView
    private val lockToastEditBtn: TextView

    // Expandable 2-tab panel
    private val panelScrollView: ScrollView
    private val panelContainer: LinearLayout
    private val tabStrategiBtn: TextView
    private val tabKoreksiBtn: TextView
    private val strategiTabContent: LinearLayout
    private val koreksiTabContent: LinearLayout

    // Tab 0: Strategi views
    private val bestSummaryText: TextView
    private val activeSetupText: TextView
    private val telemetryLineText: TextView
    private val setupWarningText: TextView
    private val singleAppNoticeText: TextView
    private val movesValueText: TextView
    private val scoreValueText: TextView
    private val oppRow: LinearLayout
    private val oppTitleText: TextView
    private val oppScoreValueText: TextView
    private var isCurrentModeHp: Boolean = false
    private val timerTitleText: TextView
    private val timerValueText: TextView
    private val lockHintText: TextView
    private val boosterReadyBtn: TextView
    private val rankChipButtons = mutableMapOf<Int, TextView>()

    // Tab 1: Koreksi views
    private val freezeBoardBtn: TextView
    private val nextUncertainBtn: TextView
    private val unfreezeContinueBtn: TextView
    private val frozenHintText: TextView
    private val frozenGridScroll: HorizontalScrollView
    private val frozenGridContainer: LinearLayout
    private val frozenColorScroll: HorizontalScrollView
    private val frozenColorButtons = mutableMapOf<PieceColor, TextView>()
    private var lastFrozenRenderKey: Long = 0L
    private var lastAppliedBarScale: Float = 1.0f
    private val lockStatusSummaryText: TextView
    private val cycleModeBtn: TextView
    private val cycleBoosterBtn: TextView
    private val cyclePerk1Btn: TextView
    private val cyclePerk2Btn: TextView
    private val togglePerk1AvailBtn: TextView
    private val togglePerk2AvailBtn: TextView
    private val unlockMatchBtn: TextView
    private val resetAutoBtn: TextView
    private val roiGridBtn: TextView
    private val autoTrackBtn: TextView
    private val roiStatusText: TextView
    private val mushroomsChip: TextView
    private val mutationChips = mutableMapOf<PermanentMutation, TextView>()
    private val hotColorChips = mutableMapOf<PieceColor, TextView>()

    private var lastTouchRawX = 0f
    private var lastTouchRawY = 0f
    private var dragging = false

    init {
        orientation = VERTICAL
        gravity = Gravity.END

        // 1. Compact 5-button draggable pill bar + fold handle
        barContainer = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pillBg("#EB171C24", "#2E3746", 20f)
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }

        val handle = TextView(context).apply {
            text = "⋮⋮"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 15f
            gravity = Gravity.CENTER
            minWidth = dp(48)
            minHeight = dp(48)
            setPadding(dp(4), dp(6), dp(4), dp(6))
            contentDescription = "Geser bar kontrol atau ketuk untuk lipat ke kapsul mini"
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(1)
                marginEnd = dp(1)
            }
            setOnTouchListener { _, event ->
                handleDragTouch(event, onTap = { LiveCaptureSessionBus.toggleBarMinimized() })
            }
        }
        barContainer.addView(handle)

        pauseBtn = makeBarButton("Jeda", "#38BDF8", "Jeda atau lanjutkan analisis") {
            LiveCaptureSessionBus.togglePaused()
        }
        peekBtn = makeBarButton("Intip", "#F1F5F9", "Sembunyikan sementara panah di papan") {
            LiveCaptureSessionBus.toggleMarkerHidden()
        }
        modeBtn = makeBarButton("Mode", "#F1F5F9", "Mode game aktif — ketuk untuk koreksi") {
            openOrToggleTab(1)
        }.apply {
            maxLines = 1
            maxWidth = dp(74)
            ellipsize = TextUtils.TruncateAt.END
        }
        boosterBadgeBtn = makeBarButton("Strat", "#FBBF24", "Sinyal Booster/Perk dan buka panel strategi") {
            openOrToggleTab(0)
        }.apply {
            maxLines = 1
            maxWidth = dp(76)
            ellipsize = TextUtils.TruncateAt.END
        }
        stopBtn = makeBarButton("Stop", "#FB923C", "Hentikan overlay") {
            onStopRequested()
        }

        barContainer.addView(pauseBtn)
        barContainer.addView(peekBtn)
        barContainer.addView(modeBtn)
        barContainer.addView(boosterBadgeBtn)
        barContainer.addView(stopBtn)
        addView(barContainer)

        // 2. Mini Capsule (1-tap fold target)
        miniCapsuleContainer = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pillBg("#F0171C24", "#38BDF8", 22f)
            setPadding(dp(10), dp(4), dp(12), dp(4))
            minimumHeight = dp(48)
            visibility = View.GONE
            contentDescription = "Kapsul mini aktif — ketuk untuk membuka bar lengkap atau geser untuk pindah"
            setOnTouchListener { _, event ->
                handleDragTouch(event, onTap = { LiveCaptureSessionBus.toggleBarMinimized() })
            }
        }
        miniCapsuleText = TextView(context).apply {
            text = "⋮⋮ 🔒 Mode • Siap"
            setTextColor(Color.parseColor("#F1F5F9"))
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            maxWidth = dp(200)
            ellipsize = TextUtils.TruncateAt.END
        }
        miniCapsuleContainer.addView(miniCapsuleText)
        addView(miniCapsuleContainer)

        // 3. 3-second lock confirmation toast banner
        lockToastBanner = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pillBg("#F5142333", "#38BDF8", 14f)
            setPadding(dp(10), dp(4), dp(6), dp(4))
            minimumHeight = dp(48)
            visibility = View.GONE
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
            }
        }
        lockToastText = TextView(context).apply {
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(48)
            minWidth = dp(48)
            maxLines = 2
            maxWidth = dp(215)
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, dp(6), 0)
            setOnClickListener { LiveCaptureSessionBus.dismissMatchToast() }
            contentDescription = "Notifikasi penguncian konteks match"
        }
        lockToastEditBtn = makePanelChipButton("Ubah", "#38BDF8", "Buka tab Koreksi") {
            LiveCaptureSessionBus.dismissMatchToast()
            LiveCaptureSessionBus.setActiveOverlayTab(1)
            if (!LiveCaptureSessionBus.state.value.isScorePanelExpanded) {
                onPanelToggled()
            }
        }
        lockToastBanner.addView(lockToastText)
        lockToastBanner.addView(lockToastEditBtn)
        addView(lockToastBanner)

        // 4. Expandable 2-Tab Panel (`Strategi` | `Koreksi`)
        val panelWidthPx = minOf(
            dp(316),
            (resources.displayMetrics.widthPixels * 0.90f).toInt().coerceAtLeast(dp(264))
        )
        panelScrollView = object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val maxPanelH = (resources.displayMetrics.heightPixels * 0.56f).toInt().coerceAtLeast(dp(260))
                val cappedH = MeasureSpec.makeMeasureSpec(maxPanelH, MeasureSpec.AT_MOST)
                super.onMeasure(widthMeasureSpec, cappedH)
            }
        }.apply {
            isVerticalScrollBarEnabled = true
            visibility = View.GONE
            background = pillBg("#F4171C24", "#2E3746", 16f)
        }
        panelScrollView.layoutParams = LayoutParams(panelWidthPx, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
        }

        panelContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        panelScrollView.addView(panelContainer)

        // Segmented 2-Tab header
        val tabRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pillBg("#0E1116", "#2E3746", 12f)
            setPadding(dp(3), dp(3), dp(3), dp(3))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
        }
        tabStrategiBtn = makeTabButton("Strategi") { LiveCaptureSessionBus.setActiveOverlayTab(0) }
        tabKoreksiBtn = makeTabButton("Koreksi") { LiveCaptureSessionBus.setActiveOverlayTab(1) }
        tabRow.addView(tabStrategiBtn)
        tabRow.addView(tabKoreksiBtn)
        panelContainer.addView(tabRow)

        // ─── TAB 0: STRATEGI ───
        strategiTabContent = LinearLayout(context).apply { orientation = VERTICAL }
        bestSummaryText = TextView(context).apply {
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            text = "Pilihan Utama: Menunggu papan..."
            setPadding(0, 0, 0, dp(6))
        }
        strategiTabContent.addView(bestSummaryText)

        activeSetupText = TextView(context).apply {
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 10.5f
            text = "Setup: -"
            setPadding(0, 0, 0, dp(4))
        }
        strategiTabContent.addView(activeSetupText)

        telemetryLineText = TextView(context).apply {
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 10f
            text = "Engine: Siap"
            setPadding(0, 0, 0, dp(4))
        }
        strategiTabContent.addView(telemetryLineText)

        setupWarningText = TextView(context).apply {
            setTextColor(Color.parseColor("#FB923C"))
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            visibility = View.GONE
            text = "⚠ Setup berubah dari konfirmasi Wizard"
            setPadding(0, 0, 0, dp(4))
        }
        strategiTabContent.addView(setupWarningText)

        singleAppNoticeText = TextView(context).apply {
            setTextColor(Color.parseColor("#FB923C"))
            textSize = 10.5f
            typeface = Typeface.DEFAULT_BOLD
            visibility = View.GONE
            text = "ℹ Layar gelap: pilih Match Masters di dialog Android atau ganti ke Rekam Seluruh Layar"
            setPadding(0, 0, 0, dp(4))
        }
        strategiTabContent.addView(singleAppNoticeText)

        lockHintText = TextView(context).apply {
            setTextColor(Color.parseColor("#FBBF24"))
            textSize = 10.5f
            visibility = View.GONE
            setPadding(0, 0, 0, dp(4))
        }
        strategiTabContent.addView(lockHintText)

        // Fast actions row inside Strategi tab
        val quickStratRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(4))
        }
        val scanNowBtn = makePanelChipButton("Pindai", "#38BDF8", "Pindai ulang papan seketika") {
            LiveCaptureSessionBus.forceInstantScan()
        }
        val freezeQuickBtn = makePanelChipButton("Beku", "#FB923C", "Bekukan papan untuk koreksi warna cepat") {
            LiveCaptureSessionBus.toggleFreezeBoardForCorrection()
        }
        boosterReadyBtn = makePanelChipButton("Booster", "#94A3B8", "Ubah status booster siap manual") {
            LiveCaptureSessionBus.toggleBoosterReady()
        }
        val ocrBtn = makePanelChipButton("OCR", "#38BDF8", "Baca ulang teks HUD") {
            LiveCaptureSessionBus.requestForceOcr()
        }
        val unlockHudBtn = makePanelChipButton("Reset", "#FBBF24", "Lepas kunci angka manual HUD") {
            LiveCaptureSessionBus.releaseAllLocks()
        }
        val quickStratScroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
        quickStratRow.addView(freezeQuickBtn)
        quickStratRow.addView(scanNowBtn)
        quickStratRow.addView(boosterReadyBtn)
        quickStratRow.addView(ocrBtn)
        quickStratRow.addView(unlockHudBtn)
        quickStratScroll.addView(quickStratRow)
        strategiTabContent.addView(quickStratScroll)

        // HUD steppers
        movesValueText = addStepperRow(strategiTabContent, "Langkah", { LiveCaptureSessionBus.adjustMoves(-1) }, { LiveCaptureSessionBus.adjustMoves(1) }).third
        scoreValueText = addStepperRow(strategiTabContent, "Skor", { LiveCaptureSessionBus.adjustScore(-25) }, { LiveCaptureSessionBus.adjustScore(25) }).third
        val oppTriple = addStepperRow(
            strategiTabContent,
            label = "Lawan",
            onMinus = {
                if (isCurrentModeHp) LiveCaptureSessionBus.adjustOpponentHp(-20)
                else LiveCaptureSessionBus.adjustOpponentScore(-25)
            },
            onPlus = {
                if (isCurrentModeHp) LiveCaptureSessionBus.adjustOpponentHp(20)
                else LiveCaptureSessionBus.adjustOpponentScore(25)
            }
        )
        oppRow = oppTriple.first
        oppTitleText = oppTriple.second
        oppScoreValueText = oppTriple.third
        val timerTriple = addStepperRow(strategiTabContent, "Timer", { LiveCaptureSessionBus.adjustTimer(-5) }, { LiveCaptureSessionBus.adjustTimer(5) })
        timerTitleText = timerTriple.second
        timerValueText = timerTriple.third

        panelContainer.addView(strategiTabContent)

        // ─── TAB 1: KOREKSI ───
        koreksiTabContent = LinearLayout(context).apply {
            orientation = VERTICAL
            visibility = View.GONE
        }

        // Quick frozen-board color correction controls
        val freezeRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(4))
        }
        freezeBoardBtn = makePanelChipButton("❄ Bekukan", "#FB923C", "Bekukan papan saat ini untuk koreksi warna cepat") {
            LiveCaptureSessionBus.toggleFreezeBoardForCorrection()
        }.apply { layoutParams = weightedRowLp() }
        nextUncertainBtn = makePanelChipButton("↷ Sel ?", "#FBBF24", "Lompat ke sel kurang yakin berikutnya") {
            LiveCaptureSessionBus.jumpToNextUncertainOverlayCell()
        }.apply {
            visibility = View.GONE
            layoutParams = weightedRowLp()
        }
        unfreezeContinueBtn = makePanelChipButton("▶ Lanjut", "#0E1116", "Simpan dan lanjutkan pemindaian papan") {
            LiveCaptureSessionBus.unfreezeBoardAfterCorrection()
        }.apply {
            background = pillBg("#34D399", "#34D399", 10f)
            visibility = View.GONE
            layoutParams = weightedRowLp()
        }
        freezeRow.addView(freezeBoardBtn)
        freezeRow.addView(nextUncertainBtn)
        freezeRow.addView(unfreezeContinueBtn)
        koreksiTabContent.addView(freezeRow)

        frozenHintText = TextView(context).apply {
            text = "Bekukan papan untuk koreksi warna sel tanpa keluar game."
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 10.5f
            setPadding(0, 0, 0, dp(4))
        }
        koreksiTabContent.addView(frozenHintText)

        frozenGridScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = true
            visibility = View.GONE
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            }
        }
        frozenGridContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            background = pillBg("#0E1116", "#2E3746", 10f)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        frozenGridScroll.addView(frozenGridContainer)
        koreksiTabContent.addView(frozenGridScroll)

        frozenColorScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            }
        }
        val frozenColorRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for (color in PieceColor.entries) {
            val btn = makePanelChipButton(color.symbol, "#0E1116", "Ubah sel menjadi ${color.displayName}") {
                val target = LiveCaptureSessionBus.state.value.selectedOverlayCell ?: return@makePanelChipButton
                onFreezeCellCorrected(target, color)
            }
            frozenColorButtons[color] = btn
            frozenColorRow.addView(btn)
        }
        frozenColorScroll.addView(frozenColorRow)
        koreksiTabContent.addView(frozenColorScroll)

        lockStatusSummaryText = TextView(context).apply {
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            text = "Status Kunci: Memindai..."
            setPadding(0, 0, 0, dp(6))
        }
        koreksiTabContent.addView(lockStatusSummaryText)

        // Quick 1-tap identity cyclers
        val idRow1 = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(4))
        }
        cycleModeBtn = makePanelChipButton("Ganti Mode", "#F1F5F9", "Ganti mode game aktif") {
            LiveCaptureSessionBus.cycleMode()
        }.apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = weightedRowLp()
        }
        cycleBoosterBtn = makePanelChipButton("Ganti Booster", "#34D399", "Ganti jenis booster") {
            LiveCaptureSessionBus.cycleBooster()
        }.apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = weightedRowLp()
        }
        idRow1.addView(cycleModeBtn)
        idRow1.addView(cycleBoosterBtn)
        koreksiTabContent.addView(idRow1)

        val idRow2 = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(4))
        }
        cyclePerk1Btn = makePanelChipButton("Ganti Perk 1", "#A78BFA", "Ganti perk slot pertama") {
            LiveCaptureSessionBus.cyclePerk(0)
        }.apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = weightedRowLp()
        }
        cyclePerk2Btn = makePanelChipButton("Ganti Perk 2", "#A78BFA", "Ganti perk slot kedua") {
            LiveCaptureSessionBus.cyclePerk(1)
        }.apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = weightedRowLp()
        }
        idRow2.addView(cyclePerk1Btn)
        idRow2.addView(cyclePerk2Btn)
        koreksiTabContent.addView(idRow2)

        // Perk Active / Used toggles
        val perkToggleRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6))
        }
        togglePerk1AvailBtn = makePanelChipButton("P1: Aktif", "#34D399", "Ubah status Perk 1 antara Aktif dan Terpakai") {
            LiveCaptureSessionBus.togglePerkAvailability(0)
        }.apply { layoutParams = weightedRowLp() }
        togglePerk2AvailBtn = makePanelChipButton("P2: Aktif", "#34D399", "Ubah status Perk 2 antara Aktif dan Terpakai") {
            LiveCaptureSessionBus.togglePerkAvailability(1)
        }.apply { layoutParams = weightedRowLp() }
        perkToggleRow.addView(togglePerk1AvailBtn)
        perkToggleRow.addView(togglePerk2AvailBtn)
        koreksiTabContent.addView(perkToggleRow)

        // Match Unlock + Auto Reset row
        val lockActionRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6))
        }
        unlockMatchBtn = makePanelChipButton("🔓 Buka Kunci Match", "#FBBF24", "Buka kunci Mode dan Loadout untuk pindai ulang") {
            LiveCaptureSessionBus.unlockMatchIdentity()
        }.apply { layoutParams = weightedRowLp() }
        resetAutoBtn = makePanelChipButton("Auto Lagi", "#34D399", "Kembalikan Mode dan Loadout ke otomatis") {
            LiveCaptureSessionBus.resetModeToAuto()
            LiveCaptureSessionBus.resetLoadoutToAuto()
        }.apply {
            visibility = View.GONE
            layoutParams = weightedRowLp()
        }
        lockActionRow.addView(unlockMatchBtn)
        lockActionRow.addView(resetAutoBtn)
        koreksiTabContent.addView(lockActionRow)

        // ROI Tracking Status & Calibration
        roiStatusText = TextView(context).apply {
            text = "ROI: Mencari papan..."
            setTextColor(Color.parseColor("#FBBF24"))
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(2), 0, dp(4))
        }
        koreksiTabContent.addView(roiStatusText)

        val calRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6))
        }
        autoTrackBtn = makePanelChipButton("Auto ROI ✓", "#0E1116", "Aktif atau matikan pelacakan papan otomatis") {
            val cur = LiveCaptureSessionBus.config.value.autoTrackRoiEnabled
            LiveCaptureSessionBus.setAutoTrackRoi(!cur)
        }
        roiGridBtn = makePanelChipButton("Grid", "#94A3B8", "Tampilkan garis kisi kalibrasi") {
            LiveCaptureSessionBus.toggleShowCalibrationOverlay()
        }
        val recalBtn = makePanelChipButton("Deteksi Ulang", "#38BDF8", "Kalibrasi ulang area papan & pip") {
            LiveCaptureSessionBus.requestRecalibrate()
        }
        calRow.addView(autoTrackBtn)
        calRow.addView(roiGridBtn)
        calRow.addView(recalBtn)
        koreksiTabContent.addView(calRow)

        // Mutations
        koreksiTabContent.addView(TextView(context).apply {
            text = "Mutasi & Pengubah"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11f
            setPadding(0, dp(2), 0, dp(2))
        })
        val mutScroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
        val mutRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        mushroomsChip = makePanelChipButton("Jamur", "#94A3B8", "Aktifkan modifier Jamur") {
            LiveCaptureSessionBus.toggleModifier(ModifierId.MUSHROOMS)
        }
        mutRow.addView(mushroomsChip)
        val quickMutations = listOf(
            PermanentMutation.BOMBS_ON_REFILL,
            PermanentMutation.BOMBS_BIGGER_BLAST,
            PermanentMutation.AUTO_EXPLODE_SPECIALS,
            PermanentMutation.HORIZONTAL_ROW_BLAST,
            PermanentMutation.VERTICAL_COL_BLAST
        )
        for (m in quickMutations) {
            val chip = makePanelChipButton(m.shortTag, "#94A3B8", "Toggle mutasi ${m.shortTag}") {
                LiveCaptureSessionBus.toggleMutation(m)
            }
            mutationChips[m] = chip
            mutRow.addView(chip)
        }
        mutScroll.addView(mutRow)
        koreksiTabContent.addView(mutScroll)

        // Hot Color quick selector
        koreksiTabContent.addView(TextView(context).apply {
            text = "Hot Color"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11f
            setPadding(0, dp(6), 0, dp(2))
        })
        val hotScroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
        val hotRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        for (c in listOf(PieceColor.RED, PieceColor.ORANGE, PieceColor.YELLOW, PieceColor.GREEN, PieceColor.BLUE, PieceColor.PURPLE)) {
            val chip = makePanelChipButton(c.symbol, "#94A3B8", "Pilih warna Hot Color ${c.displayName}") {
                val cur = LiveCaptureSessionBus.state.value.effectiveParams.hotColor
                LiveCaptureSessionBus.setHotColor(if (cur == c) null else c)
            }
            hotColorChips[c] = chip
            hotRow.addView(chip)
        }
        hotScroll.addView(hotRow)
        koreksiTabContent.addView(hotScroll)

        // ROI nudge controls
        val nudgeRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        nudgeRow.addView(TextView(context).apply {
            text = "Geser ROI:"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11f
            setPadding(0, 0, dp(4), 0)
        })
        nudgeRow.addView(makePanelChipButton("↑", "#F1F5F9", "Geser ROI ke atas") { LiveCaptureSessionBus.nudgeRoi(0f, -0.015f) })
        nudgeRow.addView(makePanelChipButton("↓", "#F1F5F9", "Geser ROI ke bawah") { LiveCaptureSessionBus.nudgeRoi(0f, 0.015f) })
        nudgeRow.addView(makePanelChipButton("←", "#F1F5F9", "Geser ROI ke kiri") { LiveCaptureSessionBus.nudgeRoi(-0.015f, 0f) })
        nudgeRow.addView(makePanelChipButton("→", "#F1F5F9", "Geser ROI ke kanan") { LiveCaptureSessionBus.nudgeRoi(0.015f, 0f) })
        koreksiTabContent.addView(nudgeRow)

        panelContainer.addView(koreksiTabContent)
        addView(panelScrollView)
    }

    private fun openOrToggleTab(tabIndex: Int) {
        val st = LiveCaptureSessionBus.state.value
        if (!st.isScorePanelExpanded) {
            LiveCaptureSessionBus.setActiveOverlayTab(tabIndex)
            onPanelToggled()
        } else if (st.activeOverlayTab != tabIndex) {
            LiveCaptureSessionBus.setActiveOverlayTab(tabIndex)
        } else {
            onPanelToggled()
        }
    }

    private fun handleDragTouch(event: MotionEvent, onTap: (() -> Unit)? = null): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchRawX = event.rawX
                lastTouchRawY = event.rawY
                dragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - lastTouchRawX
                val dy = event.rawY - lastTouchRawY
                if (abs(dx) > 6f || abs(dy) > 6f) dragging = true
                if (dragging) {
                    onDragMoved(dx, dy)
                    lastTouchRawX = event.rawX
                    lastTouchRawY = event.rawY
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (dragging) {
                    onDragFinished()
                } else {
                    onTap?.invoke()
                }
                dragging = false
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (dragging) onDragFinished()
                dragging = false
                return true
            }
        }
        return false
    }

    private fun makeBarButton(label: String, textHex: String, desc: String, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            setTextColor(Color.parseColor(textHex))
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            minHeight = dp(48)
            minWidth = dp(48)
            setPadding(dp(4), dp(6), dp(4), dp(6))
            background = pillBg("#212834", "#2E3746", 10f)
            contentDescription = desc
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(1)
                marginEnd = dp(1)
            }
            setOnClickListener { onClick() }
        }

    private fun makePanelChipButton(label: String, textHex: String, desc: String, onClick: () -> Unit): TextView =
        makeBarButton(label, textHex, desc, onClick).apply {
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(3)
                marginEnd = dp(3)
            }
        }

    private fun makeTabButton(label: String, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            minHeight = dp(48)
            minWidth = dp(48)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            contentDescription = "Tab $label"
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { onClick() }
        }

    private fun weightedRowLp(): LayoutParams =
        LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(3)
            marginEnd = dp(3)
        }

    private fun addStepperRow(
        parent: LinearLayout,
        label: String,
        onMinus: () -> Unit,
        onPlus: () -> Unit
    ): Triple<LinearLayout, TextView, TextView> {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(2))
        }
        val title = TextView(context).apply {
            text = label
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
            layoutParams = LayoutParams(dp(64), LayoutParams.WRAP_CONTENT)
        }
        val valueTv = TextView(context).apply {
            setTextColor(Color.parseColor("#F1F5F9"))
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        val minusBtn = makePanelChipButton("−", "#F1F5F9", "Kurangi $label", onMinus)
        val plusBtn = makePanelChipButton("+", "#38BDF8", "Tambah $label", onPlus)
        row.addView(title)
        row.addView(minusBtn)
        row.addView(valueTv)
        row.addView(plusBtn)
        parent.addView(row)
        return Triple(row, title, valueTv)
    }

    fun render(state: LiveCaptureState, config: LiveCaptureConfig) {
        val p = state.effectiveParams
        val strategy = StrategyProfileResolver.resolve(config.mode, p)
        isCurrentModeHp = strategy.isHpMode

        // Apply user-configured overlay bar scale while strictly keeping >= 48dp touch targets
        val targetScale = config.overlayBarScale.coerceIn(0.85f, 1.25f)
        if (kotlin.math.abs(targetScale - lastAppliedBarScale) > 0.01f) {
            lastAppliedBarScale = targetScale
            val scaledTextSp = (11f * targetScale).coerceIn(9.5f, 14f)
            val scaledPadH = dp((4 * targetScale).toInt().coerceIn(2, 10))
            val scaledPadV = dp((6 * targetScale).toInt().coerceIn(4, 10))
            for (btn in listOf(pauseBtn, peekBtn, modeBtn, boosterBadgeBtn, stopBtn)) {
                btn.textSize = scaledTextSp
                btn.minHeight = dp(48)
                btn.minWidth = dp(48)
                btn.setPadding(scaledPadH, scaledPadV, scaledPadH, scaledPadV)
            }
            modeBtn.maxWidth = dp((74 * targetScale).toInt().coerceIn(62, 105))
            boosterBadgeBtn.maxWidth = dp((76 * targetScale).toInt().coerceIn(64, 108))
            miniCapsuleText.textSize = (11.5f * targetScale).coerceIn(10f, 14.5f)
        }

        // Bar vs Mini-capsule toggle
        barContainer.visibility = if (state.isBarMinimized) View.GONE else View.VISIBLE
        miniCapsuleContainer.visibility = if (state.isBarMinimized) View.VISIBLE else View.GONE

        // 5 Bar buttons
        pauseBtn.text = if (state.isPaused) "Lanjut" else "Jeda"
        pauseBtn.setTextColor(Color.parseColor(if (state.isPaused) "#FBBF24" else "#38BDF8"))
        peekBtn.text = if (state.isMarkerHidden) "Intip*" else "Intip"
        if (state.isMarkerHidden) {
            peekBtn.setTextColor(Color.parseColor("#0E1116"))
            peekBtn.background = pillBg("#FBBF24", "#FBBF24", 10f)
        } else {
            peekBtn.setTextColor(Color.parseColor("#F1F5F9"))
            peekBtn.background = pillBg("#212834", "#2E3746", 10f)
        }

        val lockIcon = when {
            state.isAutoModePinned -> "📌"
            state.matchLockPhase == MatchLockPhase.HARD_LOCKED -> "🔒"
            state.matchLockPhase == MatchLockPhase.PROVISIONAL -> "⏳"
            state.modeClassification?.status == ModeConfidenceStatus.CONFIDENT -> "✓"
            state.modeClassification?.status == ModeConfidenceStatus.PERKIRAAN -> "~"
            else -> ""
        }
        modeBtn.text = "${strategy.officialMode.displayName}${if (lockIcon.isNotEmpty()) " $lockIcon" else ""}"

        val recEval = state.lastEvaluation as? EvaluationResult.Recommendations
        val deadEval = state.lastEvaluation as? EvaluationResult.DeadBoard
        val timing = recEval?.timingAdvice
        val perkAdvice = recEval?.perkAdvice ?: deadEval?.perkAdvice

        // Booster/Perk signal badge on button #4
        var badgeLabel = "Tahan"
        if (state.isNonGameHidden) {
            badgeLabel = "Lobi"
            boosterBadgeBtn.text = badgeLabel
            boosterBadgeBtn.setTextColor(Color.parseColor("#94A3B8"))
            boosterBadgeBtn.background = pillBg("#212834", "#2E3746", 10f)
        } else if (state.status == CaptureStatus.OPPONENT_TURN) {
            badgeLabel = "Lawan"
            boosterBadgeBtn.text = badgeLabel
            boosterBadgeBtn.setTextColor(Color.parseColor("#FB923C"))
            boosterBadgeBtn.background = pillBg("#2C1D15", "#FB923C", 10f)
        } else if (perkAdvice != null && (perkAdvice.useBeforePrimarySwap || deadEval != null) && timing?.actionKind != BoosterActionKind.ACTIVATE_NOW) {
            badgeLabel = perkAdvice.shortBadge
            boosterBadgeBtn.text = badgeLabel
            boosterBadgeBtn.setTextColor(Color.parseColor("#0E1116"))
            boosterBadgeBtn.background = pillBg("#A78BFA", "#A78BFA", 10f)
        } else if (timing != null) {
            badgeLabel = timing.pillLabel
            boosterBadgeBtn.text = badgeLabel
            when (timing.actionKind) {
                BoosterActionKind.ACTIVATE_NOW -> {
                    boosterBadgeBtn.setTextColor(Color.parseColor("#0E1116"))
                    boosterBadgeBtn.background = pillBg("#34D399", "#34D399", 10f)
                }
                BoosterActionKind.HOLD_AFTER_MOVE -> {
                    boosterBadgeBtn.setTextColor(Color.parseColor("#A78BFA"))
                    boosterBadgeBtn.background = pillBg("#251D3A", "#A78BFA", 10f)
                }
                BoosterActionKind.HOLD_TIMER_OR_CAP,
                BoosterActionKind.LOCKED_OUT -> {
                    boosterBadgeBtn.setTextColor(Color.parseColor("#FB923C"))
                    boosterBadgeBtn.background = pillBg("#2C1D15", "#FB923C", 10f)
                }
                BoosterActionKind.HOLD_CHARGING -> {
                    boosterBadgeBtn.setTextColor(Color.parseColor("#FBBF24"))
                    boosterBadgeBtn.background = pillBg("#212834", "#FBBF24", 10f)
                }
            }
        } else {
            badgeLabel = when {
                p.isBoosterReady -> "Siap!"
                p.boosterChargeCurrent != null && p.boosterChargeTarget != null -> "Tahan ${p.boosterChargeCurrent}/${p.boosterChargeTarget}"
                else -> "Tahan"
            }
            boosterBadgeBtn.text = badgeLabel
            boosterBadgeBtn.setTextColor(Color.parseColor(if (p.isBoosterReady) "#34D399" else "#FBBF24"))
            boosterBadgeBtn.background = pillBg("#212834", if (p.isBoosterReady) "#34D399" else "#2E3746", 10f)
        }

        // Update Mini Capsule label
        miniCapsuleText.text = "⋮⋮ ${if (lockIcon.isNotEmpty()) "$lockIcon " else ""}${strategy.officialMode.displayName} • $badgeLabel"

        // 3-second confirmation toast banner
        val nowMs = System.currentTimeMillis()
        val toastVisible = !state.matchLockToastText.isNullOrBlank() &&
            (state.matchLockToastUntilMs == 0L || nowMs <= state.matchLockToastUntilMs)
        lockToastBanner.visibility = if (toastVisible) View.VISIBLE else View.GONE
        if (toastVisible) {
            lockToastText.text = state.matchLockToastText
        }

        // Expandable 2-Tab Panel visibility & tab state
        panelScrollView.visibility = if (state.isScorePanelExpanded && !state.isBarMinimized) View.VISIBLE else View.GONE
        val isKoreksiTab = state.activeOverlayTab == 1
        strategiTabContent.visibility = if (isKoreksiTab) View.GONE else View.VISIBLE
        koreksiTabContent.visibility = if (isKoreksiTab) View.VISIBLE else View.GONE

        if (isKoreksiTab) {
            tabKoreksiBtn.setTextColor(Color.parseColor("#0E1116"))
            tabKoreksiBtn.background = pillBg("#38BDF8", "#38BDF8", 10f)
            tabStrategiBtn.setTextColor(Color.parseColor("#94A3B8"))
            tabStrategiBtn.background = pillBg("#0E1116", "#0E1116", 10f)
        } else {
            tabStrategiBtn.setTextColor(Color.parseColor("#0E1116"))
            tabStrategiBtn.background = pillBg("#38BDF8", "#38BDF8", 10f)
            tabKoreksiBtn.setTextColor(Color.parseColor("#94A3B8"))
            tabKoreksiBtn.background = pillBg("#0E1116", "#0E1116", 10f)
        }

        barContainer.alpha = if (state.isNonGameHidden) 0.55f else 1.0f

        // ─── POPULATE TAB 0: STRATEGI ───
        val best = state.primaryRecommendation
        bestSummaryText.text = when {
            state.isNonGameHidden -> "Menunggu layar game..."
            state.status == CaptureStatus.OPPONENT_TURN -> "⏳ Menunggu giliran lawan selesai..."
            best != null -> {
                val evText = best.pointsEv?.let { " • ~%.0f pt".format(it) } ?: ""
                val badge = if (best.badgeTag.isNotEmpty()) " [${best.badgeTag}]" else ""
                val reason = best.reasons.firstOrNull() ?: "Evaluasi papan terbaik"
                val chain = buildString {
                    append("Pasti ${best.simulation.guaranteedCascadeWaves} gel.")
                    val chance = best.extraCascadeProbability
                    if (chance != null) {
                        append(" • rantai %.0f%%".format(chance * 100.0))
                    }
                    if (best.chainDepthMean != null) {
                        append(" • rata %.1f".format(best.chainDepthMean))
                    }
                }
                val boosterTarget = recEval?.boosterTarget
                val timingLine = timing?.let { "${it.shortChip} — ${it.detail}" }
                val perkLine = perkAdvice?.let { "Perk ${it.perkName}: ${it.detail}" }
                val bTargetTag = boosterTarget?.shortLabel?.takeIf { it.isNotBlank() } ?: "Booster"
                val sequenceLine = when {
                    perkAdvice != null && perkAdvice.useBeforePrimarySwap ->
                        "Urutan: 1) Pakai ${perkAdvice.perkName} → 2) Geser ${best.swap.directionLabel()}"
                    timing?.actionKind == BoosterActionKind.ACTIVATE_NOW ->
                        "Urutan: 1) Aktifkan $bTargetTag → 2) Geser ${best.swap.directionLabel()}"
                    timing?.actionKind == BoosterActionKind.HOLD_AFTER_MOVE ->
                        "Urutan: 1) Geser ${best.swap.directionLabel()} → 2) Aktifkan $bTargetTag"
                    boosterTarget?.missingRequirementWarning != null ->
                        "Booster: ${boosterTarget.missingRequirementWarning}"
                    else -> null
                }
                val oppWarning = if (
                    strategy.isPvpOpponentActive &&
                    (best.pvpDenialPenalty >= 20.0 || best.reasons.any { it.contains("balasan lawan", ignoreCase = true) })
                ) {
                    "⚠ Waspada: membuka peluang balasan besar ke lawan"
                } else null
                val moveSaverLine = when {
                    strategy.hasMoveLimit && best.netMoveCost == 0 ->
                        "✓ Hemat langkah (0 netto — giliran tetap milikmu)"
                    strategy.hasMoveLimit && p.movesRemaining != null && p.movesRemaining <= 3 ->
                        "⏱ Sisa ${p.movesRemaining} langkah — utamakan combo atau poin pasti"
                    else -> null
                }
                buildString {
                    append("Pilihan Utama: ${best.swap.directionLabel()}$badge$evText\n$reason\n$chain")
                    if (sequenceLine != null) append("\n$sequenceLine")
                    if (moveSaverLine != null) append("\n$moveSaverLine")
                    if (oppWarning != null) append("\n$oppWarning")
                    if (timingLine != null) append("\n$timingLine")
                    if (perkLine != null) append("\n$perkLine")
                }
            }
            deadEval != null -> buildString {
                append(deadEval.message)
                deadEval.boosterTarget?.let { bt ->
                    append("\nBooster: ${bt.shortLabel} — ${bt.detailReason}")
                }
                perkAdvice?.let { pa ->
                    append("\nPerk ${pa.perkName}: ${pa.detail}")
                }
            }
            else -> "Pilihan Utama: ${state.statusLine}"
        }

        val modSummary = if (strategy.effectiveModifiers.isEmpty()) {
            "Tanpa Mod"
        } else {
            strategy.effectiveModifiers.joinToString(", ") { mod ->
                OfficialModifierCatalog.findById(mod)?.displayName ?: mod.displayName
            }
        }
        val boosterEntry = p.activeBoosterId?.let { BoosterCatalog.findById(it) }
        val boosterName = boosterEntry?.name ?: p.boosterTierHint?.let { "Auto (${it.displayName})" } ?: "-"
        val chargeTag = when {
            p.isBoosterReady -> "Siap"
            p.boosterChargeCurrent != null && p.boosterChargeTarget != null -> "${p.boosterChargeCurrent}/${p.boosterChargeTarget}"
            else -> "?"
        }
        val p1Entry = p.selectedPerkIds?.first?.let { PerkCatalog.findById(it) }
        val p2Entry = p.selectedPerkIds?.second?.let { PerkCatalog.findById(it) }
        val p1Name = p1Entry?.shortName ?: p.selectedPerkIds?.first ?: "-"
        val p2Name = p2Entry?.shortName ?: p.selectedPerkIds?.second ?: "-"
        val s1 = if (p.perk1Available) "Aktif" else "Terpakai"
        val s2 = if (p.perk2Available) "Aktif" else "Terpakai"
        val perkSummary = if (p.selectedPerkIds != null) "$p1Name [$s1] + $p2Name [$s2]" else "-"

        val phaseTag = when {
            state.isAutoModePinned -> "📌 Manual"
            state.matchLockPhase == MatchLockPhase.HARD_LOCKED -> "🔒 Terkunci"
            state.matchLockPhase == MatchLockPhase.PROVISIONAL -> "⏳ Kalibrasi Awal"
            else -> state.modeClassification?.let { "${it.status.badgeLabel} ${it.confidencePercent}%" } ?: "Auto"
        }
        val loadoutLine = recEval?.loadoutSummary ?: strategy.strategySummaryTag
        activeSetupText.text = "${strategy.officialMode.displayName} [$phaseTag] • $modSummary\nBooster: $boosterName ($chargeTag)\nPerk: $perkSummary\nStrategi: $loadoutLine"

        telemetryLineText.text = buildString {
            state.engineTelemetry?.let { append("${it.presetLabel} • ${it.summaryText}") }
                ?: append("Termal: ${state.thermalLevel.label}")
        }
        setupWarningText.visibility = if (state.wizardBaselineHash != null && state.setupChangedInOverlay) View.VISIBLE else View.GONE
        singleAppNoticeText.visibility = if (state.status == CaptureStatus.BLOCKED_SECURE || state.statusLine.contains("hitam", ignoreCase = true) || state.statusLine.contains("terlindungi", ignoreCase = true)) View.VISIBLE else View.GONE

        val locks = state.hudLocks
        movesValueText.text = "${p.movesRemaining ?: "-"} [${p.movesSource.badge}]${if (locks.movesLocked) " 🔒" else ""}"
        scoreValueText.text = "${p.currentScore}${p.targetScore?.let { "/$it" } ?: ""}${if (locks.scoreLocked) " 🔒" else ""}"
        val showOppRow = strategy.isHpMode || strategy.isPvpOpponentActive || p.opponentScore != null
        oppRow.visibility = if (showOppRow) View.VISIBLE else View.GONE
        if (strategy.isHpMode) {
            oppTitleText.text = "HP"
            oppScoreValueText.text = "${p.playerHp ?: "-"}/${p.opponentHp ?: "-"}${if (locks.hpLocked) " 🔒" else ""}"
        } else {
            oppTitleText.text = "Lawan"
            oppScoreValueText.text = "${p.opponentScore ?: "-"}${if (locks.opponentScoreLocked) " 🔒" else ""}"
        }
        val isCosmic = strategy.effectiveModeId == "cosmic_rush"
        timerTitleText.text = if (isCosmic) "Oksigen" else "Timer"
        val shownSec = if (isCosmic) (p.oxygenSeconds ?: p.turnSecondsRemaining) else p.turnSecondsRemaining
        timerValueText.text = "${shownSec ?: "-"}d${if (locks.timerLocked) " 🔒" else ""}"

        if (locks.anyLocked) {
            lockHintText.visibility = View.VISIBLE
            lockHintText.text = "Kunci angka HUD aktif (otomatis dilepas saat match baru)"
        } else {
            lockHintText.visibility = View.GONE
        }

        boosterReadyBtn.setTextColor(Color.parseColor(if (p.isBoosterReady) "#34D399" else "#94A3B8"))
        boosterReadyBtn.text = if (p.isBoosterReady) "Booster ✓" else "Booster"

        // ─── POPULATE TAB 1: KOREKSI ───
        val frozen = state.isBoardFrozenForCorrection
        val frozenBoard = state.lastCapturedBoard
        val uncertainCount = if (frozen) LiveCaptureSessionBus.uncertainCellsOf(frozenBoard, state.lastAnalysisDetails).size else 0
        freezeBoardBtn.text = if (frozen) "❄ Beku" else "❄ Bekukan"
        freezeBoardBtn.setTextColor(Color.parseColor(if (frozen) "#0E1116" else "#FB923C"))
        freezeBoardBtn.background = pillBg(if (frozen) "#FB923C" else "#212834", "#FB923C", 10f)
        nextUncertainBtn.visibility = if (frozen && uncertainCount > 0) View.VISIBLE else View.GONE
        nextUncertainBtn.text = "↷ Sel ? ($uncertainCount)"
        unfreezeContinueBtn.visibility = if (frozen) View.VISIBLE else View.GONE

        val selCell = state.selectedOverlayCell
        frozenHintText.text = when {
            frozen && frozenBoard == null -> "Belum ada papan tertangkap. Lanjutkan lalu tunggu papan terlihat."
            frozen && selCell != null && uncertainCount > 0 ->
                "Sel (${selCell.row + 1},${selCell.col + 1}) dipilih • sisa $uncertainCount kurang yakin:"
            frozen && selCell != null ->
                "Sel (${selCell.row + 1},${selCell.col + 1}) dipilih — pilih warna asli:"
            frozen && uncertainCount == 0 ->
                "Semua sel yakin — ketuk Lanjut atau ketuk sel mana saja untuk ubah."
            frozen -> "Ketuk sel untuk koreksi warna (bingkai oranye = kurang yakin)."
            else -> "Bekukan papan untuk koreksi warna sel tanpa keluar game."
        }
        frozenHintText.setTextColor(Color.parseColor(if (frozen) "#FBBF24" else "#94A3B8"))

        val showGrid = frozen && frozenBoard != null
        frozenGridScroll.visibility = if (showGrid) View.VISIBLE else View.GONE
        frozenColorScroll.visibility = if (showGrid && selCell != null) View.VISIBLE else View.GONE
        if (frozen && frozenBoard != null) {
            val useAssist = state.activeProfile == ColorProfileKind.ASSIST
            val detailsMap = state.lastAnalysisDetails.associateBy { it.coord }
            val uncertainHash = state.lastAnalysisDetails.count {
                it.content is CellContent.Unknown ||
                    (it.content as? CellContent.ColorPiece)?.uncertainKind == true ||
                    it.confidence < 0.72f
            }
            val key = frozenBoard.signature() * 31L +
                (selCell?.let { (it.row + 1) * 17L + (it.col + 1) } ?: 0L) * 7L +
                uncertainHash * 13L +
                (if (useAssist) 1L else 0L)
            if (key != lastFrozenRenderKey) {
                lastFrozenRenderKey = key
                frozenGridContainer.removeAllViews()
                for (r in 0 until frozenBoard.rows) {
                    val rowView = LinearLayout(context).apply {
                        orientation = HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    for (c in 0 until frozenBoard.cols) {
                        val coord = CellCoord(r, c)
                        val content = frozenBoard.cellAt(r, c)
                        val info = detailsMap[coord]
                        val isUncertain = info?.let {
                            it.content is CellContent.Unknown ||
                                (it.content as? CellContent.ColorPiece)?.uncertainKind == true ||
                                it.confidence < 0.72f
                        } ?: (content is CellContent.Unknown)
                        val isSelected = selCell == coord
                        val pieceColor = when (content) {
                            is CellContent.ColorPiece -> content.color
                            is CellContent.SpecialPiece -> content.baseColor
                            else -> null
                        }
                        val fillInt = pieceColor?.previewArgb(useAssist)?.toInt() ?: Color.parseColor("#2A3240")
                        val label = when (content) {
                            is CellContent.ColorPiece -> content.color.symbol
                            is CellContent.SpecialPiece -> content.type.shortCode
                            CellContent.Empty -> "·"
                            CellContent.Unknown -> "?"
                        }
                        val textHex = when (pieceColor) {
                            PieceColor.YELLOW, PieceColor.WHITE, PieceColor.ORANGE -> "#0E1116"
                            else -> "#F8FAFC"
                        }
                        val strokeHex = when {
                            isSelected -> "#38BDF8"
                            isUncertain -> "#FB923C"
                            else -> "#0E1116"
                        }
                        val strokeW = if (isSelected || isUncertain) dp(2) else dp(1)
                        val cellTv = TextView(context).apply {
                            text = label
                            setTextColor(Color.parseColor(textHex))
                            textSize = 11f
                            typeface = Typeface.DEFAULT_BOLD
                            gravity = Gravity.CENTER
                            minWidth = dp(48)
                            minHeight = dp(48)
                            background = GradientDrawable().apply {
                                setColor(fillInt)
                                setStroke(strokeW, Color.parseColor(strokeHex))
                                cornerRadius = 6f * density
                            }
                            contentDescription = "Sel baris ${r + 1} kolom ${c + 1}: $label"
                            layoutParams = LayoutParams(dp(48), dp(48)).apply {
                                setMargins(dp(1), dp(1), dp(1), dp(1))
                            }
                            setOnClickListener {
                                LiveCaptureSessionBus.selectOverlayCell(coord)
                            }
                        }
                        rowView.addView(cellTv)
                    }
                    frozenGridContainer.addView(rowView)
                }
            }
            for ((color, btn) in frozenColorButtons) {
                val fill = color.previewArgb(useAssist).toInt()
                val textHex = when (color) {
                    PieceColor.YELLOW, PieceColor.WHITE, PieceColor.ORANGE -> "#0E1116"
                    else -> "#F8FAFC"
                }
                btn.setTextColor(Color.parseColor(textHex))
                btn.background = GradientDrawable().apply {
                    setColor(fill)
                    setStroke(dp(1), Color.parseColor("#F1F5F9"))
                    cornerRadius = 10f * density
                }
            }
        } else {
            lastFrozenRenderKey = 0L
        }

        lockStatusSummaryText.text = when (state.matchLockPhase) {
            MatchLockPhase.HARD_LOCKED -> "🔒 Konteks match terkunci: ${strategy.officialMode.displayName}"
            MatchLockPhase.PROVISIONAL -> "⏳ Fase awal match — memantapkan deteksi..."
            MatchLockPhase.UNLOCKED -> "🔓 Bebas: memindai lobi/papan"
        }
        cycleModeBtn.text = "Mode: ${strategy.officialMode.displayName}"
        cycleBoosterBtn.text = "Bst: ${boosterEntry?.shortName ?: "Auto"}"
        cyclePerk1Btn.text = "P1: $p1Name"
        cyclePerk2Btn.text = "P2: $p2Name"

        togglePerk1AvailBtn.text = "P1: $s1"
        togglePerk1AvailBtn.setTextColor(Color.parseColor(if (p.perk1Available) "#0E1116" else "#FB923C"))
        togglePerk1AvailBtn.background = pillBg(if (p.perk1Available) "#34D399" else "#2C1D15", if (p.perk1Available) "#34D399" else "#FB923C", 10f)

        togglePerk2AvailBtn.text = "P2: $s2"
        togglePerk2AvailBtn.setTextColor(Color.parseColor(if (p.perk2Available) "#0E1116" else "#FB923C"))
        togglePerk2AvailBtn.background = pillBg(if (p.perk2Available) "#34D399" else "#2C1D15", if (p.perk2Available) "#34D399" else "#FB923C", 10f)

        resetAutoBtn.visibility = if (state.isAutoModePinned || state.isAutoLoadoutPinned) View.VISIBLE else View.GONE

        val confSuffix = if (state.roiConfidence > 0) " • ${state.roiConfidence}%" else ""
        roiStatusText.text = "ROI: ${state.roiTrackingStatus.label}$confSuffix (${config.rows}×${config.cols})"
        roiStatusText.setTextColor(
            Color.parseColor(
                when (state.roiTrackingStatus) {
                    RoiTrackingStatus.LOCKED -> "#38BDF8"
                    RoiTrackingStatus.MANUAL -> "#CBD5E1"
                    else -> "#FBBF24"
                }
            )
        )

        autoTrackBtn.text = if (config.autoTrackRoiEnabled) "Auto ROI ✓" else "Auto: OFF"
        autoTrackBtn.setTextColor(Color.parseColor(if (config.autoTrackRoiEnabled) "#0E1116" else "#FBBF24"))
        autoTrackBtn.background = pillBg(if (config.autoTrackRoiEnabled) "#38BDF8" else "#212834", "#2E3746", 10f)

        roiGridBtn.text = if (config.showCalibrationOverlay) "Grid ✓" else "Grid"
        roiGridBtn.setTextColor(Color.parseColor(if (config.showCalibrationOverlay) "#0E1116" else "#94A3B8"))
        roiGridBtn.background = pillBg(if (config.showCalibrationOverlay) "#38BDF8" else "#212834", "#2E3746", 10f)

        val mushroomsActive = p.isMushrooms()
        mushroomsChip.text = if (mushroomsActive) "Jamur ✓" else "Jamur"
        mushroomsChip.setTextColor(Color.parseColor(if (mushroomsActive) "#0E1116" else "#94A3B8"))
        mushroomsChip.background = pillBg(if (mushroomsActive) "#FBBF24" else "#212834", "#2E3746", 10f)

        for ((mut, view) in mutationChips) {
            val active = mut in p.activeMutations
            view.setTextColor(Color.parseColor(if (active) "#0E1116" else "#94A3B8"))
            view.background = pillBg(if (active) "#38BDF8" else "#212834", "#2E3746", 10f)
        }
        for ((color, view) in hotColorChips) {
            val active = p.hotColor == color
            view.setTextColor(Color.parseColor(if (active) "#0E1116" else "#F1F5F9"))
            view.background = pillBg(if (active) "#FBBF24" else "#212834", "#2E3746", 10f)
        }
    }

    private fun pillBg(fillHex: String, strokeHex: String, radiusDp: Float): GradientDrawable =
        GradientDrawable().apply {
            setColor(Color.parseColor(fillHex))
            setStroke(dp(1), Color.parseColor(strokeHex))
            cornerRadius = radiusDp * density
        }
}
