package com.example.engine

import com.example.model.BoardState
import com.example.model.CellContent
import com.example.model.CellCoord
import com.example.model.EventParameters
import com.example.model.GameMode
import com.example.model.PieceColor
import com.example.model.SpecialType
import com.example.model.SwapPair
import kotlin.math.ceil
import kotlin.random.Random

/**
 * Dirichlet-smoothed empirical refill distribution learned per color profile
 * (Normal vs Assist) from real sessions. Falls back to uniform (ESTIMATED)
 * when sample counts are low so no color ever gets zero probability.
 */
data class RefillDistribution(
    val counts: Map<PieceColor, Int> = emptyMap(),
    val alphaPrior: Double = 3.0
) {
    val totalObserved: Int get() = counts.values.sum()
    val isLearned: Boolean get() = totalObserved >= 30

    fun weightsFor(palette: List<PieceColor>): Map<PieceColor, Double> =
        palette.associateWith { (counts[it] ?: 0) + alphaPrior }

    fun observe(colors: Iterable<PieceColor>): RefillDistribution {
        val next = counts.toMutableMap()
        for (c in colors) next[c] = (next[c] ?: 0) + 1
        return copy(counts = next)
    }
}

/**
 * Chain-aware Monte Carlo distribution metrics computed with Common Random Numbers (CRN).
 */
data class MonteCarloMetrics(
    val sampleCount: Int,
    val pointsP25: Double,
    val pointsMean: Double,
    val pointsP90: Double,
    val chainDepthMean: Double,
    val chainDepthP90: Double,
    val specialChainMean: Double,
    val extraMoveChainEv: Double,
    val deadBoardRisk: Double,
    val beam2PlyEv: Double,
    val opponentExpectimaxPenalty: Double,
    val extraCascadeProbability: Double,
    val isLearnedRefill: Boolean
)

object MonteCarloRefill {

