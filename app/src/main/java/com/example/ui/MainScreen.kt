package com.example.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.platform.LocalView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CenterFocusWeak
import androidx.compose.material.icons.outlined.GridOn
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.TipsAndUpdates
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.engine.EvaluationResult
import com.example.engine.MoveRecommendation
import com.example.engine.StrategyProfileResolver
import com.example.model.BoosterCatalog
import com.example.model.EngineTelemetry
import com.example.model.GameMode
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import com.example.model.PermanentMutation
import com.example.model.PieceColor

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    state: AdvisorUiState,
    overlayGranted: Boolean,
    notificationsGranted: Boolean,
    onStartOverlay: () -> Unit,
    onStopOverlay: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onPickScreenshot: () -> Unit,
    onExportJson: () -> Unit,
    onImportJson: () -> Unit,
    onMoveToGame: () -> Unit,
    viewModel: SoloAdvisorViewModel
) {
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.toastMessage) {
        val msg = state.toastMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearToast()
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            val isExpanded = maxWidth >= 840.dp
            if (isExpanded) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(20.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        MainHeader(state, overlayGranted, viewModel)
                        OnboardingCard(state, overlayGranted, viewModel, onPickScreenshot)

                        PrimaryActionSection(state, overlayGranted, onStartOverlay, onStopOverlay, onMoveToGame, onRequestOverlayPermission, viewModel)
                        QuickPresetsCard(
                            presets = state.calibration.quickPresets,
                            activeModeId = state.params.selectedOfficialModeId,
                            activeBoosterId = state.params.activeBoosterId,
                            onApplyPreset = { viewModel.applyQuickPreset(it) },
                            onSaveCurrentPreset = { viewModel.saveCurrentAsQuickPreset(it) },
                            onDeletePreset = { viewModel.deleteQuickPreset(it) }
                        )
                        SetupWizardCard(state, viewModel)
                    }
                    Column(
                        modifier = Modifier
                            .weight(1.1f)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        PreviewAndHudSection(state, viewModel)
                        RecommendationsSection(state)
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 600.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        MainHeader(state, overlayGranted, viewModel)
                        OnboardingCard(state, overlayGranted, viewModel, onPickScreenshot)

                        PrimaryActionSection(state, overlayGranted, onStartOverlay, onStopOverlay, onMoveToGame, onRequestOverlayPermission, viewModel)
                        QuickPresetsCard(
                            presets = state.calibration.quickPresets,
                            activeModeId = state.params.selectedOfficialModeId,
                            activeBoosterId = state.params.activeBoosterId,
                            onApplyPreset = { viewModel.applyQuickPreset(it) },
                            onSaveCurrentPreset = { viewModel.saveCurrentAsQuickPreset(it) },
                            onDeletePreset = { viewModel.deleteQuickPreset(it) }
                        )
                        SetupWizardCard(state, viewModel)
                        PreviewAndHudSection(state, viewModel)
                        RecommendationsSection(state)
                        Spacer(Modifier.height(16.dp))
                    }
                }
            }
        }
    }

    // 1x dismissible Fair-Play dialog
    if (state.showFairPlayDialog) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissFairPlayDialog() },
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text(stringResource(R.string.fair_play_title), style = MaterialTheme.typography.headlineSmall) },
            text = { Text(stringResource(R.string.fair_play_body), style = MaterialTheme.typography.bodySmall) },
            confirmButton = {
                Button(
                    onClick = { viewModel.dismissFairPlayDialog() },
                    modifier = Modifier.height(48.dp).testTag("fair_play_accept_button")
                ) {
                    Text(stringResource(R.string.action_understand))
                }
            }
        )
    }

    // Bottom sheets
    if (state.activeSheet != ActiveSheet.NONE) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { viewModel.closeSheet() },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface,
            modifier = Modifier.navigationBarsPadding()
        ) {
            when (state.activeSheet) {
                ActiveSheet.GUIDE -> GuideSheetContent(
                    currentPage = state.guidePage,
                    overlayGranted = overlayGranted,
                    onSelectPage = { viewModel.setGuidePage(it) },
                    onLoadSampleDemo = { viewModel.loadSampleBoardDemo() },
                    onOpenPermissions = { viewModel.openSheet(ActiveSheet.PERMISSIONS) },
                    onOpenCalibration = { viewModel.openSheet(ActiveSheet.CALIBRATION) },
                    onOpenPair = { viewModel.openSheet(ActiveSheet.PAIR) },
                    onClose = { viewModel.closeSheet() }
                )
                ActiveSheet.CALIBRATION -> CalibrationSheetContent(
                    state = state,
                    onPickScreenshot = onPickScreenshot,
                    onLoadSampleDemo = { viewModel.loadSampleBoardDemo() },
                    onUpdateRoi = { viewModel.updateRoi(it) },
                    onNudgePip = { dy ->
                        val cur = state.calibration.pipStrip ?: return@CalibrationSheetContent
                        viewModel.updatePipStrip(cur.shifted(0f, dy))
                    },
                    onSuperSizedGridSize = { sz -> viewModel.updateSuperSizedGridSize(sz) },
                    onAssistOption = { viewModel.setAssistOption(it) },
                    onToggleShowGridInOverlay = { viewModel.toggleShowCalibrationGridInOverlay() },
                    onToggleAutoTrackRoi = { viewModel.setAutoTrackRoi(it) },
                    onResumeAutoTrackRoi = { viewModel.resumeAutoTrackRoi() },
                    onResetControlPos = { viewModel.resetControlBarPosition() },
                    onExportJson = onExportJson,
                    onImportJson = onImportJson,
                    onResetNormal = { viewModel.resetColorProfile(com.example.vision.ColorProfileKind.NORMAL) },
                    onResetAssist = { viewModel.resetColorProfile(com.example.vision.ColorProfileKind.ASSIST) },
                    onResetRoi = { viewModel.resetRoiAndPip() },
                    onClose = { viewModel.closeSheet() }
                )
                ActiveSheet.MANUAL -> ManualBoardPanel(
                    state = state,
                    onPaintCell = { viewModel.paintManualCell(it) },
                    onSelectColor = { viewModel.setManualBrushColor(it) },
                    onSelectSpecial = { viewModel.setManualBrushSpecial(it) },
                    onSelectErase = { viewModel.setManualBrushErase() },
                    onResetBoard = { viewModel.resetManualBoard() },
                    onAdjustMoves = { d ->
                        viewModel.updateParams { p -> p.copy(movesRemaining = ((p.movesRemaining ?: 0) + d).coerceIn(0, 45)) }
                    },
                    onAdjustTarget = { d ->
                        viewModel.updateParams { p -> p.copy(targetScore = ((p.targetScore ?: 600) + d).coerceAtLeast(50)) }
                    },
                    onCompute = { viewModel.evaluateManualBoard() },
                    onClose = { viewModel.closeSheet() }
                )
                ActiveSheet.PAIR -> PairSheetContent(
                    state = state,
                    onToggleFilterOwned = { viewModel.setPairFilterOwned(it) },
                    onAdjustTrophies = { d ->
                        viewModel.updateInventory { it.copy(trophyCount = (it.trophyCount + d).coerceIn(0, 100_000)) }
                    },
                    onToggleShield = { enabled ->
                        viewModel.updateInventory { it.copy(shieldActive = enabled) }
                    },
                    onSetStakes = { mult ->
                        viewModel.updateInventory { it.copy(stakesMultiplier = mult) }
                    },
                    onToggleTierOwned = { tier ->
                        val ids = BoosterCatalog.allBoosters.filter { it.tier == tier }.map { it.id }.toSet()
                        viewModel.updateInventory { inv ->
                            val allOwned = ids.all { it in inv.ownedBoosterIds }
                            val next = if (allOwned) inv.ownedBoosterIds - ids else inv.ownedBoosterIds + ids
                            inv.copy(ownedBoosterIds = next)
                        }
                    },
                    onClearLockedBooster = { viewModel.setPairLockedBooster(null) },
                    onClose = { viewModel.closeSheet() }
                )
                ActiveSheet.PERMISSIONS -> PermissionsSheetContent(
                    overlayGranted = overlayGranted,
                    notificationsGranted = notificationsGranted,
                    lastError = state.liveState.lastErrorReason,
                    onRequestOverlay = onRequestOverlayPermission,
                    onRequestNotifications = onRequestNotificationPermission,
                    onFallbackManual = { viewModel.openSheet(ActiveSheet.MANUAL) },
                    onFallbackScreenshot = onPickScreenshot,
                    onClose = { viewModel.closeSheet() }
                )
                ActiveSheet.SETTINGS -> SettingsSheetContent(
                    state = state,
                    onToggleKillSwitch = { key ->
                        viewModel.updateKillSwitch { ks ->
                            when (key) {
                                "mc" -> ks.copy(enableMonteCarlo = !ks.enableMonteCarlo)
                                "beam" -> ks.copy(enableBeam2Ply = !ks.enableBeam2Ply)
                                "exp" -> ks.copy(enableOpponentExpectimax = !ks.enableOpponentExpectimax)
                                "timing" -> ks.copy(enableTimingAdvisor = !ks.enableTimingAdvisor)
                                "spec" -> ks.copy(enableSpecialDetector = !ks.enableSpecialDetector)
                                "autoHide" -> ks.copy(enableAutoHideNonGame = !ks.enableAutoHideNonGame)
                                "haptic" -> ks.copy(enableHapticTurnAlert = !ks.enableHapticTurnAlert)
                                "autoFlash" -> ks.copy(autoFlashOnTimerMode = !ks.autoFlashOnTimerMode)
                                else -> ks
                            }
                        }
                    },
                    onSuperSizedGridSize = { sz -> viewModel.updateSuperSizedGridSize(sz) },
                    onUpdateOverlayAlpha = { alpha -> viewModel.updateOverlayAppearance(markerAlpha = alpha) },
                    onUpdateOverlayBarScale = { scale -> viewModel.updateOverlayAppearance(barScale = scale) },
                    onToggleBoosterTargetOverlay = { enabled -> viewModel.updateOverlayAppearance(showBoosterTarget = enabled) },
                    onResetOverlayAppearance = { viewModel.updateOverlayAppearance(markerAlpha = 0.68f, barScale = 1.0f, showBoosterTarget = true) },
                    onResetControlPos = { viewModel.resetControlBarPosition() },
                    onResetAllConfirmed = { viewModel.resetAllCalibration() },
                    onClose = { viewModel.closeSheet() }
                )
                ActiveSheet.NONE -> Unit
            }
        }
    }
}

