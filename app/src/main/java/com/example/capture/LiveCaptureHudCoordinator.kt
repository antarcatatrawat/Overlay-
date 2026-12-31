package com.example.capture

import android.graphics.Bitmap
import com.example.engine.StrategyProfile
import com.example.engine.StrategyProfileResolver
import com.example.model.CalibrationStore
import com.example.model.GameMode
import com.example.model.ModeConfidenceStatus
import com.example.model.ModifierId
import com.example.model.MoveSource
import com.example.model.OfficialModeCatalog
import com.example.model.PieceColor
import com.example.vision.BoosterStabilityTracker
import com.example.vision.HudFingerprint
import com.example.vision.HudOcrReader
import com.example.vision.HudOcrSmoother
import com.example.vision.HudVisualScanResult
import com.example.vision.HudVisualScanner
import com.example.vision.LoadoutDetector
import com.example.vision.ModeClassifier
import com.example.vision.ModeStabilityTracker
import com.example.vision.NormalizedPipStrip
import com.example.vision.NormalizedRoi
import com.example.vision.PerkStabilityTracker
import com.example.vision.PipReader
import com.example.vision.PipStabilityTracker
import com.example.vision.RoiTrackingStatus

internal data class HudPassResult(
    val effectiveMode: GameMode,
    val effectivePaletteSize: Int,
    val palette: List<PieceColor>,
    val strategy: StrategyProfile,
    val visualHud: HudVisualScanResult,
    val isOpponentTurnNow: Boolean,
    val guardedMovesForReadiness: Int?,
    val invalidatedBoardDigest: Boolean
)

/**
 * Coordinates PipReader, HudVisualScanner (masked against all self-overlay
 * rects), throttled ML Kit OCR, Mode/Loadout auto-detection, and MatchContextLock.
 */
