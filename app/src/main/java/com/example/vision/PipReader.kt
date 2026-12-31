package com.example.vision

import com.example.model.MoveSource
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Pure Kotlin pitch-consistency move-pip strip locator and reader.
 * Detects rows of uniform circular move pips (gold/amber ring or bright blue hue 180..215°)
 * rejecting isolated round icons (coins, avatars, booster badges).
 */
data class NormalizedPipStrip(
    val startX: Float,
    val startY: Float,
    val endX: Float,
    val endY: Float,
    val totalSlots: Int,
    val dotRadiusFrac: Float = 0.018f
) {
    fun clamped(): NormalizedPipStrip = copy(
        startX = startX.coerceIn(0.02f, 0.90f),
        endX = endX.coerceIn((startX + 0.08f).coerceAtMost(0.98f), 0.98f),
        startY = startY.coerceIn(0.02f, 0.96f),
        endY = endY.coerceIn(0.02f, 0.96f),
        totalSlots = totalSlots.coerceIn(3, 15),
        dotRadiusFrac = dotRadiusFrac.coerceIn(0.008f, 0.045f)
    )

    fun dotCenter(index: Int): Pair<Float, Float> {
        val t = if (totalSlots <= 1) 0.5f else index.toFloat() / (totalSlots - 1)
        val x = startX + (endX - startX) * t
        val y = startY + (endY - startY) * t
        return x to y
    }

    fun shifted(dx: Float, dy: Float): NormalizedPipStrip = copy(
        startX = (startX + dx).coerceIn(0.02f, 0.90f),
        endX = (endX + dx).coerceIn(0.10f, 0.98f),
        startY = (startY + dy).coerceIn(0.02f, 0.96f),
        endY = (endY + dy).coerceIn(0.02f, 0.96f)
    )
}

data class PipReading(
    val filledCount: Int,
    val totalSlots: Int,
    val confidence: Float,
    val slotFilled: List<Boolean>
)

data class PipStabilityResult(
    val acceptedCount: Int?,
    val acceptedTotal: Int?,
    val source: MoveSource,
    val upwardResetDetected: Boolean,
    val stabilized: Boolean
)

object PipReader {

    private data class CandidateDot(val x: Int, val y: Int, val radius: Float, val isBright: Boolean)

    /**
     * Automatically locates a horizontal pip strip outside the main board ROI
     * (scans top band above ROI and bottom band below ROI).
     */
    fun autoLocateStrip(
        argbPixels: IntArray,
        imageWidth: Int,
        imageHeight: Int,
        roi: NormalizedRoi
    ): NormalizedPipStrip? {
        if (imageWidth < 60 || imageHeight < 80) return null

        val topBandEnd = ((roi.top - 0.01f) * imageHeight).toInt().coerceIn(0, imageHeight - 1)
        val topBandStart = ((roi.top - 0.24f) * imageHeight).toInt().coerceIn((imageHeight * 0.03f).toInt(), topBandEnd)

        // Priority 1: Scan strictly the Match Masters HUD strip just above the board ROI (where cyan/gold move pips live, right above Time Left)
        val candidatesNearTop = if (topBandEnd - topBandStart > imageHeight * 0.04f) {
            findBrightDotsInBand(argbPixels, imageWidth, imageHeight, topBandStart, topBandEnd)
        } else emptyList()
        val bestNearTop = selectPitchConsistentChain(candidatesNearTop, imageWidth, imageHeight, preferBottomY = true)

        val chosen = if (bestNearTop != null) {
            bestNearTop
        } else {
            // Fallback: scan full top band above ROI (for modes where move pips sit higher up)
            val candidatesTop = if (topBandEnd > imageHeight * 0.06f) {
                findBrightDotsInBand(argbPixels, imageWidth, imageHeight, (imageHeight * 0.03f).toInt(), topBandEnd)
            } else emptyList()
            selectPitchConsistentChain(candidatesTop, imageWidth, imageHeight, preferBottomY = true)
        } ?: return null

        val sorted = chosen.sortedBy { it.x }
        if (sorted.none { it.isBright }) return null
        val first = sorted.first()
        val last = sorted.last()
        val avgY = sorted.map { it.y }.average().toFloat()
        val avgRadius = sorted.map { it.radius }.average().toFloat()
        return NormalizedPipStrip(
            startX = (first.x.toFloat() / imageWidth).coerceIn(0.02f, 0.90f),
            startY = (avgY / imageHeight).coerceIn(0.02f, 0.96f),
            endX = (last.x.toFloat() / imageWidth).coerceIn(0.10f, 0.98f),
            endY = (avgY / imageHeight).coerceIn(0.02f, 0.96f),
            totalSlots = sorted.size.coerceIn(4, 15),
            dotRadiusFrac = (avgRadius / imageWidth).coerceIn(0.012f, 0.036f)
        ).clamped()
    }

