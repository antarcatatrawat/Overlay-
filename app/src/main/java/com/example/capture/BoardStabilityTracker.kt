package com.example.capture

import com.example.engine.MoveRecommendation
import com.example.model.BoardState
import com.example.vision.ColorProfileKind

/**
 * Guards against animation frames, lobby screens, FLAG_SECURE black frames,
 * and mid-match color profile flicker. Also handles hysteresis for the #1 overlay arrow.
 */
class BoardStabilityTracker {
    private var lastBoard: BoardState? = null
    private var lastSignature: Long? = null
    private var stableStreak: Int = 0
    private var darkFrameStreak: Int = 0
    private var lobbyStreak: Int = 0
    private var pendingProfile: ColorProfileKind? = null
    private var pendingProfileStreak: Int = 0
    private var committedProfile: ColorProfileKind = ColorProfileKind.NORMAL

    fun observeFrame(
        board: BoardState,
        isVeryDarkFrame: Boolean,
        detectedProfile: ColorProfileKind,
        profileMargin: Float
    ): FrameStabilityDecision {
        if (isVeryDarkFrame) {
            darkFrameStreak++
            stableStreak = 0
            return FrameStabilityDecision(
                isStable = false,
                isBlockedOrBlack = darkFrameStreak >= 2,
                isLobbyOrMenu = false,
                shouldAutoUnlockManualLocks = false,
                profileToUse = committedProfile
            )
        }
        darkFrameStreak = 0

        val unknownRatio = board.unknownRatio()
        if (unknownRatio > 0.65f) {
            stableStreak = 0
            if (unknownRatio > 0.78f) {
                lobbyStreak++
            } else {
                lobbyStreak = 0
            }
            return FrameStabilityDecision(
                isStable = false,
                isBlockedOrBlack = false,
                isLobbyOrMenu = lobbyStreak >= 2,
                shouldAutoUnlockManualLocks = lobbyStreak == 4,
                profileToUse = committedProfile
            )
        }
        lobbyStreak = 0

        // 2-frame profile hysteresis prevents Normal <-> Assist oscillation
        if (detectedProfile != committedProfile && profileMargin >= 0.045f) {
            if (pendingProfile == detectedProfile) {
                pendingProfileStreak++
                if (pendingProfileStreak >= 2) {
                    committedProfile = detectedProfile
                    pendingProfile = null
                    pendingProfileStreak = 0
                }
            } else {
                pendingProfile = detectedProfile
                pendingProfileStreak = 1
            }
        } else {
            pendingProfile = null
            pendingProfileStreak = 0
        }

        val sig = board.signature()
        val prevBoard = lastBoard
        val shimmerTol = if (unknownRatio <= 0.45f) 4 else 3
        // Shimmer-tolerant stability: signature matches OR at most shimmerTol cells differ out of total grid
        val isConsistent = sig == lastSignature ||
            (prevBoard != null && board.differenceCount(prevBoard) <= shimmerTol)

        if (isConsistent) {
            stableStreak++
        } else {
            stableStreak = 1
        }
        lastBoard = board
        lastSignature = sig

        return FrameStabilityDecision(
            isStable = stableStreak >= 2,
            isBlockedOrBlack = false,
            isLobbyOrMenu = false,
            shouldAutoUnlockManualLocks = false,
            profileToUse = committedProfile
        )
    }

    fun reset() {
        lastBoard = null
        lastSignature = null
        stableStreak = 0
        darkFrameStreak = 0
        lobbyStreak = 0
        pendingProfile = null
        pendingProfileStreak = 0
    }
}

data class FrameStabilityDecision(
    val isStable: Boolean,
    val isBlockedOrBlack: Boolean,
    val isLobbyOrMenu: Boolean,
    val shouldAutoUnlockManualLocks: Boolean,
    val profileToUse: ColorProfileKind
)

/**
 * Hysteresis stabilizer so the #1 overlay marker never flickers between
 * nearly-equal utility candidates across frames.
 */
class OverlayRecommendationStabilizer {
    private var lastBoardSig: Long? = null
    private var lastBest: MoveRecommendation? = null

    fun stabilize(boardSig: Long, ranked: List<MoveRecommendation>): MoveRecommendation? {
        val fresh = ranked.firstOrNull() ?: return null
        val prev = lastBest
        if (boardSig == lastBoardSig && prev != null) {
            val prevInFresh = ranked.firstOrNull { it.swap.canonical() == prev.swap.canonical() }
            if (prevInFresh != null &&
                prevInFresh.priorityTier == fresh.priorityTier &&
                (fresh.utilityScore - prevInFresh.utilityScore) < 3.0
            ) {
                lastBest = prevInFresh
                return prevInFresh
            }
        }
        lastBoardSig = boardSig
        lastBest = fresh
        return fresh
    }

    fun reset() {
        lastBoardSig = null
        lastBest = null
    }
}
