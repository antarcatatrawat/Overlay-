package com.example.engine

import com.example.model.BoardState
import com.example.model.CellContent
import com.example.model.CellCoord
import com.example.model.EventParameters
import com.example.model.GameMode
import com.example.model.ModifierId
import com.example.model.PermanentMutation
import com.example.model.PieceColor
import com.example.model.SpecialType
import com.example.model.SwapPair
import kotlin.random.Random

/**
 * Deterministic / MC-capable cascade simulator featuring:
 * - BFS Queue special chain propagation with visited guard (zero infinite loops)
 * - 2-special swap combinations (including Lightning x2 doubling)
 * - Normal & Anti-Gravity refill
 * - Official Daily Mode & Modifier physics (Arcade Man, Drillin' Down, Laser Matches,
 *   The Floor Is Lava, Color Crush, Color Crystals, Special O Rama, Merge 2, Extra Moves X,
 *   Jungle Jam Leaf, Plunder Pirates Chest, Vegas Views 3x, Lights Up, Frozen Feud)
 * - Explicit Unknown refills in deterministic mode OR CRN Random refills in MC mode
 * - Range-based booster charge accounting (lower = direct blue, upper = all cleared blue)
 * - Score Rally checkpoint capping + carryover metrics
 */
data class SimulationResult(
    val finalBoard: BoardState,
    val directPoints: Int,
    val cappedCheckpointPoints: Int,
    val destroyedCount: Int,
    val cascadeWaves: Int,
    val createdSpecials: List<SpecialType>,
    val triggeredSpecials: List<SpecialType>,
    val specialChainCount: Int,
    val extraMoveCount: Int,
    val chargeBlueLower: Int,
    val chargeBlueUpper: Int,
    val opponentRedCharge: Int,
    val mushroomsTriggered: Int,
    val clearedCoords: Set<CellCoord>,
    val cascadeEstimated: Boolean,
    val isSpecialComboSwap: Boolean,
    val lavaTriggeredCols: Set<Int> = emptySet(),
    val chestChargeBonus: Int = 0,
    val thawedFrozenCount: Int = 0,
    val touchedHorizontalOnly: Boolean = false,
    val touchedVerticalOnly: Boolean = false,
    val clearedPurpleCount: Int = 0,
    val lightsUpHit: Boolean = false,
    val clearedLeafCount: Int = 0,
    val guaranteedCascadeWaves: Int = 0,
    val clearedRedCount: Int = 0,
    val clearedGreenCount: Int = 0,
    val clearedYellowCount: Int = 0,
    val includesBonusColorEnergy: Boolean = false
)

object CascadeSimulator {
    const val MAX_CASCADE_DEPTH = 8