    /**
     * Evaluates a single candidate swap across [sampleCount] Common Random Numbers (CRN)
     * sequences keyed by `(boardSignature, sampleIndex)` so all candidates share the
     * exact same refill streams (variance reduction + full determinism).
     */
    fun evaluateCandidate(
        board: BoardState,
        boardSignature: Long,
        pair: SwapPair,
        mode: GameMode,
        params: EventParameters,
        sampleCount: Int,
        refillDistribution: RefillDistribution,
        enableBeam2Ply: Boolean,
        enableExpectimaxPvP: Boolean,
        strategyProfile: StrategyProfile? = null,
        maxCascadeDepth: Int = CascadeSimulator.MAX_CASCADE_DEPTH,
        deadlineNanos: Long = Long.MAX_VALUE
    ): MonteCarloMetrics {
        if (sampleCount <= 0) {
            return MonteCarloMetrics(
                sampleCount = 0, pointsP25 = 0.0, pointsMean = 0.0, pointsP90 = 0.0,
                chainDepthMean = 0.0, chainDepthP90 = 0.0, specialChainMean = 0.0,
                extraMoveChainEv = 0.0, deadBoardRisk = 0.0, beam2PlyEv = 0.0,
                opponentExpectimaxPenalty = 0.0, extraCascadeProbability = 0.0,
                isLearnedRefill = refillDistribution.isLearned
            )
        }

        val strategy = strategyProfile ?: StrategyProfileResolver.resolve(mode, params)
        val palette = board.activePalette
        val weights = if (refillDistribution.isLearned) {
            refillDistribution.weightsFor(palette)
        } else {
            null
        }
        val cumWeights: DoubleArray? = if (weights != null && palette.isNotEmpty()) {
            DoubleArray(palette.size).also { arr ->
                var acc = 0.0
                for (pIdx in palette.indices) {
                    acc += (weights[palette[pIdx]] ?: 1.0).coerceAtLeast(0.05)
                    arr[pIdx] = acc
                }
            }
        } else null
        val totalWeight = cumWeights?.lastOrNull() ?: 0.0

        val pointsList = DoubleArray(sampleCount)
        val depths = DoubleArray(sampleCount)
        var completedSamples = 0
        var extraCascadeSamples = 0
        var specialChainsSum = 0.0
        var extraMovesSum = 0.0
        var deadBoards = 0
        var beamSum = 0.0
        var oppReplySum = 0.0

        for (i in 0 until sampleCount) {
            if (System.nanoTime() >= deadlineNanos) break
            // CRN seed: strictly determined by board signature + sample index
            val seed = (boardSignature xor (i.toLong() * -0x61c8864680b583ebL))
            val rng = Random(seed)
            val crnProvider: (Int, Int, Int, List<PieceColor>, Map<PieceColor, Double>?) -> PieceColor =
                { wave, col, slot, p, _ ->
                    sampleCrnColorFast(boardSignature, i, wave, col, slot, p, cumWeights, totalWeight)
                }
            val sim = CascadeSimulator.simulateSwap(
                board = board,
                pair = pair,
                mode = mode,
                params = params,
                maxCascadeDepth = maxCascadeDepth,
                refillRng = rng,
                refillWeights = weights,
                crnRefillProvider = crnProvider,
                strategyProfile = strategy,
                deadlineNanos = deadlineNanos
            )
            if (System.nanoTime() >= deadlineNanos) break
            val pts = if (strategy.capsScoreAtCheckpoint) sim.cappedCheckpointPoints.toDouble() else sim.directPoints.toDouble()

            val keepsTurn = RecommendationEngineV2.keepsTurnAfterMove(strategy, params, sim)
            val canUseBeamThisSample = enableBeam2Ply && keepsTurn
            val canUseExpectimaxThisSample = enableExpectimaxPvP && strategy.useOpponentExpectimax && !keepsTurn
            var sampleBeam = 0.0
            var sampleOppReply = 0.0
            if (!canUseBeamThisSample && !canUseExpectimaxThisSample) {
                if (!hasAnyLegalSwap(
                        board = sim.finalBoard,
                        squareMatchEnabled = strategy.squareMatchEnabled,
                        merge2Enabled = strategy.merge2Enabled
                    )
                ) {
                    deadBoards++
                }
            } else {
                val followSwaps = enumeratePrioritizedLegalSwaps(
                    board = sim.finalBoard,
                    squareMatchEnabled = strategy.squareMatchEnabled,
                    extraMoveMinMatch = strategy.extraMoveMinMatch,
                    merge2Enabled = strategy.merge2Enabled,
                    maxCheck = 8
                )
                if (System.nanoTime() >= deadlineNanos) break
                if (followSwaps.isEmpty()) {
                    deadBoards++
                } else {
                    var bestFollowVal = 0.0
                    var bestOppDanger = 0.0
                    var sampleInterrupted = false
                    for (follow in followSwaps) {
                        if (System.nanoTime() >= deadlineNanos) {
                            sampleInterrupted = true
                            break
                        }
                        val fSim = CascadeSimulator.simulateSwap(
                            board = sim.finalBoard,
                            pair = follow,
                            mode = mode,
                            params = params,
                            maxCascadeDepth = 2,
                            refillRng = null,
                            refillWeights = null,
                            strategyProfile = strategy,
                            deadlineNanos = deadlineNanos
                        )
                        if (System.nanoTime() >= deadlineNanos) {
                            sampleInterrupted = true
                            break
                        }
                        val basePts = if (strategy.capsScoreAtCheckpoint) fSim.cappedCheckpointPoints else fSim.directPoints
                        val comboBonus = if (fSim.isSpecialComboSwap) 30.0 else 0.0
                        val specialVal = fSim.createdSpecials.sumOf {
                            12.0 * RecommendationEngineV2.specialValueMultiplier(it)
                        }
                        val valScore = basePts + fSim.extraMoveCount * 18.0 + specialVal + comboBonus
                        if (valScore > bestFollowVal) bestFollowVal = valScore
                        if (canUseExpectimaxThisSample) {
                            val oppRedGain = if (strategy.redAlertActive) {
                                fSim.opponentRedCharge * 4.0
                            } else {
                                fSim.clearedRedCount * 4.0
                            }
                            val danger = valScore + fSim.triggeredSpecials.size * 10.0 + oppRedGain
                            if (danger > bestOppDanger) bestOppDanger = danger
                        }
                    }
                    if (sampleInterrupted) break
                    if (canUseBeamThisSample) sampleBeam = bestFollowVal * 0.45
                    if (canUseExpectimaxThisSample) sampleOppReply = bestOppDanger
                }
            }

            pointsList[completedSamples] = pts
            depths[completedSamples] = sim.cascadeWaves.toDouble()
            if (sim.cascadeWaves > 1) extraCascadeSamples++
            specialChainsSum += sim.specialChainCount
            extraMovesSum += sim.extraMoveCount
            beamSum += sampleBeam
            oppReplySum += sampleOppReply
            completedSamples++
        }

        if (completedSamples == 0) {
            return MonteCarloMetrics(
                sampleCount = 0, pointsP25 = 0.0, pointsMean = 0.0, pointsP90 = 0.0,
                chainDepthMean = 0.0, chainDepthP90 = 0.0, specialChainMean = 0.0,
                extraMoveChainEv = 0.0, deadBoardRisk = 0.0, beam2PlyEv = 0.0,
                opponentExpectimaxPenalty = 0.0, extraCascadeProbability = 0.0,
                isLearnedRefill = refillDistribution.isLearned
            )
        }
        val completedPoints = pointsList.copyOf(completedSamples).apply { sort() }
        val completedDepths = depths.copyOf(completedSamples).apply { sort() }
        val p25 = percentile(completedPoints, 0.25)
        val p90 = percentile(completedPoints, 0.90)
        val depthP90 = percentile(completedDepths, 0.90)

        return MonteCarloMetrics(
            sampleCount = completedSamples,
            pointsP25 = p25,
            pointsMean = completedPoints.average(),
            pointsP90 = p90,
            chainDepthMean = completedDepths.average(),
            chainDepthP90 = depthP90,
            specialChainMean = specialChainsSum / completedSamples,
            extraMoveChainEv = extraMovesSum / completedSamples,
            deadBoardRisk = deadBoards.toDouble() / completedSamples,
            beam2PlyEv = beamSum / completedSamples,
            opponentExpectimaxPenalty = oppReplySum / completedSamples,
            extraCascadeProbability = extraCascadeSamples.toDouble() / completedSamples,
            isLearnedRefill = refillDistribution.isLearned
        )
    }

