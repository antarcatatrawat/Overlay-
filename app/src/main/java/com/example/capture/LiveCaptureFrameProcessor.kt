package com.example.capture

import android.graphics.Bitmap
import android.util.Log
import com.example.engine.BoosterTargetHysteresis
import com.example.engine.EvaluationResult
import com.example.engine.RecommendationEngineV2
import com.example.engine.RefillDistribution
import com.example.engine.StrategyProfileResolver
import com.example.model.AutoLoopState
import com.example.model.CalibrationSnapshot
import com.example.model.CalibrationStore
import com.example.model.EngineSpeedPreset
import com.example.model.GameMode
import com.example.model.HapticCue
import com.example.model.KillSwitchConfig
import com.example.model.ModifierId
import com.example.model.PieceColor
import com.example.model.ThermalLevel
import com.example.vision.AutoBoardCalibrator
import com.example.vision.BoardSampler
import com.example.vision.NormalizedRoi
import com.example.vision.OnlineCalibrator
import com.example.vision.RoiTracker
import com.example.vision.RoiTrackingStatus

/**
 * Pure hard-gate preventing recommendation evaluation or publishing whenever the
 * screen is hidden/non-game, opponent turn is active, moves == 0, or paused.
 */
internal fun isHardBlockedForEvaluation(
    isNonGameHidden: Boolean,
    isOpponentTurn: Boolean,
    movesRemaining: Int?,
    isPaused: Boolean,
    isFrozenForCorrection: Boolean
): Boolean {
    if (isNonGameHidden) return true
    if (isOpponentTurn) return true
    if (movesRemaining == 0) return true
    if (isPaused && !isFrozenForCorrection) return true
    return false
}

internal fun canTriggerForceRecalcOnNullFrame(state: LiveCaptureState): Boolean {
    if (state.lastCapturedBoard == null) return false
    if (state.status == CaptureStatus.OPPONENT_TURN || state.status == CaptureStatus.BLOCKED_SECURE) {
        return false
    }
    if (state.isServiceRunning && !state.autoLoopState.isOverlayAllowed) return false
    return !isHardBlockedForEvaluation(
        isNonGameHidden = state.isNonGameHidden,
        isOpponentTurn = state.status == CaptureStatus.OPPONENT_TURN,
        movesRemaining = state.effectiveParams.movesRemaining,
        isPaused = state.isPaused,
        isFrozenForCorrection = state.isBoardFrozenForCorrection
    )
}

/**
 * Processes captured RGBA frames: Auto-ROI tracking, BoardSampler, stability &
 * non-game visibility detection, hard opponent-turn gate, and Engine v2 execution.
 */