internal class LiveCaptureHudCoordinator(
    private val store: CalibrationStore,
    private val autoLoop: AutoLoopController
) {
    private val ocrReader by lazy { HudOcrReader() }
    private val ocrSmoother = HudOcrSmoother()
    private val pipTracker = PipStabilityTracker()
    private val modeStabilityTracker = ModeStabilityTracker()
    private val boosterTracker = BoosterStabilityTracker()
    private val perkTracker = PerkStabilityTracker()
    private val matchLock = MatchContextLockController()

    var activeStrip: NormalizedPipStrip? = null
    var lastObservedBoardColors: Int? = null
    var lastObservedMushrooms: Boolean = false
    var lastKnownValidMoves: Int? = null
        private set

    private var lastBannerText: String = ""
    private var lastBannerSeenMs: Long = 0L
    private var lastLoadoutText: String = ""
    private var lastOpponentBannerSeenMs: Long = 0L
    private var lastVisualHud: HudVisualScanResult? = null
    private var ocrBurstUntilMs: Long = 0L
    private var visualOppTurnStreak: Int = 0
    private var visualOppTurnStartedMs: Long = 0L
    private var lastOcrTimeMs: Long = 0L
    private var lastUnlockMatchTrigger: Long = 0L
    private var lastManualPerk1Nano: Long = 0L
    private var lastManualPerk2Nano: Long = 0L

    fun currentLockPhase(): MatchLockPhase = matchLock.current().phase

    fun bannerMatchesGame(unknownRatio: Float): Boolean = unknownRatio < 0.85f && (
        lastBannerText.contains("match", ignoreCase = true) ||
            lastBannerText.contains("solo", ignoreCase = true) ||
            lastBannerText.contains("pvp", ignoreCase = true) ||
            lastBannerText.contains("rally", ignoreCase = true) ||
            lastBannerText.contains("heist", ignoreCase = true)
        )

    fun resetForNewSession(cfg: LiveCaptureConfig, st: LiveCaptureState, nowMs: Long) {
        val targetEntry = cfg.params.selectedOfficialModeId?.let { OfficialModeCatalog.findById(it) }
            ?: OfficialModeCatalog.defaultEntryFor(cfg.mode)
        matchLock.resetForNewSession(
            initialMode = cfg.mode,
            initialOfficialModeId = targetEntry.id,
            initialModifiers = cfg.params.activeModifiers,
            initialBoosterId = cfg.params.activeBoosterId,
            initialPerk1Id = cfg.params.selectedPerkIds?.first,
            initialPerk2Id = cfg.params.selectedPerkIds?.second,
            isPinned = st.isAutoModePinned,
            nowMs = nowMs
        )
        activeStrip = cfg.pipStrip
    }

    fun syncManualTriggers(st: LiveCaptureState, nowMs: Long): Boolean {
        var digestReset = false
        if (st.unlockMatchTrigger != 0L && st.unlockMatchTrigger != lastUnlockMatchTrigger) {
            lastUnlockMatchTrigger = st.unlockMatchTrigger
            matchLock.unlockForRescan()
            perkTracker.reset()
            modeStabilityTracker.reset()
            lastBannerText = ""
            lastBannerSeenMs = 0L
            lastLoadoutText = ""
            lastObservedBoardColors = null
            ocrBurstUntilMs = nowMs + 2_500L
            digestReset = true
        }
        st.perk1ManualState?.let { (stamp, avail) ->
            if (stamp != lastManualPerk1Nano) {
                lastManualPerk1Nano = stamp
                perkTracker.setManual(0, avail)
            }
        }
        st.perk2ManualState?.let { (stamp, avail) ->
            if (stamp != lastManualPerk2Nano) {
                lastManualPerk2Nano = stamp
                perkTracker.setManual(1, avail)
            }
        }
        if (st.matchLockToastText != null && nowMs > st.matchLockToastUntilMs && st.matchLockToastUntilMs > 0L) {
            LiveCaptureSessionBus.updateState {
                if (it.matchLockToastUntilMs == st.matchLockToastUntilMs) {
                    it.copy(matchLockToastText = null, matchLockToastUntilMs = 0L)
                } else it
            }
        }
        return digestReset
    }

    fun resetForRecalibrate(nowMs: Long) {
        pipTracker.reset()
        ocrSmoother.reset()
        modeStabilityTracker.reset()
        boosterTracker.reset()
        perkTracker.reset()
        matchLock.unlockForRescan()
        lastBannerText = ""
        lastBannerSeenMs = 0L
        lastLoadoutText = ""
        lastObservedBoardColors = null
        lastObservedMushrooms = false
        visualOppTurnStreak = 0
        visualOppTurnStartedMs = 0L
        lastKnownValidMoves = null
        ocrBurstUntilMs = nowMs + 2_500L
        activeStrip = null
    }

    fun onRoiShifted() {
        activeStrip = null
        pipTracker.reset()
    }

    fun onTransitionedOutOfLobby(nowMs: Long) {
        ocrBurstUntilMs = nowMs + 2_500L
    }

    fun onLobbyUnlockedReset() {
        ocrSmoother.reset()
        pipTracker.reset()
        perkTracker.reset()
        matchLock.onLobbyEntered()
        modeStabilityTracker.reset()
        lastObservedBoardColors = null
        lastKnownValidMoves = null
    }

    fun onNewMatchDetected() {
        matchLock.onNewMatchReset()
        perkTracker.reset()
        modeStabilityTracker.reset()
        lastObservedBoardColors = null
    }

    fun clearSessionState() {
        lastBannerText = ""
        lastBannerSeenMs = 0L
        lastLoadoutText = ""
        lastOpponentBannerSeenMs = 0L
        lastVisualHud = null
        lastObservedBoardColors = null
        lastObservedMushrooms = false
        ocrBurstUntilMs = 0L
        modeStabilityTracker.reset()
        boosterTracker.reset()
        perkTracker.reset()
        matchLock.resetForNewSession()
        visualOppTurnStreak = 0
        visualOppTurnStartedMs = 0L
        lastKnownValidMoves = null
        activeStrip = null
    }

    fun close() {
        ocrReader.close()
    }

    suspend fun runHudPass(
        frame: Bitmap,
        pixels: IntArray,
        w: Int,
        h: Int,
        cfg: LiveCaptureConfig,
        st: LiveCaptureState,
        activeRoi: NormalizedRoi,
        activeRows: Int,
        activeCols: Int,
        isVeryDark: Boolean,
        lastUnknownRatio: Float,
        lastDecisionWasLobby: Boolean,
        nowMs: Long
    ): HudPassResult {
        var effectiveMode = cfg.mode
        var effectivePaletteSize = cfg.paletteSize
        var palette = PieceColor.defaultForSize(effectivePaletteSize)
        var strategy = StrategyProfileResolver.resolve(effectiveMode, st.effectiveParams)
        var invalidatedDigest = false

        if (activeStrip == null && strategy.hasMoveLimit && !isVeryDark) {
            val located = PipReader.autoLocateStrip(pixels, w, h, activeRoi)
            if (located != null) {
                activeStrip = located
                LiveCaptureSessionBus.updateConfig(preserveLiveParams = true) { it.copy(pipStrip = located) }
                store.update { it.copy(pipStrip = located) }
            }
        }
        val pipResult = activeStrip?.let { strip ->
            val reading = PipReader.readStrip(pixels, w, h, strip)
            pipTracker.observe(reading, st.hudLocks.movesLocked)
        }

        val controlMask = st.controlWindowRect
        val markerMasks = st.markerExcludeRects
        val allHudExcludes = buildList {
            controlMask?.let(::add)
            addAll(markerMasks)
        }

        val visualHud = if (!isVeryDark) {
            HudVisualScanner.scan(
                argbPixels = pixels,
                imageWidth = w,
                imageHeight = h,
                roi = activeRoi,
                excludeRect = controlMask,
                excludeRects = markerMasks
            ).also { lastVisualHud = it }
        } else {
            lastVisualHud ?: HudVisualScanResult()
        }

        val forceOcr = st.forceOcrTrigger != 0L && (nowMs - lastOcrTimeMs > 280L)
        val isLobbyLikeNow = st.roiTrackingStatus == RoiTrackingStatus.SEARCHING || lastDecisionWasLobby
        val lockSnapNow = matchLock.current()
        val ocrIntervalMs = if (nowMs < ocrBurstUntilMs || isLobbyLikeNow || !lockSnapNow.isHardLocked) 420L else 1200L
        var hudMetricsUpdated = false
        val stabilizedPerksPreview = perkTracker.observe(visualHud)

        if (nowMs - lastOcrTimeMs >= ocrIntervalMs || forceOcr) {
            lastOcrTimeMs = nowMs
            val isLobbyLike = isLobbyLikeNow
            val bundle = ocrReader.readHudBundle(
                fullFrame = frame,
                roi = activeRoi,
                isPvP = strategy.isPvpOpponentActive || strategy.officialMode.isPvP,
                isHpMode = strategy.isHpMode,
                readLoadoutBand = isLobbyLike || !lockSnapNow.isLoadoutFrozen,
                excludeRects = allHudExcludes
            )
            val rawHud = bundle.snapshot
            val freshOpponentHit = bundle.bannerText.contains("opponent", ignoreCase = true) ||
                bundle.bannerText.contains("giliran lawan", ignoreCase = true)
            lastOpponentBannerSeenMs = if (freshOpponentHit) nowMs else 0L

            val cleanBannerCandidate = if (isLobbyLike) bundle.bannerText else bundle.centerHudText
            if (!lockSnapNow.isModeFrozen && cleanBannerCandidate.isNotBlank() && !freshOpponentHit) {
                lastBannerText = cleanBannerCandidate
                lastBannerSeenMs = nowMs
            }
            if ((isLobbyLike || !lockSnapNow.isLoadoutFrozen) && bundle.loadoutText.isNotBlank()) {
                lastLoadoutText = bundle.loadoutText
            }

            val smoothed = ocrSmoother.smooth(rawHud, st.hudLocks, pipsActive = pipResult?.acceptedCount != null)
            val ocrContextForFingerprint = if (isLobbyLike || !lockSnapNow.isModeFrozen) {
                "$lastBannerText\n${rawHud.movesRemaining?.let { "moves $it" } ?: ""}\n$lastLoadoutText"
            } else {
                "${rawHud.movesRemaining?.let { "moves $it" } ?: ""} ${bundle.centerHudText}"
            }
            val fingerprint = HudFingerprint.fromOcrText(
                rawText = ocrContextForFingerprint,
                hasPipStrip = activeStrip != null,
                isLobbyScreen = isLobbyLike,
                visual = visualHud,
                observedColorCount = lastObservedBoardColors,
                gridRows = activeRows,
                gridCols = activeCols,
                hasMushroomsOnBoard = lastObservedMushrooms,
                maxObservedColorsInMatch = lockSnapNow.maxObservedDistinctColorsInMatch
            )
            val rawModeClass = ModeClassifier.classify(
                bannerText = if (lockSnapNow.isModeFrozen) "" else lastBannerText,
                hud = fingerprint,
                previousLocked = st.modeClassification,
                manualOverrideMode = if (st.isAutoModePinned) cfg.mode else null,
                manualOverrideOfficialId = if (st.isAutoModePinned) cfg.params.selectedOfficialModeId else null
            )
            val stabilityObservedMode = modeStabilityTracker.observe(
                classification = rawModeClass,
                currentActiveMode = effectiveMode,
                currentActiveOfficialId = st.effectiveParams.selectedOfficialModeId
            )
            val boosterStatus = boosterTracker.observe(
                visual = visualHud,
                ocrCharge = bundle.boosterCharge,
                manualLocked = st.hudLocks.boosterLocked,
                manualReadyValue = st.effectiveParams.isBoosterReady
            )
            val rawLoadoutDet = LoadoutDetector.detectFromText(
                rawLoadoutText = if (lockSnapNow.isLoadoutFrozen && !isLobbyLike) "" else lastLoadoutText,
                previous = st.loadoutDetection,
                boosterReady = boosterStatus.boosterReady,
                manualBoosterId = if (st.isAutoLoadoutPinned) cfg.params.activeBoosterId else null,
                manualPerk1Id = if (st.isAutoLoadoutPinned) cfg.params.selectedPerkIds?.first else null,
                manualPerk2Id = if (st.isAutoLoadoutPinned) cfg.params.selectedPerkIds?.second else null,
                boosterCharge = bundle.boosterCharge,
                visual = visualHud
            ).copy(
                perk1Available = stabilizedPerksPreview.perk1Available,
                perk2Available = stabilizedPerksPreview.perk2Available
            )

            val isBoardVisibleNow = !isLobbyLike && lastUnknownRatio <= 0.60f
            val lockStep = matchLock.observe(
                isLobbyScreen = isLobbyLike,
                isBoardVisible = isBoardVisibleNow,
                rawModeClass = stabilityObservedMode,
                rawLoadout = rawLoadoutDet,
                observedDistinctColors = lastObservedBoardColors,
                nowMs = nowMs
            )
            val modeClass = lockStep.effectiveModeClass
            val loadoutDet = lockStep.effectiveLoadout.copy(
                perk1Available = stabilizedPerksPreview.perk1Available,
                perk2Available = stabilizedPerksPreview.perk2Available
            )

            if (isLobbyLike && !isBoardVisibleNow) {
                autoLoop.onLobbyDetected(autoSwitchAllowed = !st.isAutoModePinned)
            }
            var switchedStrategy: StrategyProfile? = null
            if (!st.isAutoModePinned && modeClass.autoSwitched) {
                ocrBurstUntilMs = nowMs + 2_500L
                val targetEntry = modeClass.officialModeId?.let { OfficialModeCatalog.findById(it) }
                    ?: OfficialModeCatalog.defaultEntryFor(modeClass.mode)
                val shouldApplyMods = modeClass.status == ModeConfidenceStatus.CONFIDENT &&
                    !modeClass.isAmbiguousOverlap &&
                    modeClass.detectedModifierIds.isNotEmpty()
                val nextMods = if (shouldApplyMods) {
                    val raw = modeClass.detectedModifierIds.take(3).toSet()
                    targetEntry.overlappingModifierId?.let { raw - it } ?: raw
                } else {
                    targetEntry.overlappingModifierId?.let { st.effectiveParams.activeModifiers - it }
                        ?: st.effectiveParams.activeModifiers
                }
                val prelim = st.effectiveParams.copy(
                    selectedOfficialModeId = targetEntry.id,
                    activeModifiers = nextMods,
                    oxygenSeconds = if (modeClass.mode == GameMode.COSMIC_RUSH) st.effectiveParams.oxygenSeconds ?: 40 else null,
                    playerHp = if (targetEntry.isHpMode || modeClass.mode.isHpMode) st.effectiveParams.playerHp ?: 250 else null,
                    opponentHp = if (targetEntry.isHpMode || modeClass.mode.isHpMode) st.effectiveParams.opponentHp ?: 250 else null
                )
                val resolved = StrategyProfileResolver.resolve(modeClass.mode, prelim, targetEntry)
                switchedStrategy = resolved
                effectiveMode = modeClass.mode
                effectivePaletteSize = resolved.paletteSize
                palette = PieceColor.defaultForSize(effectivePaletteSize)
                strategy = resolved
                if (!resolved.hasMoveLimit) {
                    activeStrip = null
                    pipTracker.reset()
                }
                invalidatedDigest = true
                LiveCaptureSessionBus.updateConfig(preserveLiveParams = true) { c ->
                    c.copy(
                        mode = modeClass.mode,
                        paletteSize = resolved.paletteSize,
                        pipStrip = if (resolved.hasMoveLimit) c.pipStrip else null,
                        params = c.params.copy(
                            selectedOfficialModeId = targetEntry.id,
                            activeModifiers = nextMods
                        )
                    )
                }
            }
            if (!st.isAutoLoadoutPinned && loadoutDet.autoUpdated) {
                LiveCaptureSessionBus.updateConfig(preserveLiveParams = true) { c ->
                    val existingPerks = c.params.selectedPerkIds
                    val nextPerk1 = loadoutDet.perk1.item?.id ?: existingPerks?.first
                    val nextPerk2 = loadoutDet.perk2.item?.id ?: existingPerks?.second
                    val nextPerks = if (nextPerk1 != null || nextPerk2 != null) nextPerk1 to nextPerk2 else existingPerks
                    val nextBoosterId = loadoutDet.booster.item?.id ?: c.params.activeBoosterId
                    c.copy(
                        params = c.params.copy(
                            activeBoosterId = nextBoosterId,
                            activeBoosterIsPowerUp = nextBoosterId != null && nextBoosterId in c.powerUpBoosterIds,
                            selectedPerkIds = nextPerks
                        )
                    )
                }
            }
            autoLoop.onContextLocked(modeClass, autoSwitched = modeClass.autoSwitched)

            LiveCaptureSessionBus.updateState { cur ->
                val p = cur.effectiveParams
                val curStrategy = switchedStrategy ?: StrategyProfileResolver.resolve(effectiveMode, p)
                val nextPerk1 = if (!cur.isAutoLoadoutPinned && loadoutDet.perk1.item != null) loadoutDet.perk1.item.id else p.selectedPerkIds?.first
                val nextPerk2 = if (!cur.isAutoLoadoutPinned && loadoutDet.perk2.item != null) loadoutDet.perk2.item.id else p.selectedPerkIds?.second
                val nextPerks = if (nextPerk1 != null || nextPerk2 != null) nextPerk1 to nextPerk2 else p.selectedPerkIds
                val nextMods = switchedStrategy?.let {
                    if (modeClass.status == ModeConfidenceStatus.CONFIDENT &&
                        !modeClass.isAmbiguousOverlap &&
                        modeClass.detectedModifierIds.isNotEmpty()
                    ) {
                        val raw = modeClass.detectedModifierIds.take(3).toSet()
                        it.officialMode.overlappingModifierId?.let { ov -> raw - ov } ?: raw
                    } else {
                        it.officialMode.overlappingModifierId?.let { ov -> p.activeModifiers - ov } ?: p.activeModifiers
                    }
                } ?: p.activeModifiers
                val timerVal = if (!cur.hudLocks.timerLocked && smoothed.timerSeconds != null) smoothed.timerSeconds else p.turnSecondsRemaining
                val nextOxygen = when {
                    curStrategy.effectiveModeId == "cosmic_rush" && !cur.hudLocks.timerLocked && smoothed.timerSeconds != null -> smoothed.timerSeconds
                    curStrategy.effectiveModeId == "cosmic_rush" -> p.oxygenSeconds ?: 40
                    switchedStrategy != null -> null
                    else -> p.oxygenSeconds
                }
                val nextReady = if (cur.hudLocks.boosterLocked) p.isBoosterReady else boosterStatus.boosterReady
                val resolvedBoosterId = if (!cur.isAutoLoadoutPinned && loadoutDet.booster.item != null) loadoutDet.booster.item.id else p.activeBoosterId
                val nextParams = p.copy(
                    currentScore = if (!cur.hudLocks.scoreLocked && smoothed.currentScore != null) smoothed.currentScore else p.currentScore,
                    targetScore = if (!cur.hudLocks.targetLocked && smoothed.targetScore != null) smoothed.targetScore else p.targetScore,
                    opponentScore = if (!cur.hudLocks.opponentScoreLocked && smoothed.opponentScore != null) smoothed.opponentScore else p.opponentScore,
                    playerHp = if (!cur.hudLocks.hpLocked && smoothed.playerHp != null) smoothed.playerHp else if (switchedStrategy != null && !curStrategy.isHpMode) null else p.playerHp,
                    opponentHp = if (!cur.hudLocks.hpLocked && smoothed.opponentHp != null) smoothed.opponentHp else if (switchedStrategy != null && !curStrategy.isHpMode) null else p.opponentHp,
                    turnSecondsRemaining = timerVal,
                    oxygenSeconds = nextOxygen,
                    currentRound = smoothed.currentRound ?: p.currentRound,
                    totalRounds = smoothed.totalRounds ?: p.totalRounds,
                    selectedOfficialModeId = if (!cur.isAutoModePinned && (modeClass.autoSwitched || lockStep.didApplyModeChange) && modeClass.status == ModeConfidenceStatus.CONFIDENT && modeClass.officialModeId != null) modeClass.officialModeId else p.selectedOfficialModeId,
                    activeModifiers = nextMods,
                    activeBoosterId = resolvedBoosterId,
                    activeBoosterIsPowerUp = resolvedBoosterId != null && resolvedBoosterId in cfg.powerUpBoosterIds,
                    selectedPerkIds = nextPerks,
                    isBoosterReady = nextReady,
                    boosterChargeCurrent = boosterStatus.chargeCurrent ?: loadoutDet.boosterChargeCurrent,
                    boosterChargeTarget = boosterStatus.chargeTarget ?: loadoutDet.boosterChargeTarget,
                    boosterTierHint = loadoutDet.boosterTierHint ?: p.boosterTierHint,
                    perk1Available = stabilizedPerksPreview.perk1Available,
                    perk2Available = stabilizedPerksPreview.perk2Available,
                    boosterActivationsThisTurn = autoLoop.current().boosterActivationsThisTurn,
                    hotColor = visualHud.detectedHotColorHint ?: p.hotColor,
                    inPartyGreenZone = visualHud.inGreenZoneHint ?: p.inPartyGreenZone,
                    movesRemaining = when {
                        cur.hudLocks.movesLocked -> p.movesRemaining
                        pipResult?.acceptedCount != null -> pipResult.acceptedCount
                        smoothed.movesRemaining != null -> smoothed.movesRemaining
                        else -> p.movesRemaining
                    },
                    movesSource = when {
                        cur.hudLocks.movesLocked -> MoveSource.MANUAL
                        pipResult?.acceptedCount != null -> MoveSource.PIPS
                        smoothed.movesRemaining != null -> MoveSource.OCR
                        else -> p.movesSource
                    }
                )
                cur.copy(
                    hudSnapshot = smoothed,
                    pipStrip = if (curStrategy.hasMoveLimit) cur.pipStrip else null,
                    pipCount = if (curStrategy.hasMoveLimit) (pipResult?.acceptedCount ?: cur.pipCount) else null,
                    pipTotal = if (curStrategy.hasMoveLimit) (pipResult?.acceptedTotal ?: cur.pipTotal) else null,
                    effectiveParams = nextParams,
                    modeClassification = modeClass,
                    loadoutDetection = loadoutDet,
                    matchLockPhase = lockStep.snapshot.phase,
                    matchLockToastText = lockStep.justLockedToast ?: cur.matchLockToastText,
                    matchLockToastUntilMs = if (lockStep.justLockedToast != null) lockStep.toastUntilMs else cur.matchLockToastUntilMs,
                    recommendations = if (modeClass.autoSwitched) emptyList() else cur.recommendations,
                    primaryRecommendation = if (modeClass.autoSwitched) null else cur.primaryRecommendation,
                    autoLoopState = autoLoop.current().state,
                    forceOcrTrigger = if (cur.forceOcrTrigger == st.forceOcrTrigger) 0L else cur.forceOcrTrigger
                )
            }
            hudMetricsUpdated = true
        } else {
            val visualBooster = if (visualHud.hasBottomTrayVisible) {
                boosterTracker.observe(
                    visual = visualHud,
                    ocrCharge = null,
                    manualLocked = st.hudLocks.boosterLocked,
                    manualReadyValue = st.effectiveParams.isBoosterReady
                )
            } else null

            val nextP1Avail = stabilizedPerksPreview.perk1Available
            val nextP2Avail = stabilizedPerksPreview.perk2Available
            val pipUpdated = pipResult?.stabilized == true && pipResult.acceptedCount != null && !st.hudLocks.movesLocked
            val boosterFlipped = visualBooster != null && !st.hudLocks.boosterLocked && (
                visualBooster.boosterReady != st.effectiveParams.isBoosterReady ||
                    nextP1Avail != st.effectiveParams.perk1Available ||
                    nextP2Avail != st.effectiveParams.perk2Available
                )

            if (pipUpdated || boosterFlipped || nextP1Avail != st.effectiveParams.perk1Available || nextP2Avail != st.effectiveParams.perk2Available) {
                LiveCaptureSessionBus.updateState { cur ->
                    val nextP = cur.effectiveParams.copy(
                        movesRemaining = if (pipUpdated) pipResult.acceptedCount else cur.effectiveParams.movesRemaining,
                        movesSource = if (pipUpdated) MoveSource.PIPS else cur.effectiveParams.movesSource,
                        isBoosterReady = if (boosterFlipped && !cur.hudLocks.boosterLocked) visualBooster.boosterReady else cur.effectiveParams.isBoosterReady,
                        perk1Available = nextP1Avail,
                        perk2Available = nextP2Avail,
                        boosterTierHint = if (cur.matchLockPhase == MatchLockPhase.HARD_LOCKED) cur.effectiveParams.boosterTierHint else (visualHud.boosterTierHint ?: cur.effectiveParams.boosterTierHint),
                        hotColor = if (cur.matchLockPhase == MatchLockPhase.HARD_LOCKED) cur.effectiveParams.hotColor else (cur.effectiveParams.hotColor ?: visualHud.detectedHotColorHint),
                        inPartyGreenZone = visualHud.inGreenZoneHint ?: cur.effectiveParams.inPartyGreenZone
                    )
                    cur.copy(
                        pipCount = if (pipUpdated) pipResult.acceptedCount else cur.pipCount,
                        pipTotal = if (pipUpdated) pipResult.acceptedTotal else cur.pipTotal,
                        effectiveParams = nextP,
                        loadoutDetection = cur.loadoutDetection?.copy(
                            boosterReady = nextP.isBoosterReady,
                            perk1Available = nextP.perk1Available,
                            perk2Available = nextP.perk2Available,
                            boosterTierHint = nextP.boosterTierHint
                        )
                    )
                }
                hudMetricsUpdated = true
            }
        }

        if (hudMetricsUpdated) {
            val freshAfterHud = LiveCaptureSessionBus.state.value
            val movesNow = freshAfterHud.effectiveParams.movesRemaining
            if (movesNow != null && movesNow >= 1) {
                lastKnownValidMoves = movesNow
            }
            val safeMovesForHudLoop = guardSuspiciousZeroMoves(
                moves = movesNow,
                movesLocked = freshAfterHud.hudLocks.movesLocked,
                movesSource = freshAfterHud.effectiveParams.movesSource,
                unknownRatio = lastUnknownRatio,
                lastKnownValid = lastKnownValidMoves
            )
            val hudLoop = autoLoop.onHudUpdated(
                movesRemaining = safeMovesForHudLoop,
                currentScore = freshAfterHud.effectiveParams.currentScore,
                boosterReady = freshAfterHud.loadoutDetection?.boosterReady ?: freshAfterHud.effectiveParams.isBoosterReady,
                unknownRatio = lastUnknownRatio,
                nowMs = nowMs
            )
            if (hudLoop.isNewMatchDetected) {
                onNewMatchDetected()
            }
            LiveCaptureSessionBus.updateState { cur ->
                cur.copy(
                    effectiveParams = cur.effectiveParams.copy(
                        boosterActivationsThisTurn = hudLoop.boosterActivationsThisTurn
                    ),
                    matchLockPhase = matchLock.current().phase
                )
            }
        }

        val curParams = LiveCaptureSessionBus.state.value.effectiveParams
        val isOpponentBanner = lastOpponentBannerSeenMs > 0L && (nowMs - lastOpponentBannerSeenMs) < 2_600L
        if (visualHud.isOpponentTurnVisual) {
            visualOppTurnStreak++
            if (visualOppTurnStartedMs == 0L) visualOppTurnStartedMs = nowMs
        } else {
            visualOppTurnStreak = 0
            visualOppTurnStartedMs = 0L
        }
        val visualOppConfirmed = visualOppTurnStreak >= 2 &&
            (visualOppTurnStartedMs == 0L || (nowMs - visualOppTurnStartedMs) < 18_000L)
        val isOpponentTurnNow = strategy.isPvpOpponentActive && (isOpponentBanner || visualOppConfirmed)

        val guardedMovesForReadiness = guardSuspiciousZeroMoves(
            moves = curParams.movesRemaining,
            movesLocked = st.hudLocks.movesLocked,
            movesSource = curParams.movesSource,
            unknownRatio = lastUnknownRatio,
            lastKnownValid = lastKnownValidMoves
        )
        if (guardedMovesForReadiness != null && guardedMovesForReadiness >= 1) {
            lastKnownValidMoves = guardedMovesForReadiness
        }

        return HudPassResult(
            effectiveMode = effectiveMode,
            effectivePaletteSize = effectivePaletteSize,
            palette = palette,
            strategy = strategy,
            visualHud = visualHud,
            isOpponentTurnNow = isOpponentTurnNow,
            guardedMovesForReadiness = guardedMovesForReadiness,
            invalidatedBoardDigest = invalidatedDigest
        )
    }

    private fun guardSuspiciousZeroMoves(
        moves: Int?,
        movesLocked: Boolean,
        movesSource: MoveSource,
        unknownRatio: Float,
        lastKnownValid: Int?
    ): Int? = if (
        moves == 0 &&
        !movesLocked &&
        movesSource != MoveSource.MANUAL &&
        unknownRatio <= 0.42f &&
        (lastKnownValid ?: 0) >= 2
    ) {
        lastKnownValid
    } else {
        moves
    }
}