    private fun sampleCrnColorFast(
        boardSig: Long,
        sampleIdx: Int,
        wave: Int,
        col: Int,
        slot: Int,
        palette: List<PieceColor>,
        cumWeights: DoubleArray?,
        totalWeight: Double
    ): PieceColor {
        // SplitMix64 deterministic coordinate-keyed mixer so every swap sees identical refill streams
        var z = boardSig +
            sampleIdx.toLong() * 0x9E3779B97F4A7C15UL.toLong() +
            wave.toLong() * 0xBF58476D1CE4E5B9UL.toLong() +
            col.toLong() * 0x94D049BB133111EBUL.toLong() +
            slot.toLong() * 0x517CC1B727220A95UL.toLong()
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
        z = z xor (z ushr 31)
        val u = ((z ushr 11) and 0x1FFFFFFFFFFFFFL).toDouble() / (1L shl 53).toDouble()
        if (cumWeights == null || totalWeight <= 0.0 || cumWeights.size != palette.size) {
            val idx = (u * palette.size).toInt().coerceIn(0, palette.size - 1)
            return palette[idx]
        }
        val pick = u * totalWeight
        for (i in cumWeights.indices) {
            if (pick <= cumWeights[i]) return palette[i]
        }
        return palette.last()
    }

    private fun percentile(sorted: DoubleArray, q: Double): Double {
        if (sorted.isEmpty()) return 0.0
        val idx = (ceil(q * sorted.size).toInt() - 1).coerceIn(0, sorted.size - 1)
        return sorted[idx]
    }