@Composable
private fun MainHeader(
    state: AdvisorUiState,
    overlayGranted: Boolean,
    viewModel: SoloAdvisorViewModel
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.headlineSmall
            )
            Spacer(Modifier.height(2.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(
                        1.dp,
                        if (state.liveState.isServiceRunning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(
                                    if (state.liveState.isServiceRunning) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                        )
                        Text(
                            text = state.liveState.status.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (state.liveState.isServiceRunning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                val resolvedTitle = remember(state.mode, state.params) {
                    StrategyProfileResolver.resolve(state.mode, state.params).officialMode.displayName
                }
                Text(
                    text = resolvedTitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
        }
        Row {
            IconButton(
                onClick = { viewModel.openGuide(0) },
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("header_guide_button")
                    .semantics { contentDescription = "Buka panduan visual" }
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.HelpOutline,
                    contentDescription = "Panduan",
                    tint = MaterialTheme.colorScheme.primary
                )
            }
            Box {
                IconButton(
                    onClick = { viewModel.openSheet(ActiveSheet.PERMISSIONS) },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("header_permissions_button")
                        .semantics { contentDescription = "Izin dan risiko fair-play" }
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Shield,
                        contentDescription = "Izin",
                        tint = MaterialTheme.colorScheme.secondary
                    )
                }
                if (!overlayGranted) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.tertiary)
                    )
                }
            }
            IconButton(
                onClick = { viewModel.openSheet(ActiveSheet.SETTINGS) },
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("header_settings_button")
                    .semantics { contentDescription = "Pengaturan lanjutan" }
            ) {
                Icon(
                    imageVector = Icons.Outlined.Settings,
                    contentDescription = "Pengaturan",
                    tint = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
private fun OnboardingCard(
    state: AdvisorUiState,
    overlayGranted: Boolean,
    viewModel: SoloAdvisorViewModel,
    onPickScreenshot: () -> Unit
) {
    val allDone = overlayGranted && state.liveState.isServiceRunning
    val collapsed = state.calibration.onboardingCollapsed || allDone

    Surface(
        onClick = { viewModel.collapseOnboarding() },
        modifier = Modifier.fillMaxWidth().testTag("onboarding_toggle"),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (collapsed) "Panduan Cepat (3 langkah)" else "Bingung Mulai? Ikuti 3 Langkah Ini",
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    text = if (collapsed) "Tampil" else "Lipat",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            AnimatedVisibility(visible = !collapsed) {
                Column(
                    modifier = Modifier.padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "${if (overlayGranted) "✓" else "1."} Izinkan tampil di atas aplikasi agar panah Pilihan Utama terlihat di game.",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (overlayGranted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "2. Tekan Mulai Overlay (Baca-Saja) — mode, booster, dan perk terdeteksi otomatis (bisa dikunci manual kapan saja).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "3. Setujui tangkapan layar Android lalu buka game. Advisor 100% offline, baca-saja, dan tidak menekan apa pun.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { viewModel.openGuide(0) },
                            modifier = Modifier.weight(1.2f).height(48.dp).testTag("open_visual_guide_button")
                        ) {
                            Text(stringResource(R.string.action_open_guide))
                        }
                        OutlinedButton(
                            onClick = onPickScreenshot,
                            modifier = Modifier.weight(1f).height(48.dp)
                        ) {
                            Text("Uji Foto")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewAndHudSection(
    state: AdvisorUiState,
    viewModel: SoloAdvisorViewModel
) {
    val bestMove = (state.previewEvaluation as? EvaluationResult.Recommendations)?.moves?.firstOrNull()
    val effectiveParams = if (state.liveState.isServiceRunning) state.liveState.effectiveParams else state.params
    val effectiveMode = state.liveState.modeClassification?.mode?.takeIf { state.liveState.isServiceRunning } ?: state.mode

    BoardPreviewCard(
        board = state.previewBoard,
        details = state.previewDetails,
        profile = state.previewProfile,
        bestMove = bestMove,
        selectedFreezeCoord = state.selectedFreezeCoord,
        pipCount = state.liveState.pipCount,
        pipTotal = state.liveState.pipTotal,
        onCellTap = { viewModel.selectCellToCorrect(it) },
        onApplyCorrection = { coord, color -> viewModel.applyCellCorrection(coord, color) },
        onDismissCorrection = { viewModel.selectCellToCorrect(null) },
        onLoadSampleDemo = { viewModel.loadSampleBoardDemo() }
    )

    // Compact HUD Status Pill + collapsible Booster & Match Context controls
    var contextExpanded by remember { mutableStateOf(false) }
    var boosterMenuExpanded by remember { mutableStateOf(false) }
    val activeBoosterName = remember(effectiveParams.activeBoosterId) {
        BoosterCatalog.findById(effectiveParams.activeBoosterId)?.name ?: "Pilih Booster"
    }

    val isLastMoveUrgent = effectiveParams.movesRemaining == 1
    val isBoosterHot = effectiveParams.isBoosterReady
    val hudBorderColor = when {
        isLastMoveUrgent -> MaterialTheme.colorScheme.tertiary
        isBoosterHot -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.outline
    }
    val hudContainerColor = when {
        isLastMoveUrgent -> MaterialTheme.colorScheme.surfaceVariant
        isBoosterHot -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
        else -> MaterialTheme.colorScheme.surface
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = hudContainerColor,
        border = BorderStroke(if (isLastMoveUrgent || isBoosterHot) 1.5.dp else 1.dp, hudBorderColor)
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val movesText = "Sisa ${effectiveParams.movesRemaining ?: "-"} langkah (${effectiveParams.movesSource.badge})"
                val scoreText = "Skor ${effectiveParams.currentScore}${effectiveParams.targetScore?.let { "/$it" } ?: ""}"
                val hudTag = when {
                    isLastMoveUrgent -> " • Kritis!"
                    isBoosterHot -> " • Booster Siap"
                    else -> ""
                }
                Text(
                    text = "$movesText • $scoreText$hudTag",
                    style = MaterialTheme.typography.labelMedium,
                    color = when {
                        isLastMoveUrgent -> MaterialTheme.colorScheme.tertiary
                        isBoosterHot -> MaterialTheme.colorScheme.secondary
                        else -> MaterialTheme.colorScheme.onSurface
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (state.liveState.hudLocks.anyLocked) {
                        TextButton(
                            onClick = { viewModel.releaseAllManualLocks() },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Text(stringResource(R.string.action_release_all_locks), color = MaterialTheme.colorScheme.secondary)
                        }
                    }
                    TextButton(
                        onClick = { contextExpanded = !contextExpanded },
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("toggle_match_context")
                    ) {
                        Text(
                            if (contextExpanded) "Tutup ▲" else "Konteks ▼",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            AnimatedVisibility(visible = contextExpanded) {
                Column(
                    modifier = Modifier.padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Booster selector + Ready toggle for TimingAdvisor
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(modifier = Modifier.weight(1.4f)) {
                            OutlinedButton(
                                onClick = { boosterMenuExpanded = true },
                                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("active_booster_selector")
                            ) {
                                Text(
                                    activeBoosterName,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1
                                )
                            }
                            DropdownMenu(
                                expanded = boosterMenuExpanded,
                                onDismissRequest = { boosterMenuExpanded = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Tanpa Booster") },
                                    onClick = {
                                        viewModel.updateParams { p -> p.copy(activeBoosterId = null, isBoosterReady = false) }
                                        boosterMenuExpanded = false
                                    }
                                )
                                BoosterCatalog.allBoosters.forEach { b ->
                                    DropdownMenuItem(
                                        text = { Text("${b.name} (${b.tier.shortLabel})") },
                                        onClick = {
                                            viewModel.updateParams { p -> p.copy(activeBoosterId = b.id) }
                                            boosterMenuExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                        Surface(
                            onClick = {
                                viewModel.updateParams { p -> p.copy(isBoosterReady = !p.isBoosterReady) }
                            },
                            modifier = Modifier.weight(1f).height(48.dp).testTag("toggle_booster_ready"),
                            shape = RoundedCornerShape(10.dp),
                            color = if (effectiveParams.isBoosterReady) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(
                                1.dp,
                                if (effectiveParams.isBoosterReady) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outline
                            )
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    if (effectiveParams.isBoosterReady) "Booster Siap ✓" else "Booster Belum",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (effectiveParams.isBoosterReady) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CompactStepper(
                            label = "Skor: ${effectiveParams.currentScore}",
                            onMinus = { viewModel.updateParams { p -> p.copy(currentScore = (p.currentScore - 50).coerceAtLeast(0)) } },
                            onPlus = { viewModel.updateParams { p -> p.copy(currentScore = p.currentScore + 50) } },
                            testTagPrefix = "hud_score",
                            modifier = Modifier.weight(1f)
                        )
                        if (effectiveMode.isPvP && !effectiveMode.isHpMode) {
                            CompactStepper(
                                label = "Lawan: ${effectiveParams.opponentScore ?: 0}",
                                onMinus = { viewModel.updateParams { p -> p.copy(opponentScore = ((p.opponentScore ?: 0) - 50).coerceAtLeast(0)) } },
                                onPlus = { viewModel.updateParams { p -> p.copy(opponentScore = (p.opponentScore ?: 0) + 50) } },
                                testTagPrefix = "hud_opp",
                                modifier = Modifier.weight(1f)
                            )
                        } else if (effectiveMode.hasMoveLimit || effectiveMode.capsScoreAtCheckpoint) {
                            CompactStepper(
                                label = "Target: ${effectiveParams.targetScore ?: 600}",
                                onMinus = { viewModel.updateParams { p -> p.copy(targetScore = ((p.targetScore ?: 600) - 100).coerceAtLeast(50)) } },
                                onPlus = { viewModel.updateParams { p -> p.copy(targetScore = (p.targetScore ?: 600) + 100) } },
                                testTagPrefix = "hud_target",
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CompactStepper(
                            label = "Timer: ${effectiveParams.turnSecondsRemaining ?: 30}d",
                            onMinus = { viewModel.updateParams { p -> p.copy(turnSecondsRemaining = ((p.turnSecondsRemaining ?: 30) - 5).coerceIn(0, 300)) } },
                            onPlus = { viewModel.updateParams { p -> p.copy(turnSecondsRemaining = ((p.turnSecondsRemaining ?: 30) + 5).coerceIn(0, 300)) } },
                            testTagPrefix = "hud_timer",
                            modifier = Modifier.weight(1f)
                        )
                        if (effectiveMode == GameMode.COSMIC_RUSH) {
                            CompactStepper(
                                label = "O₂: ${effectiveParams.oxygenSeconds ?: 40}d",
                                onMinus = { viewModel.updateParams { p -> p.copy(oxygenSeconds = ((p.oxygenSeconds ?: 40) - 5).coerceIn(0, 120)) } },
                                onPlus = { viewModel.updateParams { p -> p.copy(oxygenSeconds = ((p.oxygenSeconds ?: 40) + 5).coerceIn(0, 120)) } },
                                testTagPrefix = "hud_oxygen",
                                modifier = Modifier.weight(1f)
                            )
                        } else if (effectiveMode.isRoundBased) {
                            CompactStepper(
                                label = "Ronde: ${effectiveParams.currentRound}/${effectiveParams.totalRounds}",
                                onMinus = { viewModel.updateParams { p -> p.copy(currentRound = (p.currentRound - 1).coerceIn(1, p.totalRounds)) } },
                                onPlus = { viewModel.updateParams { p -> p.copy(currentRound = (p.currentRound + 1).coerceIn(1, p.totalRounds)) } },
                                testTagPrefix = "hud_round",
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PrimaryActionSection(
    state: AdvisorUiState,
    overlayGranted: Boolean,
    onStartOverlay: () -> Unit,
    onStopOverlay: () -> Unit,
    onMoveToGame: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
    viewModel: SoloAdvisorViewModel
) {
    val running = state.liveState.isServiceRunning

    Button(
        onClick = {
            if (running) {
                onStopOverlay()
            } else if (!overlayGranted) {
                onRequestOverlayPermission()
            } else {
                onStartOverlay()
            }
        },
        colors = ButtonDefaults.buttonColors(
            containerColor = if (running) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
        ),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .testTag("toggle_overlay_button"),
        shape = RoundedCornerShape(14.dp)
    ) {
        Text(
            text = when {
                running -> stringResource(R.string.action_stop_overlay)
                !overlayGranted -> "Aktifkan Izin Overlay"
                else -> stringResource(R.string.action_start_overlay)
            },
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.width(6.dp))
        Icon(
            imageVector = when {
                running -> Icons.Outlined.Stop
                !overlayGranted -> Icons.Outlined.Shield
                else -> Icons.Outlined.PlayArrow
            },
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.size(20.dp)
        )
    }

    AnimatedVisibility(visible = running) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Overlay aktif — buka Match Masters sekarang",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = onMoveToGame,
                    modifier = Modifier.height(48.dp).testTag("move_to_game_button")
                ) {
                    Text(stringResource(R.string.action_go_to_game))
                }
            }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OutlinedButton(
            onClick = { viewModel.openSheet(ActiveSheet.CALIBRATION) },
            modifier = Modifier.weight(1f).height(48.dp).testTag("open_calibration_button")
        ) {
            Icon(Icons.Outlined.CenterFocusWeak, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text(stringResource(R.string.action_calibrate), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        OutlinedButton(
            onClick = { viewModel.openSheet(ActiveSheet.MANUAL) },
            modifier = Modifier.weight(1f).height(48.dp).testTag("open_manual_button")
        ) {
            Icon(Icons.Outlined.GridOn, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text(stringResource(R.string.action_manual), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        OutlinedButton(
            onClick = { viewModel.openSheet(ActiveSheet.PAIR) },
            modifier = Modifier.weight(1f).height(48.dp).testTag("open_pair_button")
        ) {
            Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text(stringResource(R.string.action_pair), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun RecommendationsSection(state: AdvisorUiState) {
    var showAll by remember(state.previewEvaluation) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Langkah yang disarankan", style = MaterialTheme.typography.titleMedium)

        when (val eval = state.previewEvaluation) {
            is EvaluationResult.Recommendations -> {
                val activeTelemetry = state.liveState.engineTelemetry ?: eval.telemetry
                EngineTelemetryBar(
                    telemetry = activeTelemetry,
                    thermalLabel = state.liveState.thermalLevel.label
                )
                // Timing advisor strip
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary)
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text(
                            eval.timingAdvice.shortChip,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                        Text(eval.timingAdvice.detail, style = MaterialTheme.typography.bodySmall)
                        eval.boosterTarget?.let { bt ->
                            Spacer(Modifier.height(4.dp))
                            val statusTag = when {
                                bt.missingRequirementWarning != null -> bt.missingRequirementWarning
                                bt.isPreviewOnly -> "Preview"
                                else -> "Siap"
                            }
                            Text(
                                text = "Target ${bt.shortLabel} [$statusTag] — ${bt.detailReason}" +
                                    if (bt.isEstimated) " (ESTIMATED)" else "",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        eval.degradedReason?.let { deg ->
                            Text("Catatan: $deg", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                        }
                    }
                }

                eval.moves.take(if (showAll) eval.moves.size else 3).forEach { rec ->
                    RecommendationCard(
                        rec = rec,
                        isSelected = rec.rank == state.selectedRecommendationRank,
                        onSelect = { viewModel.selectRecommendationRank(rec.rank) }
                    )
                }
                if (eval.moves.size > 3) {
                    TextButton(
                        onClick = { showAll = !showAll },
                        modifier = Modifier.fillMaxWidth().minimumInteractiveComponentSize()
                    ) {
                        Text(if (showAll) "Tampilkan lebih sedikit" else "Lihat ${eval.moves.size - 3} opsi lainnya")
                    }
                }
            }
            is EvaluationResult.OutOfMoves -> StatusNoticeCard(eval.message)
            is EvaluationResult.DeadBoard -> {
                val msg = eval.boosterTarget?.let { bt ->
                    "${eval.message}\nBooster: ${bt.shortLabel} — ${bt.detailReason}"
                } ?: eval.message
                StatusNoticeCard(msg)
            }
            is EvaluationResult.InsufficientBoard -> StatusNoticeCard(eval.message)
            null -> StatusNoticeCard(stringResource(R.string.msg_no_recommendations))
        }
    }
}

@Composable
private fun RecommendationCard(
    rec: MoveRecommendation,
    isSelected: Boolean,
    onSelect: () -> Unit
) {
    val view = LocalView.current
    val isPrimary = rec.rank == 1
    val highlight = isSelected || isPrimary
    val cardGradient = if (highlight) {
        Brush.verticalGradient(
            colors = listOf(
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f),
                MaterialTheme.colorScheme.surface
            )
        )
    } else {
        Brush.verticalGradient(
            colors = listOf(MaterialTheme.colorScheme.surface, MaterialTheme.colorScheme.surface)
        )
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                onSelect()
            },
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            if (highlight) 2.dp else 1.dp,
            if (highlight) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
        )
    ) {
        Column(
            modifier = Modifier
                .background(cardGradient)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (isPrimary) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                        border = if (isPrimary) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = if (isPrimary) 8.dp else 7.dp, vertical = 3.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (isPrimary) "Pilihan Utama" else "#${rec.rank}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = if (isPrimary) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                    Text(
                        text = rec.swap.directionLabel() + if (rec.isSpecialCombo) " ◆↔◆" else "",
                        style = MaterialTheme.typography.titleSmall,
                        color = if (isPrimary) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (rec.badgeTag.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.5f))
                    ) {
                        Text(
                            rec.badgeTag,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            if (rec.pointsEv != null && rec.pointsP25 != null && rec.pointsP90 != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    McMetricChip("Rata-rata", "%.0f".format(rec.pointsEv), Modifier.weight(1f), highlight = isPrimary)
                    McMetricChip("Bawah", "%.0f".format(rec.pointsP25), Modifier.weight(1f))
                    McMetricChip("Puncak", "%.0f".format(rec.pointsP90), Modifier.weight(1f))
                    McMetricChip("Gel.", "%.1f".format(rec.chainDepthMean ?: 1.0), Modifier.weight(1f))
                }
                Text(
                    text = buildString {
                        rec.extraCascadeProbability?.let { frequency ->
                            append("Peluang rantai %.0f%%".format(frequency * 100.0))
                            append(" • ")
                        }
                        append("${rec.simulation.guaranteedCascadeWaves} gelombang pasti")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Text(
                    text = "Poin simulasi: ${rec.simulation.directPoints} • ${rec.simulation.destroyedCount} keping • charge ${rec.chargeRange.first}–${rec.chargeRange.last}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (rec.simulation.cascadeEstimated) {
                    Text(
                        "Gelombang berikutnya bergantung refill acak; belum diketahui pasti.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
            }

            if (rec.engineTags.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    rec.engineTags.forEach { tag ->
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                        ) {
                            Text(
                                text = tag,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }

            if (rec.scoreBreakdown.isNotBlank()) {
                Text(
                    text = rec.scoreBreakdown,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Text(
                text = rec.reasons.joinToString(" • "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )

            if (rec.uncertainties.isNotEmpty()) {
                Text(
                    text = rec.uncertainties.joinToString(" • "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }
        }
    }
}

@Composable
private fun McMetricChip(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    highlight: Boolean = false
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = if (highlight) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f) else MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(
            1.dp,
            if (highlight) MaterialTheme.colorScheme.primary.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outline
        )
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = if (highlight) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun StatusNoticeCard(message: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.TipsAndUpdates,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun EngineTelemetryBar(
    telemetry: EngineTelemetry,
    thermalLabel: String
) {
    val thermalAccent = when {
        thermalLabel.contains("Tinggi", ignoreCase = true) -> MaterialTheme.colorScheme.tertiary
        thermalLabel.contains("Sedang", ignoreCase = true) || thermalLabel.contains("Hangat", ignoreCase = true) -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("engine_telemetry_bar"),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "${telemetry.presetLabel} • ${telemetry.summaryText}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, thermalAccent.copy(alpha = 0.7f))
            ) {
                Text(
                    text = thermalLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = thermalAccent,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
        }
    }
}
