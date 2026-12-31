package com.example.engine

import com.example.model.BoardState
import com.example.model.CellContent
import com.example.model.CellCoord
import com.example.model.PieceColor
import com.example.model.SpecialType

/**
 * Connected-component match shape detector preventing double-counting on
 * overlapping T/L/5-in-a-row/2x2 intersections and computing exact special spawn
 * coordinates (preferring the player's moved cell when part of the group).
 */
data class MatchGroup(
    val color: PieceColor,
    val cells: Set<CellCoord>,
    val spawnSpecial: SpecialType?,
    val spawnCoord: CellCoord,
    val grantsExtraMove: Boolean,
    val isHorizontalRun: Boolean,
    val isVerticalRun: Boolean,
    val isSquareMatch: Boolean,
    val maxLineLength: Int
)

object MatchDetector {

    private data class Run(val color: PieceColor, val cells: List<CellCoord>, val horizontal: Boolean)

    fun detect(
        board: BoardState,
        squareMatchEnabled: Boolean = false,
        preferredSpawnCells: Set<CellCoord> = emptySet(),
        extraMoveMinMatch: Int = 4,
        merge2Enabled: Boolean = false
    ): List<MatchGroup> {
        val runs = mutableListOf<Run>()

        // Horizontal runs >= 3
        for (r in 0 until board.rows) {
            var c = 0
            while (c < board.cols) {
                val col = matchableColor(board.cellAt(r, c))
                if (col == null) {
                    c++
                    continue
                }
                var end = c + 1
                while (end < board.cols && matchableColor(board.cellAt(r, end)) == col) end++
                if (end - c >= 3) {
                    runs += Run(col, (c until end).map { CellCoord(r, it) }, horizontal = true)
                }
                c = end
            }
        }

        // Vertical runs >= 3
        for (c in 0 until board.cols) {
            var r = 0
            while (r < board.rows) {
                val col = matchableColor(board.cellAt(r, c))
                if (col == null) {
                    r++
                    continue
                }
                var end = r + 1
                while (end < board.rows && matchableColor(board.cellAt(end, c)) == col) end++
                if (end - r >= 3) {
                    runs += Run(col, (r until end).map { CellCoord(it, c) }, horizontal = false)
                }
                r = end
            }
        }

        // 2x2 Square Match groups when modifier active
        val squareGroups = mutableListOf<Pair<PieceColor, List<CellCoord>>>()
        if (squareMatchEnabled) {
            for (r in 0 until board.rows - 1) {
                for (c in 0 until board.cols - 1) {
                    val col = matchableColor(board.cellAt(r, c)) ?: continue
                    if (matchableColor(board.cellAt(r, c + 1)) == col &&
                        matchableColor(board.cellAt(r + 1, c)) == col &&
                        matchableColor(board.cellAt(r + 1, c + 1)) == col
                    ) {
                        squareGroups += col to listOf(
                            CellCoord(r, c),
                            CellCoord(r, c + 1),
                            CellCoord(r + 1, c),
                            CellCoord(r + 1, c + 1)
                        )
                    }
                }
            }
        }

        // Merge 2: adjacent pairs of size 2 touching preferredSpawnCells (the moved tiles)
        val merge2Pairs = mutableListOf<Run>()
        if (merge2Enabled && preferredSpawnCells.isNotEmpty()) {
            val occupiedByLargerMatch = mutableSetOf<CellCoord>().apply {
                runs.forEach { addAll(it.cells) }
                squareGroups.forEach { addAll(it.second) }
            }
            for (r in 0 until board.rows) {
                for (c in 0 until board.cols) {
                    val a = CellCoord(r, c)
                    val colA = matchableColor(board.cellAt(a)) ?: continue
                    if (a in occupiedByLargerMatch) continue
                    val right = CellCoord(r, c + 1)
                    if (board.inBounds(right.row, right.col) &&
                        right !in occupiedByLargerMatch &&
                        matchableColor(board.cellAt(right)) == colA &&
                        (a in preferredSpawnCells || right in preferredSpawnCells)
                    ) {
                        merge2Pairs += Run(colA, listOf(a, right), horizontal = true)
                    }
                    val down = CellCoord(r + 1, c)
                    if (board.inBounds(down.row, down.col) &&
                        down !in occupiedByLargerMatch &&
                        matchableColor(board.cellAt(down)) == colA &&
                        (a in preferredSpawnCells || down in preferredSpawnCells)
                    ) {
                        merge2Pairs += Run(colA, listOf(a, down), horizontal = false)
                    }
                }
            }
        }

        if (runs.isEmpty() && squareGroups.isEmpty() && merge2Pairs.isEmpty()) return emptyList()

        // Group same-color overlapping shapes into connected components via shape-internal adjacency
        // (touching non-intersecting parallel/perpendicular runs stay separate, never forming a false Bomb)
        val colorAdjacency = mutableMapOf<PieceColor, MutableMap<CellCoord, MutableSet<CellCoord>>>()
        val cellHasHRun = mutableSetOf<CellCoord>()
        val cellHasVRun = mutableSetOf<CellCoord>()
        val cellHasSquare = mutableSetOf<CellCoord>()

        fun linkShape(color: PieceColor, cells: List<CellCoord>) {
            val adj = colorAdjacency.getOrPut(color) { mutableMapOf() }
            for (cell in cells) {
                adj.getOrPut(cell) { mutableSetOf() }
            }
            for (i in 0 until cells.size - 1) {
                val u = cells[i]
                val v = cells[i + 1]
                adj.getValue(u).add(v)
                adj.getValue(v).add(u)
            }
        }

        for (run in runs) {
            linkShape(run.color, run.cells)
            if (run.horizontal) cellHasHRun.addAll(run.cells) else cellHasVRun.addAll(run.cells)
        }
        for ((col, sq) in squareGroups) {
            val adj = colorAdjacency.getOrPut(col) { mutableMapOf() }
            for (u in sq) {
                val set = adj.getOrPut(u) { mutableSetOf() }
                for (v in sq) {
                    if (u != v) set.add(v)
                }
            }
            cellHasSquare.addAll(sq)
        }

        val minExtra = extraMoveMinMatch.coerceIn(3, 6)
        val result = mutableListOf<MatchGroup>()
        for ((color, adj) in colorAdjacency) {
            val unvisited = adj.keys.toMutableSet()
            while (unvisited.isNotEmpty()) {
                val start = unvisited.first()
                val component = mutableSetOf<CellCoord>()
                val queue = ArrayDeque<CellCoord>()
                queue.add(start)
                unvisited.remove(start)
                while (queue.isNotEmpty()) {
                    val cur = queue.removeFirst()
                    component.add(cur)
                    val neighbors = adj[cur] ?: continue
                    for (n in neighbors) {
                        if (n in unvisited) {
                            unvisited.remove(n)
                            queue.add(n)
                        }
                    }
                }

                // Compute max straight line length strictly within this component
                val maxH = maxLineInSet(component, horizontal = true)
                val maxV = maxLineInSet(component, horizontal = false)
                val maxLine = maxOf(maxH, maxV)
                val hasH = component.any { it in cellHasHRun }
                val hasV = component.any { it in cellHasVRun }
                val hasSquare = squareMatchEnabled && component.any { it in cellHasSquare }
                val verticalSwapTie = if (maxLine == 4 && maxH == maxV && preferredSpawnCells.size == 2) {
                    val it = preferredSpawnCells.iterator()
                    val p0 = it.next()
                    val p1 = it.next()
                    p0.col == p1.col && p0.row != p1.row
                } else {
                    false
                }

                val spawnSpecial = when {
                    maxLine >= 5 -> SpecialType.LIGHTNING
                    hasH && hasV && component.size >= 5 -> SpecialType.BOMB
                    hasSquare && (hasH || hasV) -> SpecialType.CROSSHAIR
                    maxLine == 4 -> if (maxH > maxV || (maxH == maxV && !verticalSwapTie)) SpecialType.ARROW_H else SpecialType.ARROW_V
                    hasSquare -> SpecialType.CROSSHAIR
                    else -> null
                }

                val grantsExtraMove = maxLine >= minExtra ||
                    (hasH && hasV && component.size >= maxOf(5, minExtra)) ||
                    hasSquare

                val spawnCoord = preferredSpawnCells.firstOrNull { it in component }
                    ?: pickGeometricCenter(component)

                result += MatchGroup(
                    color = color,
                    cells = component,
                    spawnSpecial = spawnSpecial,
                    spawnCoord = spawnCoord,
                    grantsExtraMove = grantsExtraMove,
                    isHorizontalRun = maxH >= 3,
                    isVerticalRun = maxV >= 3,
                    isSquareMatch = hasSquare,
                    maxLineLength = maxLine
                )
            }
        }

        // Emit Merge 2 groups (isolated size-2 pairs touching swapped coordinates)
        val coveredBy3Plus = result.flatMap { it.cells }.toSet()
        for (m2 in merge2Pairs) {
            if (m2.cells.any { it in coveredBy3Plus }) continue
            val pairSet = m2.cells.toSet()
            val spawn = preferredSpawnCells.firstOrNull { it in pairSet } ?: m2.cells.first()
            result += MatchGroup(
                color = m2.color,
                cells = pairSet,
                spawnSpecial = null,
                spawnCoord = spawn,
                grantsExtraMove = true,
                isHorizontalRun = m2.horizontal,
                isVerticalRun = !m2.horizontal,
                isSquareMatch = false,
                maxLineLength = 2
            )
        }

        return result
    }