    /**
     * Reads each slot along a known [NormalizedPipStrip] checking gold/amber or bright blue
     * active fill versus dimmed/neutral empty socket.
     */
    fun readStrip(
        argbPixels: IntArray,
        imageWidth: Int,
        imageHeight: Int,
        strip: NormalizedPipStrip
    ): PipReading {
        if (imageWidth <= 0 || imageHeight <= 0 || strip.totalSlots <= 0 || argbPixels.size < imageWidth * imageHeight) {
            val count = maxOf(1, strip.totalSlots)
            return PipReading(0, count, 0f, List(count) { false })
        }
        val radiusPx = (strip.dotRadiusFrac * imageWidth * 0.72f).toInt().coerceIn(2, 22)
        val slotFilled = ArrayList<Boolean>(strip.totalSlots)
        val slotScores = ArrayList<Float>(strip.totalSlots)

        for (i in 0 until strip.totalSlots) {
            val (fx, fy) = strip.dotCenter(i)
            val cx = (fx * imageWidth).toInt().coerceIn(0, imageWidth - 1)
            val cy = (fy * imageHeight).toInt().coerceIn(0, imageHeight - 1)

            var activeSamples = 0
            var totalSamples = 0
            for (dy in -radiusPx..radiusPx step max(1, radiusPx / 3)) {
                val y = cy + dy
                if (y !in 0 until imageHeight) continue
                val rowOff = y * imageWidth
                for (dx in -radiusPx..radiusPx step max(1, radiusPx / 3)) {
                    val x = cx + dx
                    if (x !in 0 until imageWidth) continue
                    if (hypot(dx.toFloat(), dy.toFloat()) > radiusPx) continue
                    val hsv = HsvClassifier.rgbToHsv(argbPixels[rowOff + x])
                    if (isActivePipPixel(hsv)) activeSamples++
                    totalSamples++
                }
            }
            val ratio = if (totalSamples > 0) activeSamples.toFloat() / totalSamples else 0f
            val filled = ratio >= 0.34f
            slotFilled += filled
            // Margin from decision boundary expresses confidence
            slotScores += abs(ratio - 0.34f).coerceAtMost(0.4f) / 0.4f
        }

        val filledCount = slotFilled.count { it }
        val avgConf = if (slotScores.isNotEmpty()) {
            (0.55f + 0.45f * slotScores.average().toFloat()).coerceIn(0f, 1f)
        } else 0f

        return PipReading(
            filledCount = filledCount,
            totalSlots = strip.totalSlots,
            confidence = avgConf,
            slotFilled = slotFilled
        )
    }

    private fun isActivePipPixel(hsv: HsvColor): Boolean {
        // Active pips: bright gold/amber, cyan-blue, pink/magenta (opponent/PvP), green, or bright white core glow
        val isGold = hsv.h in 26f..64f && hsv.s >= 0.42f && hsv.v >= 0.62f
        val isBrightBlue = hsv.h in 180f..218f && hsv.s >= 0.45f && hsv.v >= 0.62f
        val isBrightGreen = hsv.h in 95f..150f && hsv.s >= 0.48f && hsv.v >= 0.68f
        val isBrightPink = hsv.h in 300f..352f && hsv.s >= 0.42f && hsv.v >= 0.60f
        val isBrightWhite = hsv.s <= 0.22f && hsv.v >= 0.88f
        return isGold || isBrightBlue || isBrightGreen || isBrightPink || isBrightWhite
    }