    internal fun hasAnyLegalSwap(
        board: BoardState,
        squareMatchEnabled: Boolean,
        merge2Enabled: Boolean
    ): Boolean {
        for (r in 0 until board.rows) {
            for (c in 0 until board.cols) {
                val a = CellCoord(r, c)
                if (!board.isMovable(a)) continue
                val ca = board.cellAt(a)
                val aCombo = ca is CellContent.SpecialPiece && ca.type.isCombinableSpecial
                for (b in listOf(CellCoord(r, c + 1), CellCoord(r + 1, c))) {
                    if (!board.inBounds(b.row, b.col) || !board.isMovable(b)) continue
                    val cb = board.cellAt(b)
                    if (aCombo && cb is CellContent.SpecialPiece && cb.type.isCombinableSpecial) {
                        return true
                    }
                    if (MatchDetector.mightFormMatchAfterSwap(board, a, b, squareMatchEnabled, merge2Enabled)) {
                        return true
                    }
                }
            }
        }
        return false
    }

    internal fun enumeratePrioritizedLegalSwaps(
        board: BoardState,
        squareMatchEnabled: Boolean,
        extraMoveMinMatch: Int,
        merge2Enabled: Boolean,
        maxCheck: Int
    ): List<SwapPair> {
        val scored = mutableListOf<Pair<SwapPair, Int>>()
        for (r in 0 until board.rows) {
            for (c in 0 until board.cols) {
                val a = CellCoord(r, c)
                if (!board.isMovable(a)) continue
                val ca = board.cellAt(a)
                val aCombo = ca is CellContent.SpecialPiece && ca.type.isCombinableSpecial
                for (b in listOf(CellCoord(r, c + 1), CellCoord(r + 1, c))) {
                    if (!board.inBounds(b.row, b.col) || !board.isMovable(b)) continue
                    val cb = board.cellAt(b)
                    val isCombo = aCombo && cb is CellContent.SpecialPiece && cb.type.isCombinableSpecial
                    if (isCombo) {
                        val spA = (ca as CellContent.SpecialPiece).type
                        val spB = (cb as CellContent.SpecialPiece).type
                        scored += SwapPair(a, b) to comboPriorityScore(spA, spB)
                    } else if (MatchDetector.mightFormMatchAfterSwap(board, a, b, squareMatchEnabled, merge2Enabled)) {
                        val priority = fastLocalSwapPriority(
                            board = board,
                            a = a,
                            b = b,
                            extraMoveMinMatch = extraMoveMinMatch,
                            squareMatchEnabled = squareMatchEnabled,
                            merge2Enabled = merge2Enabled
                        )
                        if (priority > 0) {
                            scored += SwapPair(a, b) to priority
                        }
                    }
                }
            }
        }
        return scored.sortedByDescending { it.second }.take(maxCheck).map { it.first }
    }

    private fun fastLocalSwapPriority(
        board: BoardState,
        a: CellCoord,
        b: CellCoord,
        extraMoveMinMatch: Int,
        squareMatchEnabled: Boolean,
        merge2Enabled: Boolean
    ): Int {
        val colA = colorOfMovable(board.cellAt(a))
        val colB = colorOfMovable(board.cellAt(b))
        val s1 = if (colB != null) localMatchScoreAt(board, a, colB, a, b, colA, colB, extraMoveMinMatch, squareMatchEnabled, merge2Enabled) else 0
        val s2 = if (colA != null) localMatchScoreAt(board, b, colA, a, b, colA, colB, extraMoveMinMatch, squareMatchEnabled, merge2Enabled) else 0
        return s1 + s2
    }