    private fun matchableColor(content: CellContent): PieceColor? = when (content) {
        is CellContent.ColorPiece -> if (content.blocker.isImmovable) null else content.color
        is CellContent.SpecialPiece -> if (content.blocker.isImmovable) null else content.baseColor
        else -> null
    }

    /**
     * Zero-allocation O(1) pre-filter checking whether swapping [a] and [b] can create
     * any match (3-in-a-row, optional 2x2 square, or optional Merge-2 pair) centered at
     * [a] or [b], avoiding unnecessary board copies and full-grid scans.
     */
    fun mightFormMatchAfterSwap(
        board: BoardState,
        a: CellCoord,
        b: CellCoord,
        squareMatchEnabled: Boolean = false,
        merge2Enabled: Boolean = false
    ): Boolean {
        val colA = matchableColor(board.cellAt(a))
        val colB = matchableColor(board.cellAt(b))
        if (colA == null && colB == null) return false
        if (colA == colB) return false
        if (colB != null && formsLocalMatchAt(board, a, colB, a, b, colA, colB, squareMatchEnabled, merge2Enabled)) {
            return true
        }
        if (colA != null && formsLocalMatchAt(board, b, colA, a, b, colA, colB, squareMatchEnabled, merge2Enabled)) {
            return true
        }
        return false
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
        else -> matchableColor(board.cellAt(r, c))
    }