    /**
     * Simulates a single swap from [board].
     * If [refillRng] is null, refilled cells are marked [CellContent.Unknown] (honest deterministic path).
     * If [refillRng] is provided (Common Random Numbers in Monte Carlo), refilled cells and Lightning
     * strikes are sampled from [refillWeights] / uniform active palette.
     */
    fun simulateSwap(
        board: BoardState,
        pair: SwapPair,
        mode: GameMode,
        params: EventParameters,
        maxCascadeDepth: Int = MAX_CASCADE_DEPTH,
        refillRng: Random? = null,
        refillWeights: Map<PieceColor, Double>? = null,
        crnRefillProvider: ((wave: Int, col: Int, slotFromEdge: Int, palette: List<PieceColor>, weights: Map<PieceColor, Double>?) -> PieceColor)? = null,
        strategyProfile: StrategyProfile? = null,
        deadlineNanos: Long = Long.MAX_VALUE
    ): SimulationResult {
        val strategy = strategyProfile ?: StrategyProfileResolver.resolve(mode, params)
        val originalA = board.cellAt(pair.a)
        val originalB = board.cellAt(pair.b)
        val isCombo = (originalA is CellContent.SpecialPiece && originalA.type.isCombinableSpecial) &&
            (originalB is CellContent.SpecialPiece && originalB.type.isCombinableSpecial)

        val swappedBoard = board.swapped(pair)
        val activeSpecialTrigger = if (isCombo) setOf(pair.a, pair.b) else emptySet()

        // Track cumulative metrics across cascade waves
        var curBoard = swappedBoard
        var totalPoints = 0
        var totalDestroyed = 0
        var waves = 0
        var guaranteedWaves = 0
        var extraMoves = 0
        var chargeLower = 0
        var chargeUpper = 0
        var opponentRed = 0
        var mushrooms = 0
        var specialChains = 0
        var estimated = false
        val createdSpecials = mutableListOf<SpecialType>()
        val triggeredSpecials = mutableListOf<SpecialType>()
        val initialCleared = mutableSetOf<CellCoord>()
        val pendingAutoExplode = mutableSetOf<CellCoord>()

        val lavaHits = params.floorIsLavaHits.toMutableMap()
        val lavaTriggeredCols = mutableSetOf<Int>()
        var chestBonusTotal = 0
        var thawedCount = 0
        var purpleCleared = 0
        var redCleared = 0
        var greenCleared = 0
        var yellowCleared = 0
        var includesBonusColorEnergy = false
        var leafCleared = 0
        var lightsUpHit = false
        var firstWaveHasH = false
        var firstWaveHasV = false

        val preferredSpawns = setOf(pair.a, pair.b)
        val bombRadius = if (PermanentMutation.BOMBS_BIGGER_BLAST in params.activeMutations) 2 else 1
        val autoExplodeNewSpecials = strategy.autoExplodeSpecials
        val colorCrystalsActive = ModifierId.COLOR_CRYSTALS in strategy.effectiveModifiers ||
            strategy.effectiveModeId == "color_crystals"
        val hasDeterministicMode = refillRng == null && crnRefillProvider == null

        val cascadeLimit = maxCascadeDepth.coerceIn(1, MAX_CASCADE_DEPTH)
        var firstWave = true
        while (waves < cascadeLimit && System.nanoTime() < deadlineNanos) {
            val matches = MatchDetector.detect(
                board = curBoard,
                squareMatchEnabled = strategy.squareMatchEnabled,
                preferredSpawnCells = if (firstWave) preferredSpawns else emptySet(),
                extraMoveMinMatch = strategy.extraMoveMinMatch,
                merge2Enabled = strategy.merge2Enabled
            )
            val comboActive = firstWave && isCombo
            val hasAutoExplode = pendingAutoExplode.isNotEmpty()
            if (matches.isEmpty() && !comboActive && !hasAutoExplode) break
            val waveStartsFullyKnown = hasDeterministicMode && curBoard.unknownCount() == 0 && !estimated

            waves++
            if (waveStartsFullyKnown) guaranteedWaves++
            val waveSeedToClear = mutableSetOf<CellCoord>()
            val spawns = mutableMapOf<CellCoord, CellContent.SpecialPiece>()

            if (hasAutoExplode) {
                waveSeedToClear.addAll(pendingAutoExplode)
                pendingAutoExplode.clear()
            }

            if (comboActive) {
                waveSeedToClear.addAll(activeSpecialTrigger)
                val spA = originalA.type
                val spB = originalB.type
                triggeredSpecials.add(spA)
                triggeredSpecials.add(spB)
                val isDoubleLightning = spA == SpecialType.LIGHTNING && spB == SpecialType.LIGHTNING
                expandComboEffects(
                    board = curBoard,
                    center = pair.b,
                    spA = spA,
                    spB = spB,
                    bombRadius = bombRadius,
                    isDoubleLightning = isDoubleLightning,
                    outToClear = waveSeedToClear,
                    rng = refillRng,
                    colorCrystalsActive = colorCrystalsActive
                )
                if (isDoubleLightning || spA == SpecialType.LIGHTNING || spB == SpecialType.LIGHTNING) {
                    if (hasDeterministicMode) estimated = true
                }
            }

            var directBlueThisWave = 0
            var directRedThisWave = 0
            var waveGrantsExtraMove = false
            val waveLavaCols = mutableSetOf<Int>()
            for (group in matches) {
                waveSeedToClear.addAll(group.cells)
                if (group.grantsExtraMove) waveGrantsExtraMove = true
                if (firstWave) {
                    if (group.isHorizontalRun) firstWaveHasH = true
                    if (group.isVerticalRun) firstWaveHasV = true
                }

                val isStandardFiller = group.color in strategy.effectiveFillerColors ||
                    (strategy.sharedEnergyRed && group.color == PieceColor.RED)
                val isBonusEnergy = !isStandardFiller &&
                    PermanentMutation.COLOR_BONUS_ENERGY in params.activeMutations
                if (isBonusEnergy) includesBonusColorEnergy = true
                if ((isStandardFiller || isBonusEnergy) && firstWave) directBlueThisWave += group.cells.size
                if (strategy.redAlertActive && group.color == PieceColor.RED && firstWave) {
                    directRedThisWave += group.cells.size
                }

                val spawnType = group.spawnSpecial
                if (spawnType != null) {
                    val finalType = if (strategy.lightningStrike) SpecialType.LIGHTNING else spawnType
                    spawns[group.spawnCoord] = CellContent.SpecialPiece(
                        type = finalType,
                        baseColor = group.color
                    )
                    createdSpecials += finalType
                } else if (strategy.specialORama) {
                    val fallbackType = if (strategy.lightningStrike) {
                        SpecialType.LIGHTNING
                    } else if (group.isVerticalRun && !group.isHorizontalRun) {
                        SpecialType.ARROW_V
                    } else {
                        SpecialType.ARROW_H
                    }
                    spawns[group.spawnCoord] = CellContent.SpecialPiece(
                        type = fallbackType,
                        baseColor = group.color
                    )
                    createdSpecials += fallbackType
                }

                // Arcade Man OR Permanent mutation line blasts on match orientation
                if ((strategy.arcadeLineBlast || PermanentMutation.HORIZONTAL_ROW_BLAST in params.activeMutations) && group.isHorizontalRun) {
                    val row = group.spawnCoord.row
                    for (c in 0 until curBoard.cols) waveSeedToClear.add(CellCoord(row, c))
                }
                if ((strategy.arcadeLineBlast || PermanentMutation.VERTICAL_COL_BLAST in params.activeMutations) && group.isVerticalRun) {
                    val col = group.spawnCoord.col
                    for (r in 0 until curBoard.rows) waveSeedToClear.add(CellCoord(r, col))
                }

                // Drillin' Down: match clears everything in fall direction in the same column
                if (strategy.drillDownBlast) {
                    for (cellCoord in group.cells) {
                        if (strategy.antiGravity) {
                            for (rr in 0 until cellCoord.row) {
                                waveSeedToClear.add(CellCoord(rr, cellCoord.col))
                            }
                        } else {
                            for (rr in (cellCoord.row + 1) until curBoard.rows) {
                                waveSeedToClear.add(CellCoord(rr, cellCoord.col))
                            }
                        }
                    }
                }

                // Laser Matches: blast outwards in match direction up to next same-color tile
                if (strategy.laserMatchBlast) {
                    if (group.isHorizontalRun) {
                        val rowsTouched = group.cells.groupBy { it.row }
                        for ((r, rowCells) in rowsTouched) {
                            if (rowCells.size >= 2) {
                                val minC = rowCells.minOf { it.col }
                                val maxC = rowCells.maxOf { it.col }
                                for (c in (minC - 1) downTo 0) {
                                    val tc = CellCoord(r, c)
                                    waveSeedToClear.add(tc)
                                    if (curBoard.colorOf(tc) == group.color) break
                                }
                                for (c in (maxC + 1) until curBoard.cols) {
                                    val tc = CellCoord(r, c)
                                    waveSeedToClear.add(tc)
                                    if (curBoard.colorOf(tc) == group.color) break
                                }
                            }
                        }
                    }
                    if (group.isVerticalRun) {
                        val colsTouched = group.cells.groupBy { it.col }
                        for ((c, colCells) in colsTouched) {
                            if (colCells.size >= 2) {
                                val minR = colCells.minOf { it.row }
                                val maxR = colCells.maxOf { it.row }
                                for (r in (minR - 1) downTo 0) {
                                    val tc = CellCoord(r, c)
                                    waveSeedToClear.add(tc)
                                    if (curBoard.colorOf(tc) == group.color) break
                                }
                                for (r in (maxR + 1) until curBoard.rows) {
                                    val tc = CellCoord(r, c)
                                    waveSeedToClear.add(tc)
                                    if (curBoard.colorOf(tc) == group.color) break
                                }
                            }
                        }
                    }
                }

                // Color Crush: non-energy match blasts all pieces of the same color on board
                if (strategy.colorCrushNonEnergy && group.color != PieceColor.RED && group.color != PieceColor.BLUE) {
                    for (r in 0 until curBoard.rows) {
                        for (c in 0 until curBoard.cols) {
                            val tc = CellCoord(r, c)
                            if (curBoard.colorOf(tc) == group.color) {
                                waveSeedToClear.add(tc)
                            }
                        }
                    }
                }

                // The Floor Is Lava: 2nd hit on the same column explodes the entire column
                if (strategy.floorIsLavaEnabled) {
                    val touchedCols = group.cells.map { it.col }.toSet()
                    for (col in touchedCols) {
                        val prior = lavaHits[col] ?: if (params.activeTargetColumn == col) 1 else 0
                        if (prior >= 1) {
                            for (r in 0 until curBoard.rows) waveSeedToClear.add(CellCoord(r, col))
                            lavaHits[col] = 0
                            lavaTriggeredCols += col
                            waveLavaCols += col
                        } else {
                            lavaHits[col] = 1
                        }
                    }
                }

                // Thaw neighboring frozen pieces whenever a match occurs adjacent to them
                for (cellCoord in group.cells) {
                    val r0 = cellCoord.row
                    val c0 = cellCoord.col
                    for (d in 0 until 4) {
                        val nr = r0 + D_ROW[d]
                        val nc = c0 + D_COL[d]
                        if (curBoard.inBounds(nr, nc)) {
                            val nb = curBoard.cellAt(nr, nc)
                            val isFrozen = (nb is CellContent.ColorPiece && nb.blocker.frozen) ||
                                (nb is CellContent.SpecialPiece && nb.blocker.frozen)
                            if (isFrozen && waveSeedToClear.add(CellCoord(nr, nc))) {
                                thawedCount++
                            }
                        }
                    }
                }
            }
            // Match Masters grants at most 1 extra move per swap turn (no unrealistic stacking)
            if (extraMoves == 0 && waveGrantsExtraMove) extraMoves = 1

            // BFS Queue propagation for any specials caught in waveSeedToClear (anti-loop!)
            val allToClear = mutableSetOf<CellCoord>()
            val visitedSpecials = mutableSetOf<CellCoord>()
            if (comboActive) visitedSpecials.addAll(activeSpecialTrigger)
            val queue = ArrayDeque<CellCoord>()
            for (coord in waveSeedToClear) {
                if (allToClear.add(coord)) queue.add(coord)
            }

            val waveTriggeredSpecials = mutableListOf<SpecialType>()
            if (comboActive) {
                waveTriggeredSpecials.add(originalA.type)
                waveTriggeredSpecials.add(originalB.type)
            }
            while (queue.isNotEmpty()) {
                val coord = queue.removeFirst()
                val cell = curBoard.cellAt(coord)
                if (cell is CellContent.SpecialPiece && coord !in visitedSpecials) {
                    visitedSpecials.add(coord)
                    triggeredSpecials += cell.type
                    waveTriggeredSpecials += cell.type
                    specialChains++
                    if (cell.type == SpecialType.MUSHROOM) mushrooms++
                    val expanded = expandSingleSpecial(
                        board = curBoard,
                        coord = coord,
                        type = cell.type,
                        bombRadius = bombRadius,
                        rng = refillRng,
                        colorCrystalsActive = colorCrystalsActive
                    )
                    if (cell.type == SpecialType.LIGHTNING && hasDeterministicMode) {
                        estimated = true
                    }
                    for (target in expanded) {
                        if (allToClear.add(target)) queue.add(target)
                    }
                }
            }

            if (firstWave) {
                initialCleared.addAll(allToClear)
                chargeLower += directBlueThisWave
            }

            // Compute wave points & charge upper bound
            var waveBlue = 0
            var waveRed = 0
            var wavePoints = 0.0
            var nonEmptyCleared = 0
            var scoredSum = 0.0
            var scoredCount = 0
            val mushroomMult = params.activeMushroomMultiplier.coerceAtLeast(1f)
            val mutationExtra = if (PermanentMutation.COLOR_EXTRA_VALUE in params.activeMutations) 2 else 0
            for (coord in allToClear) {
                val cell = curBoard.cellAt(coord)
                if (cell == CellContent.Empty || cell == CellContent.Unknown) continue
                nonEmptyCleared++
                val color = curBoard.colorOf(coord)
                val colMult = params.columnMultipliers[coord.col] ?: 1f
                val vegasMult = if (strategy.vegasViewsEnabled && coord in params.highlightedSpots) 3.0 else 1.0
                val lightsMult = if (strategy.lightsUpEnabled && params.activeTargetColumn == coord.col) {
                    lightsUpHit = true
                    1.5
                } else {
                    1.0
                }
                if (color != null) {
                    when (color) {
                        PieceColor.PURPLE -> purpleCleared++
                        PieceColor.RED -> redCleared++
                        PieceColor.GREEN -> greenCleared++
                        PieceColor.YELLOW -> yellowCleared++
                        else -> Unit
                    }
                    val baseVal = params.scoreValueFor(color) + mutationExtra
                    val pts = baseVal * colMult * mushroomMult * vegasMult * lightsMult
                    wavePoints += pts
                    scoredSum += pts
                    scoredCount++
                    val isStandardFiller = color in strategy.effectiveFillerColors ||
                        (strategy.sharedEnergyRed && color == PieceColor.RED)
                    val isBonusEnergy = !isStandardFiller &&
                        PermanentMutation.COLOR_BONUS_ENERGY in params.activeMutations
                    if (isBonusEnergy) includesBonusColorEnergy = true
                    if (isStandardFiller || isBonusEnergy) waveBlue++
                    if (strategy.redAlertActive && color == PieceColor.RED) waveRed++
                } else if (cell is CellContent.SpecialPiece) {
                    val baseSpecialPts = when (cell.type) {
                        SpecialType.LEAF -> {
                            leafCleared++
                            (strategy.jungleJamLeafValue ?: 3).toDouble()
                        }
                        SpecialType.CHEST -> {
                            val chestPts = strategy.blunderOrChestChargeValue
                            if (chestPts != null) {
                                chestBonusTotal += chestPts
                                chargeLower += chestPts
                                waveBlue += chestPts
                            }
                            3.0
                        }
                        else -> 2.0
                    }
                    val pts = baseSpecialPts * colMult * mushroomMult * vegasMult * lightsMult
                    wavePoints += pts
                    scoredSum += pts
                    scoredCount++
                }
            }
            if (comboActive) wavePoints += 6.0 * mushroomMult
            if (waveLavaCols.isNotEmpty()) wavePoints += waveLavaCols.size * 6.0

            // Apply deterministic Lightning expected bonus on ANY wave where Lightning triggers (weighted by board avg tile value)
            if (hasDeterministicMode) {
                val lightningCount = waveTriggeredSpecials.count { it == SpecialType.LIGHTNING }
                if (lightningCount > 0) {
                    val validBoardTiles = curBoard.cells.count { it !is CellContent.Empty && it !is CellContent.Unknown }
                    val otherSpecials = waveTriggeredSpecials.count { it != SpecialType.LIGHTNING }
                    val hasArrow = waveTriggeredSpecials.any { it == SpecialType.ARROW_H || it == SpecialType.ARROW_V }
                    val hasBomb = waveTriggeredSpecials.any { it == SpecialType.BOMB }
                    val expectedTargets = when {
                        comboActive && lightningCount >= 2 -> minOf(26, validBoardTiles)
                        comboActive && hasArrow -> minOf(nonEmptyCleared + 18, validBoardTiles)
                        comboActive && hasBomb -> minOf(nonEmptyCleared + 16, validBoardTiles)
                        otherSpecials > 0 -> minOf(nonEmptyCleared + 10 * lightningCount, validBoardTiles)
                        else -> minOf(13 * lightningCount, validBoardTiles)
                    }
                    val estExtra = (expectedTargets - nonEmptyCleared).coerceAtLeast(0)
                    val avgVal = if (scoredCount > 0) (scoredSum / scoredCount) else avgBoardTileValue(curBoard, params, mutationExtra, mushroomMult)
                    wavePoints += estExtra * avgVal
                    totalDestroyed += estExtra
                    estimated = true
                }
            }

            chargeUpper += if (firstWave) maxOf(waveBlue, directBlueThisWave) else waveBlue
            opponentRed += if (firstWave) maxOf(waveRed, directRedThisWave) else waveRed
            totalPoints += wavePoints.toInt()
            totalDestroyed += nonEmptyCleared

            // Track Chest positions before gravity for Plunder Pirates drop-to-edge bonus
            val chestDropRow = if (strategy.antiGravity) 0 else curBoard.rows - 1
            val prevChestBottomCols = if (strategy.blunderOrChestChargeValue != null) {
                (0 until curBoard.cols).filter { c ->
                    val cell = curBoard.cellAt(chestDropRow, c)
                    cell is CellContent.SpecialPiece && cell.type == SpecialType.CHEST
                }.toSet()
            } else emptySet()

            // Clear & spawn new specials, then apply gravity (tracking spawned coordinates exactly)
            val clearedCells = curBoard.cells.toMutableList()
            for (coord in allToClear) {
                val idx = curBoard.indexOf(coord.row, coord.col)
                clearedCells[idx] = spawns[coord] ?: CellContent.Empty
            }
            val trackSpawnCoords = autoExplodeNewSpecials && spawns.isNotEmpty() && waves < cascadeLimit
            val postGravitySpawnCoords = if (trackSpawnCoords) mutableSetOf<CellCoord>() else null
            curBoard = applyGravityAndRefill(
                board = curBoard.copy(cells = clearedCells),
                antiGravity = strategy.antiGravity,
                refillRng = refillRng,
                refillWeights = refillWeights,
                wave = waves,
                crnRefillProvider = crnRefillProvider,
                trackedCoords = if (trackSpawnCoords) spawns.keys else emptySet(),
                outTrackedCoords = postGravitySpawnCoords
            )

            // Plunder Pirates: Chest reaching bottom/top edge grants +5 PvP / +3 Solo-Party-Showdown-Rumble charge
            val chestVal = strategy.blunderOrChestChargeValue
            if (chestVal != null) {
                for (c in 0 until curBoard.cols) {
                    if (c !in prevChestBottomCols) {
                        val edgeCell = curBoard.cellAt(chestDropRow, c)
                        if (edgeCell is CellContent.SpecialPiece && edgeCell.type == SpecialType.CHEST) {
                            chestBonusTotal += chestVal
                            chargeLower += chestVal
                            chargeUpper += chestVal
                        }
                    }
                }
            }

            // Queue ONLY newly spawned specials (by tracked post-gravity coordinates) to auto-explode
            if (postGravitySpawnCoords != null && postGravitySpawnCoords.isNotEmpty()) {
                for (coord in postGravitySpawnCoords) {
                    if (curBoard.cellAt(coord) is CellContent.SpecialPiece) {
                        pendingAutoExplode.add(coord)
                    }
                }
            }

            if (hasDeterministicMode && curBoard.unknownCount() > board.unknownCount()) {
                estimated = true
            }
            firstWave = false
        }

        // Enforce official Score Rally cap: points beyond next checkpoint are wasted!
        val cappedPoints = if (strategy.capsScoreAtCheckpoint) {
            val gap = params.nextCheckpointGap()
            if (gap != null) minOf(totalPoints, gap) else totalPoints
        } else {
            totalPoints
        }

        return SimulationResult(
            finalBoard = curBoard,
            directPoints = totalPoints,
            cappedCheckpointPoints = cappedPoints,
            destroyedCount = totalDestroyed,
            cascadeWaves = waves,
            createdSpecials = createdSpecials,
            triggeredSpecials = triggeredSpecials,
            specialChainCount = specialChains,
            extraMoveCount = extraMoves,
            chargeBlueLower = chargeLower,
            chargeBlueUpper = chargeUpper,
            opponentRedCharge = opponentRed,
            mushroomsTriggered = mushrooms,
            clearedCoords = initialCleared,
            cascadeEstimated = estimated,
            isSpecialComboSwap = isCombo,
            lavaTriggeredCols = lavaTriggeredCols,
            chestChargeBonus = chestBonusTotal,
            thawedFrozenCount = thawedCount,
            touchedHorizontalOnly = firstWaveHasH && !firstWaveHasV,
            touchedVerticalOnly = firstWaveHasV && !firstWaveHasH,
            clearedPurpleCount = purpleCleared,
            lightsUpHit = lightsUpHit,
            clearedLeafCount = leafCleared,
            guaranteedCascadeWaves = guaranteedWaves,
            clearedRedCount = redCleared,
            clearedGreenCount = greenCleared,
            clearedYellowCount = yellowCleared,
            includesBonusColorEnergy = includesBonusColorEnergy
        )
    }