    private fun colorOfMovable(cell: CellContent): PieceColor? = when (cell) {
        is CellContent.ColorPiece -> if (cell.blocker.isImmovable) null else cell.color
        is CellContent.SpecialPiece -> if (cell.blocker.isImmovable) null else cell.baseColor
        else -> null
    }

    private fun colorAfterSwap(
        board: BoardState,
        r: Int,
        c: Int,
        a: CellCoord,
        b: CellCoord,
        colA: PieceColor?,
        colB: PieceColor?
    ): PieceColor? = when {
        r == a.row && c == a.col -> colB
        r == b.row && c == b.col -> colA
        else -> colorOfMovable(board.cellAt(r, c))
    }

    private fun localMatchScoreAt(
        board: BoardState,
        center: CellCoord,
        target: PieceColor,
        a: CellCoord,
        b: CellCoord,
        colA: PieceColor?,
        colB: PieceColor?,
        extraMoveMinMatch: Int,
        squareMatchEnabled: Boolean,
        merge2Enabled: Boolean
    ): Int {
        val r = center.row
        val c = center.col
        var h = 1
        var cc = c - 1
        while (cc >= 0 && colorAfterSwap(board, r, cc, a, b, colA, colB) == target) { h++; cc-- }
        cc = c + 1
        while (cc < board.cols && colorAfterSwap(board, r, cc, a, b, colA, colB) == target) { h++; cc++ }
        var v = 1
        var rr = r - 1
        while (rr >= 0 && colorAfterSwap(board, rr, c, a, b, colA, colB) == target) { v++; rr-- }
        rr = r + 1
        while (rr < board.rows && colorAfterSwap(board, rr, c, a, b, colA, colB) == target) { v++; rr++ }

        val maxLine = maxOf(h, v)
        val isTL = h >= 3 && v >= 3
        val hasSq = squareMatchEnabled && hasLocalSquare(board, r, c, target, a, b, colA, colB)
        if (maxLine < 3 && !hasSq && !(merge2Enabled && maxLine >= 2)) return 0

        var score = maxLine + (if (isTL) 3 else 0)
        if (maxLine >= 5) score += 33
        else if (isTL) score += 23
        else if (hasSq) score += 25
        else if (maxLine == 4) score += 15
        if (maxLine >= extraMoveMinMatch.coerceIn(3, 6) || hasSq || (merge2Enabled && maxLine == 2)) score += 20
        return score
    }

    private fun hasLocalSquare(
        board: BoardState,
        r: Int,
        c: Int,
        target: PieceColor,
        a: CellCoord,
        b: CellCoord,
        colA: PieceColor?,
        colB: PieceColor?
    ): Boolean {
        for (dr in -1..0) {
            for (dc in -1..0) {
                val tr = r + dr
                val lc = c + dc
                if (tr >= 0 && lc >= 0 && tr + 1 < board.rows && lc + 1 < board.cols) {
                    if (colorAfterSwap(board, tr, lc, a, b, colA, colB) == target &&
                        colorAfterSwap(board, tr, lc + 1, a, b, colA, colB) == target &&
                        colorAfterSwap(board, tr + 1, lc, a, b, colA, colB) == target &&
                        colorAfterSwap(board, tr + 1, lc + 1, a, b, colA, colB) == target
                    ) return true
                }
            }
        }
        return false
    }

    private fun comboPriorityScore(a: SpecialType, b: SpecialType): Int {
        val hasLt = a == SpecialType.LIGHTNING || b == SpecialType.LIGHTNING
        val hasBomb = a == SpecialType.BOMB || b == SpecialType.BOMB
        return when {
            a == SpecialType.LIGHTNING && b == SpecialType.LIGHTNING -> 160
            hasLt && hasBomb -> 145
            hasLt -> 135
            a == SpecialType.BOMB && b == SpecialType.BOMB -> 125
            hasBomb -> 118
            else -> 105
        }
    }
}