    private fun formsLocalMatchAt(
        board: BoardState,
        center: CellCoord,
        target: PieceColor,
        a: CellCoord,
        b: CellCoord,
        colA: PieceColor?,
        colB: PieceColor?,
        squareMatchEnabled: Boolean,
        merge2Enabled: Boolean
    ): Boolean {
        val r = center.row
        val c = center.col

        // Horizontal run
        var hCount = 1
        var cc = c - 1
        while (cc >= 0 && colorAfterSwap(board, r, cc, a, b, colA, colB) == target) {
            hCount++
            if (hCount >= 3) return true
            cc--
        }
        cc = c + 1
        while (cc < board.cols && colorAfterSwap(board, r, cc, a, b, colA, colB) == target) {
            hCount++
            if (hCount >= 3) return true
            cc++
        }

        // Vertical run
        var vCount = 1
        var rr = r - 1
        while (rr >= 0 && colorAfterSwap(board, rr, c, a, b, colA, colB) == target) {
            vCount++
            if (vCount >= 3) return true
            rr--
        }
        rr = r + 1
        while (rr < board.rows && colorAfterSwap(board, rr, c, a, b, colA, colB) == target) {
            vCount++
            if (vCount >= 3) return true
            rr++
        }

        if (merge2Enabled && (hCount >= 2 || vCount >= 2)) return true

        if (squareMatchEnabled) {
            for (dr in -1..0) {
                for (dc in -1..0) {
                    val topR = r + dr
                    val leftC = c + dc
                    if (topR >= 0 && leftC >= 0 && topR + 1 < board.rows && leftC + 1 < board.cols) {
                        if (colorAfterSwap(board, topR, leftC, a, b, colA, colB) == target &&
                            colorAfterSwap(board, topR, leftC + 1, a, b, colA, colB) == target &&
                            colorAfterSwap(board, topR + 1, leftC, a, b, colA, colB) == target &&
                            colorAfterSwap(board, topR + 1, leftC + 1, a, b, colA, colB) == target
                        ) {
                            return true
                        }
                    }
                }
            }
        }
        return false
    }

    private fun maxLineInSet(coords: Set<CellCoord>, horizontal: Boolean): Int {
        var best = 0
        val grouped = if (horizontal) coords.groupBy { it.row } else coords.groupBy { it.col }
        for ((_, list) in grouped) {
            val sorted = if (horizontal) list.map { it.col }.sorted() else list.map { it.row }.sorted()
            var cur = 1
            for (i in 1 until sorted.size) {
                if (sorted[i] == sorted[i - 1] + 1) {
                    cur++
                } else {
                    if (cur > best) best = cur
                    cur = 1
                }
            }
            if (cur > best) best = cur
        }
        return best
    }

    private fun pickGeometricCenter(coords: Set<CellCoord>): CellCoord {
        val avgR = coords.map { it.row }.average()
        val avgC = coords.map { it.col }.average()
        return coords.minBy {
            val dr = it.row - avgR
            val dc = it.col - avgC
            dr * dr + dc * dc
        }
    }
}