    private fun findBrightDotsInBand(
        argbPixels: IntArray,
        w: Int,
        h: Int,
        yStart: Int,
        yEnd: Int
    ): List<CandidateDot> {
        val stepX = max(2, w / 140)
        val stepY = max(2, h / 260)
        val visited = HashSet<Long>()
        val dots = mutableListOf<CandidateDot>()

        for (y in yStart until yEnd step stepY) {
            val rowOff = y * w
            for (x in (w * 0.05f).toInt() until (w * 0.95f).toInt() step stepX) {
                val key = (y.toLong() shl 20) or x.toLong()
                if (key in visited) continue
                val hsv = HsvClassifier.rgbToHsv(argbPixels[rowOff + x])
                if (!isCandidateSocketPixel(hsv)) continue

                // Simple bounding cluster flood on grid step
                val queue = ArrayDeque<Pair<Int, Int>>()
                queue.add(x to y)
                visited.add(key)
                var minX = x; var maxX = x; var minY = y; var maxY = y
                var sumX = 0L; var sumY = 0L; var count = 0; var brightCount = 0

                while (queue.isNotEmpty() && count < 120) {
                    val (cx, cy) = queue.removeFirst()
                    sumX += cx; sumY += cy; count++
                    val chsv = HsvClassifier.rgbToHsv(argbPixels[cy * w + cx])
                    if (isActivePipPixel(chsv)) brightCount++
                    minX = min(minX, cx); maxX = max(maxX, cx)
                    minY = min(minY, cy); maxY = max(maxY, cy)

                    for ((dx, dy) in listOf(stepX to 0, -stepX to 0, 0 to stepY, 0 to -stepY)) {
                        val nx = cx + dx
                        val ny = cy + dy
                        if (nx !in 0 until w || ny !in yStart until yEnd) continue
                        val nk = (ny.toLong() shl 20) or nx.toLong()
                        if (nk in visited) continue
                        val nhsv = HsvClassifier.rgbToHsv(argbPixels[ny * w + nx])
                        if (isCandidateSocketPixel(nhsv)) {
                            visited.add(nk)
                            queue.add(nx to ny)
                        }
                    }
                }

                val bw = maxX - minX + stepX
                val bh = maxY - minY + stepY
                val maxDim = max(bw, bh).toFloat()
                val minDim = min(bw, bh).toFloat().coerceAtLeast(1f)
                val aspect = maxDim / minDim
                val maxAllowed = w * 0.085f
                val minAllowed = w * 0.015f

                // Accept compact circular/oval sockets only
                if (count >= 2 && aspect <= 1.75f && maxDim in minAllowed..maxAllowed) {
                    dots += CandidateDot(
                        x = (sumX / count).toInt(),
                        y = (sumY / count).toInt(),
                        radius = maxDim * 0.5f,
                        isBright = brightCount > 0
                    )
                }
            }
        }
        return dots
    }

    private fun isCandidateSocketPixel(hsv: HsvColor): Boolean {
        if (isActivePipPixel(hsv)) return true
        // Empty dimmed socket inside golden/metallic rim
        return hsv.h in 25f..60f && hsv.s in 0.20f..0.60f && hsv.v in 0.25f..0.62f
    }

