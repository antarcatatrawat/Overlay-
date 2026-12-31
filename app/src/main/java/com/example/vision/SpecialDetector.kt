package com.example.vision

import com.example.model.PieceColor
import com.example.model.SpecialType
import kotlin.math.abs

/**
 * Lightweight crop heuristics detecting major Match Masters special pieces
 * (Arrow H/V, Bomb, Lightning, Crosshair, Mushroom). Uncertain crops fall back
 * safely to null (base color + uncertainKind flag) rather than guessing.
 */
data class SpecialDetection(
    val type: SpecialType?,
    val confidence: Float
)

object SpecialDetector {

    fun detect(
        argbPixels: IntArray,
        imageWidth: Int,
        imageHeight: Int,
        left: Int,
        top: Int,
        cellW: Int,
        cellH: Int,
        baseColor: PieceColor?,
        detectMushrooms: Boolean
    ): SpecialDetection {
        if (imageWidth <= 0 || imageHeight <= 0 || cellW < 14 || cellH < 14 || argbPixels.size < imageWidth * imageHeight) {
            return SpecialDetection(null, 0f)
        }
        val cx = left + cellW / 2
        val cy = top + cellH / 2
        val halfW = cellW / 2
        val halfH = cellH / 2

        var brightCore = 0
        var darkRing = 0
        var hWhiteCount = 0
        var vWhiteCount = 0
        var crystalCount = 0
        var topCapColored = 0
        var bottomStemPale = 0
        var totalCap = 0
        var totalStem = 0
        var totalCore = 0
        var totalRing = 0
        var totalAxisH = 0
        var totalAxisV = 0

        for (y in top until (top + cellH).coerceAtMost(imageHeight)) {
            if (y < 0) continue
            val dy = (y - cy).toFloat() / halfH.coerceAtLeast(1)
            val rowOff = y * imageWidth
            for (x in left until (left + cellW).coerceAtMost(imageWidth)) {
                if (x < 0) continue
                val dx = (x - cx).toFloat() / halfW.coerceAtLeast(1)
                val px = argbPixels[rowOff + x]
                val r = ((px shr 16) and 0xFF) / 255f
                val g = ((px shr 8) and 0xFF) / 255f
                val b = (px and 0xFF) / 255f
                val v = maxOf(r, maxOf(g, b))
                val minC = minOf(r, minOf(g, b))
                val delta = v - minC
                val s = if (v < 1e-4f) 0f else delta / v

                val rSq = dx * dx + dy * dy
                if (rSq < 0.16f) {
                    totalCore++
                    if (v > 0.88f && s < 0.30f) brightCore++
                    if (v > 0.78f && s in 0.25f..0.75f && delta >= 1e-4f) {
                        val h = when {
                            v == r -> (60f * (((g - b) / delta) % 6f) + 360f) % 360f
                            v == g -> 60f * ((b - r) / delta + 2f)
                            else -> 60f * ((r - g) / delta + 4f)
                        }
                        if (h in 175f..215f || h in 295f..335f) {
                            crystalCount++
                        }
                    }
                } else if (rSq in 0.42f..0.72f) {
                    totalRing++
                    if (v < 0.30f) darkRing++
                }
                if (abs(dy) < 0.16f && abs(dx) in 0.28f..0.80f) {
                    totalAxisH++
                    if (v > 0.90f && s < 0.22f) hWhiteCount++
                }
                if (abs(dx) < 0.16f && abs(dy) in 0.28f..0.80f) {
                    totalAxisV++
                    if (v > 0.90f && s < 0.22f) vWhiteCount++
                }
                if (detectMushrooms) {
                    if (dy in -0.58f..-0.05f && abs(dx) < 0.55f) {
                        totalCap++
                        if (s > 0.45f && v > 0.45f) topCapColored++
                    }
                    if (dy in 0.08f..0.58f && abs(dx) < 0.28f) {
                        totalStem++
                        if (s < 0.32f && v > 0.62f) bottomStemPale++
                    }
                }
            }
        }

        val coreBrightRatio = brightCore.toFloat() / totalCore.coerceAtLeast(1)
        val ringDarkRatio = darkRing.toFloat() / totalRing.coerceAtLeast(1)
        val hArrowRatio = hWhiteCount.toFloat() / totalAxisH.coerceAtLeast(1)
        val vArrowRatio = vWhiteCount.toFloat() / totalAxisV.coerceAtLeast(1)
        val crystalRatio = crystalCount.toFloat() / totalCore.coerceAtLeast(1)
        val capRatio = topCapColored.toFloat() / totalCap.coerceAtLeast(1)
        val stemRatio = bottomStemPale.toFloat() / totalStem.coerceAtLeast(1)

        val hasCoreAndRing = totalCore >= 6 && totalRing >= 8
        val hasAxes = totalAxisH >= 6 && totalAxisV >= 6

        return when {
            detectMushrooms && totalCap >= 12 && totalStem >= 6 && capRatio >= 0.38f && stemRatio >= 0.32f && baseColor != PieceColor.WHITE -> {
                SpecialDetection(SpecialType.MUSHROOM, 0.78f)
            }
            // Bomb signature: dark casing around bright specular core
            hasCoreAndRing && ringDarkRatio > 0.52f && coreBrightRatio > 0.38f -> {
                SpecialDetection(SpecialType.BOMB, 0.80f)
            }
            // Crosshair signature: bright lines spanning both axes inside a darker rim
            hasCoreAndRing && hasAxes && ringDarkRatio > 0.36f && hArrowRatio > 0.45f && vArrowRatio > 0.45f -> {
                SpecialDetection(SpecialType.CROSSHAIR, 0.75f)
            }
            // Lightning signature: intense bright core spanning both axes
            totalCore >= 6 && hasAxes && coreBrightRatio > 0.74f && hArrowRatio > 0.40f && vArrowRatio > 0.40f -> {
                SpecialDetection(SpecialType.LIGHTNING, 0.76f)
            }
            // Crystal signature (neutral/colorless core with cyan/magenta crystal gleam)
            hasCoreAndRing && baseColor == null && crystalRatio > 0.60f && ringDarkRatio > 0.25f -> {
                SpecialDetection(SpecialType.CRYSTAL, 0.74f)
            }
            // Directional arrows: crisp bright white bar along one dominant axis only
            hasAxes && baseColor != PieceColor.WHITE && hArrowRatio > 0.58f && vArrowRatio < 0.20f -> {
                SpecialDetection(SpecialType.ARROW_H, 0.75f)
            }
            hasAxes && baseColor != PieceColor.WHITE && vArrowRatio > 0.58f && hArrowRatio < 0.20f -> {
                SpecialDetection(SpecialType.ARROW_V, 0.75f)
            }
            else -> SpecialDetection(null, 0f)
        }
    }
}