    private val D_ROW = intArrayOf(-1, 1, 0, 0)
    private val D_COL = intArrayOf(0, 0, -1, 1)

    private fun avgBoardTileValue(
        board: BoardState,
        params: EventParameters,
        mutationExtra: Int,
        mushroomMult: Float
    ): Double {
        var sum = 0.0
        var count = 0
        for (c in 0 until board.cols) {
            val colMult = params.columnMultipliers[c] ?: 1f
            for (r in 0 until board.rows) {
                val col = board.colorOf(CellCoord(r, c)) ?: continue
                sum += (params.scoreValueFor(col) + mutationExtra) * colMult * mushroomMult
                count++
            }
        }
        return if (count > 0) sum / count else 1.0
    }

    private fun validTargetCoords(board: BoardState): List<CellCoord> = buildList {
        for (r in 0 until board.rows) {
            for (c in 0 until board.cols) {
                val cell = board.cellAt(r, c)
                if (cell is CellContent.ColorPiece || cell is CellContent.SpecialPiece) {
                    add(CellCoord(r, c))
                }
            }
        }
    }

    private fun expandSingleSpecial(
        board: BoardState,
        coord: CellCoord,
        type: SpecialType,
        bombRadius: Int,
        rng: Random?,
        colorCrystalsActive: Boolean = false
    ): List<CellCoord> {
        val out = mutableListOf<CellCoord>()
        when (type) {
            SpecialType.ARROW_H -> {
                for (c in 0 until board.cols) out += CellCoord(coord.row, c)
            }
            SpecialType.ARROW_V -> {
                for (r in 0 until board.rows) out += CellCoord(r, coord.col)
            }
            SpecialType.BOMB -> {
                for (r in (coord.row - bombRadius)..(coord.row + bombRadius)) {
                    for (c in (coord.col - bombRadius)..(coord.col + bombRadius)) {
                        if (board.inBounds(r, c)) out += CellCoord(r, c)
                    }
                }
            }
            SpecialType.LIGHTNING -> {
                if (rng != null) {
                    val candidates = validTargetCoords(board).shuffled(rng)
                    out.addAll(candidates.take(minOf(13, candidates.size)))
                }
            }
            SpecialType.CROSSHAIR, SpecialType.ZAPPER -> {
                for (c in 0 until board.cols) out += CellCoord(coord.row, c)
                for (r in 0 until board.rows) out += CellCoord(r, coord.col)
            }
            SpecialType.CRYSTAL -> {
                val baseColor = board.colorOf(coord)
                if (colorCrystalsActive && baseColor != null) {
                    for (r in 0 until board.rows) {
                        for (c in 0 until board.cols) {
                            val tc = CellCoord(r, c)
                            if (board.colorOf(tc) == baseColor) out += tc
                        }
                    }
                } else {
                    val dirs = listOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1)
                    for ((dr, dc) in dirs) {
                        val nr = coord.row + dr
                        val nc = coord.col + dc
                        if (board.inBounds(nr, nc)) out += CellCoord(nr, nc)
                    }
                }
            }
            SpecialType.MUSHROOM, SpecialType.FIREWORK -> {
                val dirs = listOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1)
                for ((dr, dc) in dirs) {
                    val nr = coord.row + dr
                    val nc = coord.col + dc
                    if (board.inBounds(nr, nc)) out += CellCoord(nr, nc)
                }
            }
            else -> Unit
        }
        return out
    }

    private fun expandComboEffects(
        board: BoardState,
        center: CellCoord,
        spA: SpecialType,
        spB: SpecialType,
        bombRadius: Int,
        isDoubleLightning: Boolean,
        outToClear: MutableSet<CellCoord>,
        rng: Random?,
        colorCrystalsActive: Boolean = false
    ) {
        if (isDoubleLightning) {
            if (rng != null) {
                val valid = validTargetCoords(board).shuffled(rng)
                outToClear.addAll(valid.take(minOf(26, valid.size)))
            }
            return
        }
        val spAIsArrow = spA == SpecialType.ARROW_H || spA == SpecialType.ARROW_V
        val spBIsArrow = spB == SpecialType.ARROW_H || spB == SpecialType.ARROW_V
        if (spAIsArrow && spBIsArrow) {
            // Any two Arrows (H+H, V+V, H+V) always clear a full row + column cross
            outToClear.addAll(expandSingleSpecial(board, center, SpecialType.CROSSHAIR, bombRadius, rng, colorCrystalsActive))
            return
        }
        if (spA == SpecialType.BOMB && spB == SpecialType.BOMB) {
            // Double Bomb clears an expanded 5x5 blast (or 7x7 with BOMBS_BIGGER_BLAST)
            outToClear.addAll(expandSingleSpecial(board, center, SpecialType.BOMB, bombRadius + 1, rng, colorCrystalsActive))
            return
        }
        val arrowAndBomb = (spA == SpecialType.BOMB && spBIsArrow) ||
            (spB == SpecialType.BOMB && spAIsArrow)
        if (arrowAndBomb) {
            for (dr in -1..1) {
                val rr = center.row + dr
                if (rr in 0 until board.rows) for (c in 0 until board.cols) outToClear += CellCoord(rr, c)
            }
            for (dc in -1..1) {
                val cc = center.col + dc
                if (cc in 0 until board.cols) for (r in 0 until board.rows) outToClear += CellCoord(r, cc)
            }
            return
        }
        val hasLightning = spA == SpecialType.LIGHTNING || spB == SpecialType.LIGHTNING
        val other = if (spA == SpecialType.LIGHTNING) spB else spA
        if (hasLightning && (other == SpecialType.ARROW_H || other == SpecialType.ARROW_V)) {
            outToClear.addAll(expandSingleSpecial(board, center, SpecialType.CROSSHAIR, bombRadius, rng, colorCrystalsActive))
            if (rng != null) {
                val targets = validTargetCoords(board).shuffled(rng).take(4)
                for (t in targets) {
                    val arrowType = if (rng.nextBoolean()) SpecialType.ARROW_H else SpecialType.ARROW_V
                    outToClear.addAll(expandSingleSpecial(board, t, arrowType, bombRadius, rng, colorCrystalsActive))
                }
            }
            return
        }
        if (hasLightning && other == SpecialType.BOMB) {
            outToClear.addAll(expandSingleSpecial(board, center, SpecialType.BOMB, bombRadius, rng, colorCrystalsActive))
            if (rng != null) {
                val targets = validTargetCoords(board).shuffled(rng).take(3)
                for (t in targets) {
                    outToClear.addAll(expandSingleSpecial(board, t, SpecialType.BOMB, bombRadius, rng, colorCrystalsActive))
                }
            }
            return
        }
        if (spA == SpecialType.CRYSTAL && spB == SpecialType.CRYSTAL) {
            // Double Crystal clears the entire board
            for (r in 0 until board.rows) {
                for (c in 0 until board.cols) {
                    outToClear += CellCoord(r, c)
                }
            }
            return
        }
        val hasCrystal = spA == SpecialType.CRYSTAL || spB == SpecialType.CRYSTAL
        if (hasCrystal && colorCrystalsActive) {
            val other = if (spA == SpecialType.CRYSTAL) spB else spA
            val baseColor = board.colorOf(center)
            if (baseColor != null) {
                for (r in 0 until board.rows) {
                    for (c in 0 until board.cols) {
                        val tc = CellCoord(r, c)
                        if (board.colorOf(tc) == baseColor) {
                            outToClear += tc
                            if (other != SpecialType.CRYSTAL) {
                                outToClear.addAll(expandSingleSpecial(board, tc, other, bombRadius, rng, colorCrystalsActive))
                            }
                        }
                    }
                }
            }
        }
        outToClear.addAll(expandSingleSpecial(board, center, spA, bombRadius, rng, colorCrystalsActive))
        outToClear.addAll(expandSingleSpecial(board, center, spB, bombRadius, rng, colorCrystalsActive))
    }

    private fun applyGravityAndRefill(
        board: BoardState,
        antiGravity: Boolean,
        refillRng: Random?,
        refillWeights: Map<PieceColor, Double>?,
        wave: Int,
        crnRefillProvider: ((wave: Int, col: Int, slotFromEdge: Int, palette: List<PieceColor>, weights: Map<PieceColor, Double>?) -> PieceColor)?,
        trackedCoords: Set<CellCoord> = emptySet(),
        outTrackedCoords: MutableSet<CellCoord>? = null
    ): BoardState {
        val out = MutableList<CellContent>(board.rows * board.cols) { CellContent.Empty }
        val palette = board.activePalette.ifEmpty { PieceColor.PALETTE_6 }
        for (c in 0 until board.cols) {
            val kept = mutableListOf<Pair<CellContent, Boolean>>()
            if (!antiGravity) {
                for (r in board.rows - 1 downTo 0) {
                    val cell = board.cellAt(r, c)
                    if (cell != CellContent.Empty) {
                        val isTracked = trackedCoords.isNotEmpty() && CellCoord(r, c) in trackedCoords
                        kept.add(cell to isTracked)
                    }
                }
                var writeR = board.rows - 1
                for ((cell, isTracked) in kept) {
                    out[board.indexOf(writeR, c)] = cell
                    if (isTracked) outTrackedCoords?.add(CellCoord(writeR, c))
                    writeR--
                }
                var slot = 0
                while (writeR >= 0) {
                    out[board.indexOf(writeR, c)] = refillCell(palette, refillRng, refillWeights, wave, c, slot, crnRefillProvider)
                    writeR--
                    slot++
                }
            } else {
                for (r in 0 until board.rows) {
                    val cell = board.cellAt(r, c)
                    if (cell != CellContent.Empty) {
                        val isTracked = trackedCoords.isNotEmpty() && CellCoord(r, c) in trackedCoords
                        kept.add(cell to isTracked)
                    }
                }
                var writeR = 0
                for ((cell, isTracked) in kept) {
                    out[board.indexOf(writeR, c)] = cell
                    if (isTracked) outTrackedCoords?.add(CellCoord(writeR, c))
                    writeR++
                }
                var slot = 0
                while (writeR < board.rows) {
                    out[board.indexOf(writeR, c)] = refillCell(palette, refillRng, refillWeights, wave, c, slot, crnRefillProvider)
                    writeR++
                    slot++
                }
            }
        }
        return board.copy(cells = out)
    }

    private fun refillCell(
        palette: List<PieceColor>,
        rng: Random?,
        weights: Map<PieceColor, Double>?,
        wave: Int,
        col: Int,
        slot: Int,
        crnRefillProvider: ((wave: Int, col: Int, slotFromEdge: Int, palette: List<PieceColor>, weights: Map<PieceColor, Double>?) -> PieceColor)?
    ): CellContent {
        if (crnRefillProvider != null) {
            return CellContent.ColorPiece(crnRefillProvider(wave, col, slot, palette, weights))
        }
        if (rng == null) return CellContent.Unknown
        if (weights.isNullOrEmpty()) {
            return CellContent.ColorPiece(palette[rng.nextInt(palette.size)])
        }
        val total = palette.sumOf { (weights[it] ?: 1.0).coerceAtLeast(0.05) }
        var pick = rng.nextDouble() * total
        for (color in palette) {
            pick -= (weights[color] ?: 1.0).coerceAtLeast(0.05)
            if (pick <= 0.0) return CellContent.ColorPiece(color)
        }
        return CellContent.ColorPiece(palette.last())
    }
}