internal class LiveCaptureFrameProcessor(
    private val store: CalibrationStore,
    private val autoLoop: AutoLoopController,
    private val isStopHandled: () -> Boolean
) {
    private val stabilityTracker = BoardStabilityTracker()
    private val recStabilizer = OverlayRecommendationStabilizer()
    private val roiTracker = RoiTracker()
    val onlineCalibrator = OnlineCalibrator()

    private var lastCalibrateTimeMs: Long = 0L
    private var lastCalibrationVersion: Long = 0L
    private var lastObservedAutoTrack: Boolean = true
    private var lastObservedManualRoi: NormalizedRoi? = null
    private var lastFrameDigest: Long = 0L
    private var lastUnknownRatio: Float = 0f
    private var lastDecisionWasLobby: Boolean = false
    private var boardUnstableGraceStreak: Int = 0
    private var reusablePixels: IntArray? = null

    fun initFromSnapshot(snap: CalibrationSnapshot, initialRoi: NormalizedRoi) {
        roiTracker.reset(initialRoi)
        if (!snap.autoTrackRoiEnabled) {
            roiTracker.syncManualRoi(initialRoi, snap.boardRows, snap.boardCols)
        }
        onlineCalibrator.loadFrom(snap.normalPrototypes, snap.assistPrototypes)
    }

    fun resetForResize(resRoi: NormalizedRoi) {
        reusablePixels = null
        lastFrameDigest = 0L
        roiTracker.reset(resRoi)
    }

    fun invalidateDigest() {
        lastFrameDigest = 0L
    }

    fun clearSessionState() {
        reusablePixels = null
        lastFrameDigest = 0L
        lastUnknownRatio = 0f
        lastDecisionWasLobby = false
        boardUnstableGraceStreak = 0
        stabilityTracker.reset()
        recStabilizer.reset()
    }

    suspend fun processFrame(
        frame: Bitmap,
        cfg: LiveCaptureConfig,
        st: LiveCaptureState,
        screenW: Int,
        screenH: Int,
        hudCoordinator: LiveCaptureHudCoordinator,
        onHapticCue: (HapticCue) -> Unit
    ) {
        val w = frame.width
        val h = frame.height
        if (w < 120 || h < 120) return

        val required = w * h
        val pixels = reusablePixels?.takeIf { it.size == required }
            ?: IntArray(required).also { reusablePixels = it }
        frame.getPixels(pixels, 0, w, 0, 0, w, h)

        val nowMs = System.currentTimeMillis()
        val mask = st.controlWindowRect
        val isVeryDark = computeAvgLuma(pixels, w, h) < 0.03f
        val digest = computeFullFrameDigest(pixels, w, h, cfg, mask)

        var activeRoi = cfg.roi.clamped()
        var activeRows = cfg.rows
        var activeCols = cfg.cols
        val forceRecal = st.recalibrateTrigger != 0L

        if (cfg.calibrationVersion != lastCalibrationVersion) {
            lastCalibrationVersion = cfg.calibrationVersion
            val snap = store.load()
            onlineCalibrator.loadFrom(snap.normalPrototypes, snap.assistPrototypes)
            lastFrameDigest = 0L
        }

        if (cfg.autoTrackRoiEnabled != lastObservedAutoTrack ||
            (!cfg.autoTrackRoiEnabled && cfg.roi != lastObservedManualRoi)
        ) {
            lastObservedAutoTrack = cfg.autoTrackRoiEnabled
            lastObservedManualRoi = if (!cfg.autoTrackRoiEnabled) cfg.roi else null
            store.update { snap ->
                snap.copy(
                    autoTrackRoiEnabled = cfg.autoTrackRoiEnabled,
                    roiPortrait = if (!cfg.autoTrackRoiEnabled) cfg.roi else snap.roiPortrait,
                    pipStrip = if (!cfg.autoTrackRoiEnabled) cfg.pipStrip else snap.pipStrip
                )
            }
        }

        if (hudCoordinator.syncManualTriggers(st, nowMs)) {
            lastFrameDigest = 0L
        }

        if (forceRecal) {
            roiTracker.reset(activeRoi)
            stabilityTracker.reset()
            recStabilizer.reset()
            hudCoordinator.resetForRecalibrate(nowMs)
            boardUnstableGraceStreak = 0
            lastDecisionWasLobby = false
        }

        val calIntervalMs = when (st.thermalLevel) {
            ThermalLevel.NORMAL -> if (st.roiTrackingStatus == RoiTrackingStatus.LOCKED) 950L else 350L
            ThermalLevel.LIGHT -> if (st.roiTrackingStatus == RoiTrackingStatus.LOCKED) 1300L else 480L
            ThermalLevel.MODERATE -> if (st.roiTrackingStatus == RoiTrackingStatus.LOCKED) 1750L else 620L
            ThermalLevel.SEVERE -> if (st.roiTrackingStatus == RoiTrackingStatus.LOCKED) 2400L else 850L
        }
        val shouldRunAutoDetect = cfg.autoTrackRoiEnabled && (
            forceRecal ||
                st.roiTrackingStatus != RoiTrackingStatus.LOCKED ||
                (!st.isScorePanelExpanded && (lastUnknownRatio > 0.42f || (nowMs - lastCalibrateTimeMs) >= calIntervalMs))
            )

        val isSuperSizedMode = ModifierId.SUPER_SIZED in cfg.params.activeModifiers ||
            cfg.params.selectedOfficialModeId == "super_sized"
        val expectedGridDim = if (isSuperSizedMode) cfg.superSizedGridSize.coerceIn(8, 9) else 7
        val palette = PieceColor.defaultForSize(cfg.paletteSize)

        if (!cfg.autoTrackRoiEnabled) {
            activeRows = expectedGridDim
            activeCols = expectedGridDim
            roiTracker.syncManualRoi(activeRoi, activeRows, activeCols)
            if (st.roiTrackingStatus != RoiTrackingStatus.MANUAL) {
                LiveCaptureSessionBus.updateState {
                    it.copy(
                        roiTrackingStatus = RoiTrackingStatus.MANUAL,
                        roiReason = "Pelacakan otomatis dijeda (Manual)"
                    )
                }
            }
        } else if (shouldRunAutoDetect && !isVeryDark) {
            lastCalibrateTimeMs = nowMs
            val cal = AutoBoardCalibrator.calibrate(
                argbPixels = pixels,
                imageWidth = w,
                imageHeight = h,
                allowGridEstimation = false,
                activePalette = palette,
                excludeTopFrac = 0.08f,
                excludeRect = mask,
                expectedGridDim = expectedGridDim
            )
            val holdLimit = if (lastDecisionWasLobby) 3 else 8
            val decision = roiTracker.observe(
                result = cal,
                autoEnabled = true,
                nowMs = nowMs,
                holdMissLimit = holdLimit,
                expectedRows = expectedGridDim,
                expectedCols = expectedGridDim
            )
            activeRoi = decision.roi
            activeRows = expectedGridDim
            activeCols = expectedGridDim

            if (decision.roiShiftedSignificantly) {
                hudCoordinator.onRoiShifted()
                stabilityTracker.reset()
                recStabilizer.reset()
            }

            val roiChanged = decision.roi.maxEdgeDelta(cfg.roi) > 0.002f ||
                activeRows != cfg.rows || activeCols != cfg.cols ||
                decision.roiShiftedSignificantly
            if (roiChanged) {
                LiveCaptureSessionBus.updateConfig(preserveLiveParams = true) {
                    it.copy(
                        roi = activeRoi,
                        rows = activeRows,
                        cols = activeCols,
                        pipStrip = if (decision.roiShiftedSignificantly) null else it.pipStrip
                    )
                }
            }
            if (decision.shouldPersist) {
                val resKey = CalibrationSnapshot.resolutionKey(screenW, screenH)
                store.update { snap ->
                    val nextProfiles = snap.roiProfiles.toMutableMap().apply { put(resKey, activeRoi) }
                    snap.copy(
                        roiPortrait = activeRoi,
                        boardRows = activeRows,
                        boardCols = activeCols,
                        roiProfiles = nextProfiles,
                        autoTrackRoiEnabled = true
                    )
                }
            }
            LiveCaptureSessionBus.updateState { cur ->
                cur.copy(
                    roi = activeRoi,
                    roiTrackingStatus = decision.status,
                    roiConfidence = decision.confidence,
                    roiReason = decision.reason,
                    pipStrip = if (decision.roiShiftedSignificantly) null else cur.pipStrip,
                    recalibrateTrigger = if (forceRecal && cur.recalibrateTrigger == st.recalibrateTrigger) 0L else cur.recalibrateTrigger,
                    recommendations = if (decision.shouldClearRecommendations) emptyList() else cur.recommendations,
                    primaryRecommendation = if (decision.shouldClearRecommendations) null else cur.primaryRecommendation,
                    status = if (decision.shouldClearRecommendations) CaptureStatus.STABILIZING else cur.status,
                    statusLine = if (decision.shouldClearRecommendations) decision.reason else cur.statusLine
                )
            }
            if (decision.shouldClearRecommendations) {
                lastFrameDigest = digest
                return
            }
        } else if (forceRecal) {
            LiveCaptureSessionBus.updateState { cur ->
                if (cur.recalibrateTrigger == st.recalibrateTrigger) cur.copy(recalibrateTrigger = 0L) else cur
            }
        }

        val hudPass = hudCoordinator.runHudPass(
            frame = frame,
            pixels = pixels,
            w = w,
            h = h,
            cfg = cfg,
            st = st,
            activeRoi = activeRoi,
            activeRows = activeRows,
            activeCols = activeCols,
            isVeryDark = isVeryDark,
            lastUnknownRatio = lastUnknownRatio,
            lastDecisionWasLobby = lastDecisionWasLobby,
            nowMs = nowMs
        )
        if (hudPass.invalidatedBoardDigest) {
            lastFrameDigest = 0L
        }

        // Skip re-sampling unchanged frames if we already have stable recommendations and are not hard-blocked
        val hardBlockedPreSample = isHardBlockedForEvaluation(
            isNonGameHidden = st.isNonGameHidden,
            isOpponentTurn = hudPass.isOpponentTurnNow,
            movesRemaining = hudPass.guardedMovesForReadiness,
            isPaused = st.isPaused,
            isFrozenForCorrection = st.isBoardFrozenForCorrection
        )
        if (!hardBlockedPreSample &&
            lastFrameDigest != 0L &&
            digest == lastFrameDigest &&
            st.forceRecalcTrigger == 0L &&
            !forceRecal &&
            st.recommendations.isNotEmpty()
        ) {
            return
        }
        lastFrameDigest = digest

        val analysis = BoardSampler.analyzeGrid(
            argbPixels = pixels,
            imageWidth = w,
            imageHeight = h,
            roi = activeRoi,
            rows = activeRows,
            cols = activeCols,
            activePalette = hudPass.palette,
            normalPrototypes = onlineCalibrator.normalPrototypes(),
            assistPrototypes = onlineCalibrator.assistPrototypes(),
            assistOption = cfg.assistOption,
            currentProfile = st.activeProfile,
            enableSpecialDetector = cfg.killSwitch.enableSpecialDetector,
            detectMushrooms = hudPass.strategy.mushroomsEnabled || cfg.params.isMushrooms()
        )
        lastUnknownRatio = analysis.board.unknownRatio()
        hudCoordinator.lastObservedBoardColors = analysis.observedDistinctColors.takeIf { it in 5..7 }
        hudCoordinator.lastObservedMushrooms = analysis.detectedMushroomsCount > 0

        val decision = stabilityTracker.observeFrame(
            board = analysis.board,
            isVeryDarkFrame = isVeryDark,
            detectedProfile = analysis.detectedProfile,
            profileMargin = analysis.profileMargin
        )
        if (!decision.isLobbyOrMenu && lastDecisionWasLobby) {
            hudCoordinator.onTransitionedOutOfLobby(nowMs)
        }
        lastDecisionWasLobby = decision.isLobbyOrMenu

        if (decision.shouldAutoUnlockManualLocks) {
            LiveCaptureSessionBus.releaseAllLocks()
            hudCoordinator.onLobbyUnlockedReset()
        }

        if (decision.isBlockedOrBlack) {
            val darkSnap = autoLoop.onBlockedOrDarkFrame()
            LiveCaptureSessionBus.updateState {
                it.copy(
                    status = CaptureStatus.BLOCKED_SECURE,
                    autoLoopState = darkSnap.state,
                    statusLine = darkSnap.statusMessage,
                    lastErrorReason = "Layar hitam / dilindungi (FLAG_SECURE)",
                    recommendations = emptyList(),
                    primaryRecommendation = null,
                    forceRecalcTrigger = 0L
                )
            }
            return
        }

        val isGameLike = !decision.isLobbyOrMenu || lastUnknownRatio < 0.78f ||
            hudCoordinator.bannerMatchesGame(lastUnknownRatio)
        val visSnap = autoLoop.onFrameGameVisibility(isGameLike, cfg.killSwitch.enableAutoHideNonGame)

        val curParams = LiveCaptureSessionBus.state.value.effectiveParams
        if (!decision.isStable) boardUnstableGraceStreak++ else boardUnstableGraceStreak = 0
        val shimmerGrace = !decision.isStable &&
            boardUnstableGraceStreak < 2 &&
            !visSnap.isNonGameHidden &&
            !hudPass.isOpponentTurnNow &&
            !st.isPaused &&
            lastUnknownRatio <= 0.45f &&
            st.recommendations.isNotEmpty()
        if (shimmerGrace) {
            lastFrameDigest = 0L
            return
        }

        val readySnap = autoLoop.onFrameEvaluatedReadiness(
            boardSignature = analysis.board.signature(),
            unknownRatio = lastUnknownRatio,
            isBoardStable = decision.isStable,
            isOpponentTurn = hudPass.isOpponentTurnNow,
            isPaused = st.isPaused,
            movesRemaining = hudPass.guardedMovesForReadiness,
            currentScore = curParams.currentScore,
            boosterReady = st.loadoutDetection?.boosterReady ?: curParams.isBoosterReady,
            nowMs = nowMs
        )
        if (readySnap.isNewMatchDetected) {
            hudCoordinator.onNewMatchDetected()
        }
        readySnap.pendingHapticCue?.let { cue ->
            if (cfg.killSwitch.enableHapticTurnAlert) onHapticCue(cue)
            autoLoop.consumeHapticCue()
        }

        // HARD GATE (P0.3): Never bypass opponent turn, non-game hide, or L=0 even on forceRecalcTrigger
        val hardBlocked = isHardBlockedForEvaluation(
            isNonGameHidden = visSnap.isNonGameHidden,
            isOpponentTurn = hudPass.isOpponentTurnNow,
            movesRemaining = hudPass.guardedMovesForReadiness,
            isPaused = st.isPaused,
            isFrozenForCorrection = st.isBoardFrozenForCorrection
        )
        val forceInstantEval = !hardBlocked &&
            st.forceRecalcTrigger != 0L &&
            !isVeryDark &&
            lastUnknownRatio <= 0.68f

        if (hardBlocked || visSnap.isNonGameHidden || readySnap.clearRecommendations || (!decision.isStable && !forceInstantEval)) {
            if (!readySnap.clearRecommendations && !hardBlocked) {
                lastFrameDigest = 0L
            }
            val shouldClear = hardBlocked || readySnap.clearRecommendations
            LiveCaptureSessionBus.updateState {
                it.copy(
                    status = when {
                        hudPass.strategy.isPvpOpponentActive && hudPass.isOpponentTurnNow -> CaptureStatus.OPPONENT_TURN
                        st.isPaused -> CaptureStatus.PAUSED
                        else -> CaptureStatus.STABILIZING
                    },
                    autoLoopState = readySnap.state,
                    isNonGameHidden = visSnap.isNonGameHidden,
                    activeProfile = decision.profileToUse,
                    matchLockPhase = hudCoordinator.currentLockPhase(),
                    lastCapturedBoard = analysis.board,
                    lastAnalysisDetails = analysis.cellDetails,
                    recommendations = if (shouldClear) emptyList() else it.recommendations,
                    primaryRecommendation = if (shouldClear) null else it.primaryRecommendation,
                    forceRecalcTrigger = if (hardBlocked && it.forceRecalcTrigger == st.forceRecalcTrigger) 0L else it.forceRecalcTrigger,
                    statusLine = readySnap.statusMessage
                )
            }
            if (!forceInstantEval) return
        }

        val freshState = LiveCaptureSessionBus.state.value
        val effectiveKillSwitch = resolveEffectiveKillSwitch(cfg, freshState)
        val eval = RecommendationEngineV2.evaluate(
            board = analysis.board,
            mode = hudPass.effectiveMode,
            params = freshState.effectiveParams,
            killSwitch = effectiveKillSwitch,
            thermalLevel = freshState.thermalLevel,
            refillDistribution = RefillDistribution(),
            boosterHysteresis = freshState.boosterTargetHysteresis
        )

        LiveCaptureSessionBus.updateState {
            it.copy(
                activeProfile = decision.profileToUse,
                lastCapturedBoard = analysis.board,
                lastAnalysisDetails = analysis.cellDetails,
                effectiveParams = it.effectiveParams.copy(
                    boosterActivationsThisTurn = readySnap.boosterActivationsThisTurn
                ),
                isNonGameHidden = visSnap.isNonGameHidden,
                forceRecalcTrigger = if (it.forceRecalcTrigger == st.forceRecalcTrigger) 0L else it.forceRecalcTrigger
            )
        }
        applyEvaluation(analysis.board.signature(), eval)
    }

    fun processNullFrameForceRecalc(cfg: LiveCaptureConfig, st: LiveCaptureState) {
        val board = st.lastCapturedBoard ?: return
        if (!canTriggerForceRecalcOnNullFrame(st)) {
            LiveCaptureSessionBus.updateState { cur ->
                val clear = cur.status == CaptureStatus.OPPONENT_TURN ||
                    cur.isNonGameHidden ||
                    cur.effectiveParams.movesRemaining == 0
                cur.copy(
                    recommendations = if (clear) emptyList() else cur.recommendations,
                    primaryRecommendation = if (clear) null else cur.primaryRecommendation,
                    forceRecalcTrigger = if (cur.forceRecalcTrigger == st.forceRecalcTrigger) 0L else cur.forceRecalcTrigger
                )
            }
            return
        }
        val eval = RecommendationEngineV2.evaluate(
            board = board,
            mode = st.modeClassification?.mode ?: cfg.mode,
            params = st.effectiveParams,
            killSwitch = resolveEffectiveKillSwitch(cfg, st),
            thermalLevel = st.thermalLevel,
            refillDistribution = RefillDistribution(),
            boosterHysteresis = st.boosterTargetHysteresis
        )
        applyEvaluation(board.signature(), eval)
        LiveCaptureSessionBus.updateState { cur ->
            if (cur.forceRecalcTrigger == st.forceRecalcTrigger) cur.copy(forceRecalcTrigger = 0L) else cur
        }
    }

    fun applyEvaluation(boardSig: Long, eval: EvaluationResult) {
        val evalRec = eval as? EvaluationResult.Recommendations
        val best = evalRec?.let { recStabilizer.stabilize(boardSig, it.moves) }
        val snapNow = LiveCaptureSessionBus.state.value
        val loopAfter = if (evalRec != null && best != null && !isHardBlockedForEvaluation(
                isNonGameHidden = snapNow.isNonGameHidden,
                isOpponentTurn = snapNow.status == CaptureStatus.OPPONENT_TURN,
                movesRemaining = snapNow.effectiveParams.movesRemaining,
                isPaused = snapNow.isPaused,
                isFrozenForCorrection = snapNow.isBoardFrozenForCorrection
            )
        ) {
            autoLoop.onRecommendationReady(
                boardSignature = boardSig,
                primarySwapLabel = best.swap.directionLabel(),
                expectedPoints = best.simulation.directPoints,
                elapsedMs = evalRec.elapsedMs,
                movesSource = snapNow.effectiveParams.movesSource,
                unknownRatio = lastUnknownRatio,
                movesRemaining = snapNow.effectiveParams.movesRemaining,
                degradedReason = evalRec.degradedReason
            )
        } else {
            autoLoop.current()
        }
        val published = LiveCaptureSessionBus.updateStateIfCurrentCaptureEvaluation(
            evaluationBoardSignature = boardSig,
            stopHandled = isStopHandled()
        ) { current ->
            if (isHardBlockedForEvaluation(
                    isNonGameHidden = current.isNonGameHidden,
                    isOpponentTurn = current.status == CaptureStatus.OPPONENT_TURN,
                    movesRemaining = current.effectiveParams.movesRemaining,
                    isPaused = current.isPaused,
                    isFrozenForCorrection = current.isBoardFrozenForCorrection
                )
            ) {
                return@updateStateIfCurrentCaptureEvaluation current.copy(
                    recommendations = emptyList(),
                    primaryRecommendation = null
                )
            }
            val cfgNow = LiveCaptureSessionBus.config.value
            val stratNow = StrategyProfileResolver.resolve(
                current.modeClassification?.mode ?: cfgNow.mode,
                current.effectiveParams
            )
            val boardNow = current.lastCapturedBoard
            val evalTarget = when (eval) {
                is EvaluationResult.Recommendations -> eval.boosterTarget
                is EvaluationResult.DeadBoard -> eval.boosterTarget
                else -> null
            }
            val nextHysteresis = if (evalTarget != null && boardNow != null) {
                BoosterTargetHysteresis(
                    boosterId = evalTarget.boosterId,
                    rows = boardNow.rows,
                    cols = boardNow.cols,
                    antiGravity = stratNow.antiGravity,
                    previous = evalTarget
                )
            } else null

            when (eval) {
                is EvaluationResult.Recommendations -> current.copy(
                    status = if (current.isBoardFrozenForCorrection) CaptureStatus.PAUSED else CaptureStatus.RUNNING,
                    autoLoopState = loopAfter.state,
                    lastEvaluation = eval,
                    recommendations = eval.moves,
                    primaryRecommendation = best,
                    engineTelemetry = eval.telemetry,
                    boosterTargetHysteresis = nextHysteresis,
                    statusLine = if (current.isBoardFrozenForCorrection) {
                        "Papan dibekukan — saran diperbarui"
                    } else {
                        best?.let { m -> "Pilihan Utama ${m.swap.directionLabel()} (${eval.elapsedMs}ms)" } ?: "Siap"
                    },
                    lastErrorReason = eval.degradedReason
                )
                is EvaluationResult.OutOfMoves -> current.copy(
                    status = if (current.isBoardFrozenForCorrection) CaptureStatus.PAUSED else CaptureStatus.RUNNING,
                    autoLoopState = AutoLoopState.WAIT_TURN,
                    lastEvaluation = eval,
                    recommendations = emptyList(),
                    primaryRecommendation = null,
                    boosterTargetHysteresis = null,
                    statusLine = eval.message
                )
                is EvaluationResult.DeadBoard -> current.copy(
                    status = if (current.isBoardFrozenForCorrection) CaptureStatus.PAUSED else CaptureStatus.RUNNING,
                    autoLoopState = AutoLoopState.WAIT_TURN,
                    lastEvaluation = eval,
                    recommendations = emptyList(),
                    primaryRecommendation = null,
                    boosterTargetHysteresis = nextHysteresis,
                    statusLine = eval.message
                )
                is EvaluationResult.InsufficientBoard -> current.copy(
                    status = CaptureStatus.STABILIZING,
                    autoLoopState = AutoLoopState.WAIT_TURN,
                    lastEvaluation = eval,
                    recommendations = emptyList(),
                    primaryRecommendation = null,
                    statusLine = eval.message
                )
            }
        }
        if (!published) {
            Log.d(TAG, "Mengabaikan hasil evaluasi usang atau sesi yang sudah berhenti")
        }
    }

    private fun resolveEffectiveKillSwitch(cfg: LiveCaptureConfig, st: LiveCaptureState): KillSwitchConfig =
        if (cfg.killSwitch.autoFlashOnTimerMode &&
            (cfg.mode == GameMode.COSMIC_RUSH ||
                st.effectiveParams.turnSecondsRemaining?.let { it in 1..12 } == true ||
                st.effectiveParams.oxygenSeconds?.let { it in 1..15 } == true)
        ) {
            cfg.killSwitch.copy(speedPreset = EngineSpeedPreset.FLASH)
        } else {
            cfg.killSwitch
        }

    private fun computeAvgLuma(pixels: IntArray, w: Int, h: Int): Float {
        var lumaSum = 0L
        var sampleCnt = 0
        val step = maxOf(8, w / 30)
        for (y in h / 6 until (h * 5) / 6 step step) {
            val rowOff = y * w
            for (x in 0 until w step step) {
                val px = pixels[rowOff + x]
                lumaSum += ((px shr 16) and 0xFF) + ((px shr 8) and 0xFF) + (px and 0xFF)
                sampleCnt++
            }
        }
        return if (sampleCnt > 0) lumaSum.toFloat() / (sampleCnt * 765f) else 0f
    }

    private fun computeFullFrameDigest(
        pixels: IntArray,
        w: Int,
        h: Int,
        cfg: LiveCaptureConfig,
        mask: NormalizedRoi?
    ): Long {
        var digest = cfg.mode.ordinal.toLong()
        digest = digest * 31L + (if (cfg.autoTrackRoiEnabled) 1L else 0L)
        val dxStep = maxOf(8, w / 16)
        val dyStep = maxOf(8, h / 22)
        val maskPx = mask?.let {
            intArrayOf((it.left * w).toInt(), (it.top * h).toInt(), (it.right * w).toInt(), (it.bottom * h).toInt())
        }
        for (y in dyStep until h step dyStep) {
            val rowOff = y * w
            for (x in dxStep until w step dxStep) {
                if (maskPx != null && x in maskPx[0]..maskPx[2] && y in maskPx[1]..maskPx[3]) continue
                digest = digest * 31L + pixels[rowOff + x]
            }
        }
        return digest
    }

    companion object {
        private const val TAG = "LiveCaptureProcessor"
    }
}