    private fun selectPitchConsistentChain(
        candidates: List<CandidateDot>,
        imageWidth: Int,
        imageHeight: Int,
        preferBottomY: Boolean = false
    ): List<CandidateDot>? {
        if (candidates.size < 4) return null
        val yTol = (imageHeight * 0.018f).coerceAtLeast(6f)
        val sortedByY = candidates.sortedBy { it.y }

        var bestChain: List<CandidateDot>? = null
        val usedRows = mutableListOf<List<CandidateDot>>()

        // Group into horizontal bands within Δy tolerance
        for (dot in sortedByY) {
            val idx = usedRows.indexOfFirst { row -> abs(row.first().y - dot.y) <= yTol }
            if (idx >= 0) {
                usedRows[idx] = usedRows[idx] + dot
            } else {
                usedRows += listOf(dot)
            }
        }

        for (row in usedRows) {
            if (row.size < 4) continue
            val sortedX = row.sortedBy { it.x }
            // Deduplicate overlapping clusters
            val dedup = mutableListOf<CandidateDot>()
            for (d in sortedX) {
                val prev = dedup.lastOrNull()
                if (prev == null || d.x - prev.x > imageWidth * 0.025f) {
                    dedup += d
                } else if (d.isBright && !prev.isBright) {
                    dedup[dedup.lastIndex] = d
                }
            }
            if (dedup.size < 4) continue

            // Search for longest contiguous subsequence with uniform pitch (±12%)
            for (i in 0 until dedup.size - 1) {
                val pitch = (dedup[i + 1].x - dedup[i].x).toFloat()
                if (pitch < imageWidth * 0.035f || pitch > imageWidth * 0.16f) continue
                val chain = mutableListOf(dedup[i], dedup[i + 1])
                var lastX = dedup[i + 1].x
                for (k in i + 2 until dedup.size) {
                    val gap = dedup[k].x - lastX
                    if (abs(gap - pitch) <= pitch * 0.14f) {
                        chain += dedup[k]
                        lastX = dedup[k].x
                    } else if (gap > pitch * 1.15f) {
                        break
                    }
                }
                if (chain.size >= 4) {
                    val curBest = bestChain
                    val chainY = chain.map { it.y }.average()
                    val bestY = curBest?.map { it.y }?.average() ?: -1.0
                    val better = when {
                        curBest == null -> true
                        chain.size > curBest.size -> true
                        preferBottomY && chain.size == curBest.size && chainY > bestY + imageHeight * 0.025 -> true
                        else -> false
                    }
                    if (better) bestChain = chain
                }
            }
        }

        return bestChain
    }
}

/**
 * 2-frame anti-flicker stability tracker for move pip readings.
 * Immediately allows valid upward resets (extra move, Score Rally checkpoint refill, Mutation Lab +3).
 */
class PipStabilityTracker {
    private var pendingCount: Int? = null
    private var pendingTotal: Int? = null
    private var pendingStreak: Int = 0
    private var lastAcceptedCount: Int? = null
    private var lastAcceptedTotal: Int? = null

    fun reset() {
        pendingCount = null
        pendingTotal = null
        pendingStreak = 0
        lastAcceptedCount = null
        lastAcceptedTotal = null
    }

    fun observe(reading: PipReading, manualLocked: Boolean): PipStabilityResult {
        if (manualLocked) {
            return PipStabilityResult(
                acceptedCount = lastAcceptedCount,
                acceptedTotal = lastAcceptedTotal,
                source = MoveSource.MANUAL,
                upwardResetDetected = false,
                stabilized = false
            )
        }
        if (reading.confidence < 0.62f) {
            pendingCount = null
            pendingTotal = null
            pendingStreak = 0
            return PipStabilityResult(
                acceptedCount = lastAcceptedCount,
                acceptedTotal = lastAcceptedTotal,
                source = MoveSource.PIPS,
                upwardResetDetected = false,
                stabilized = false
            )
        }

        if (pendingCount == reading.filledCount && pendingTotal == reading.totalSlots) {
            pendingStreak++
        } else {
            pendingCount = reading.filledCount
            pendingTotal = reading.totalSlots
            pendingStreak = 1
        }

        val prev = lastAcceptedCount
        val isSuddenZeroJump = reading.filledCount == 0 && prev != null && prev >= 2
        val neededStreak = if (isSuddenZeroJump) 4 else 2
        if (pendingStreak >= neededStreak) {
            val upwardReset = prev != null && reading.filledCount > prev
            lastAcceptedCount = reading.filledCount
            lastAcceptedTotal = reading.totalSlots
            return PipStabilityResult(
                acceptedCount = reading.filledCount,
                acceptedTotal = reading.totalSlots,
                source = MoveSource.PIPS,
                upwardResetDetected = upwardReset,
                stabilized = true
            )
        }

        return PipStabilityResult(
            acceptedCount = lastAcceptedCount,
            acceptedTotal = lastAcceptedTotal,
            source = MoveSource.PIPS,
            upwardResetDetected = false,
            stabilized = false
        )
    }
}
