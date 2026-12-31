package com.example.vision

import com.example.model.ColorBlindAssistOption
import com.example.model.PieceColor
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pure Kotlin RGB->HSV classifier supporting dual profiles (Normal vs Color Blind Assist),
 * weighted circular HSV distance (handling saturated colors by hue and WHITE by low S / high V),
 * lightweight frame white-balance offset, and whole-board margin hysteresis.
 */
data class HsvColor(val h: Float, val s: Float, val v: Float)

data class ColorClassification(
    val color: PieceColor?,
    val confidence: Float,
    val secondMargin: Float,
    val hsv: HsvColor
)

enum class ColorProfileKind(val displayName: String) {
    NORMAL("Normal"),
    ASSIST("Color Blind Assist")
}

object HsvClassifier {

    // Calibrated against real Match Masters 1268x2756 board tiles (dark crimson red, bright lime green, violet purple)
    val DEFAULT_NORMAL_PROTOTYPES: Map<PieceColor, HsvColor> = mapOf(
        PieceColor.RED to HsvColor(355f, 0.82f, 0.62f),
        PieceColor.ORANGE to HsvColor(25f, 0.84f, 0.84f),
        PieceColor.YELLOW to HsvColor(56f, 0.70f, 0.98f),
        PieceColor.GREEN to HsvColor(103f, 0.86f, 0.85f),
        PieceColor.BLUE to HsvColor(199f, 0.79f, 0.96f),
        PieceColor.PURPLE to HsvColor(273f, 0.74f, 0.86f),
        PieceColor.WHITE to HsvColor(200f, 0.08f, 0.92f)
    )

    // Okabe-Ito-inspired higher-contrast shifted defaults; refined online per device (Riset G.6)
    val DEFAULT_ASSIST_PROTOTYPES: Map<PieceColor, HsvColor> = mapOf(
        PieceColor.RED to HsvColor(18f, 0.92f, 0.84f),
        PieceColor.ORANGE to HsvColor(38f, 0.94f, 0.90f),
        PieceColor.YELLOW to HsvColor(56f, 0.75f, 0.95f),
        PieceColor.GREEN to HsvColor(162f, 0.88f, 0.65f),
        PieceColor.BLUE to HsvColor(202f, 0.92f, 0.72f),
        PieceColor.PURPLE to HsvColor(324f, 0.45f, 0.80f),
        PieceColor.WHITE to HsvColor(210f, 0.05f, 0.97f)
    )

    fun rgbToHsv(argb: Int): HsvColor {
        val r = ((argb shr 16) and 0xFF) / 255f
        val g = ((argb shr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val delta = maxC - minC
        val h = when {
            delta < 1e-4f -> 0f
            maxC == r -> (60f * (((g - b) / delta) % 6f) + 360f) % 360f
            maxC == g -> 60f * ((b - r) / delta + 2f)
            else -> 60f * ((r - g) / delta + 4f)
        }
        val s = if (maxC < 1e-4f) 0f else delta / maxC
        return HsvColor(h, s, maxC)
    }

    fun circularHueDist(h1: Float, h2: Float): Float {
        val diff = abs(h1 - h2) % 360f
        return if (diff > 180f) 360f - diff else diff
    }

    fun classify(
        hsv: HsvColor,
        activePalette: List<PieceColor>,
        prototypes: Map<PieceColor, HsvColor>,
        confidenceThreshold: Float = 0.72f,
        brightnessScale: Float = 1f
    ): ColorClassification {
        val adjustedV = (hsv.v * brightnessScale).coerceIn(0f, 1f)
        val norm = HsvColor(hsv.h, hsv.s, adjustedV)

        // Reject very dark empty frames / shadows
        if (norm.v < 0.20f) {
            return ColorClassification(null, 0f, 0f, norm)
        }

        val scored = activePalette.map { color ->
            val proto = prototypes[color] ?: DEFAULT_NORMAL_PROTOTYPES[color] ?: HsvColor(0f, 0f, 0f)
            val dist = weightedDistance(norm, color, proto)
            color to dist
        }.sortedBy { it.second }

        val best = scored.firstOrNull() ?: return ColorClassification(null, 0f, 0f, norm)
        val second = scored.getOrNull(1)?.second ?: 1f

        val rawConfidence = (1f - best.second).coerceIn(0f, 1f)
        val margin = (second - best.second).coerceIn(0f, 1f)
        val blendedConf = (rawConfidence * 0.78f + (margin * 3.0f).coerceIn(0f, 1f) * 0.22f).coerceIn(0f, 1f)

        // Tiered threshold: if top candidate has a clear margin from 2nd best, allow lower threshold down to 0.58f
        val effectiveThreshold = if (margin >= 0.16f) (confidenceThreshold - 0.12f).coerceAtLeast(0.56f) else confidenceThreshold

        return if (blendedConf >= effectiveThreshold) {
            ColorClassification(best.first, blendedConf, margin, norm)
        } else {
            ColorClassification(null, blendedConf, margin, norm)
        }
    }

    private fun weightedDistance(sample: HsvColor, color: PieceColor, proto: HsvColor): Float {
        return if (color == PieceColor.WHITE) {
            // WHITE is defined by low saturation & high value rather than hue
            val sDiff = abs(sample.s - proto.s)
            val vDiff = abs(sample.v - proto.v)
            (sDiff * 1.45f + vDiff * 0.90f).coerceIn(0f, 1.5f)
        } else {
            // Reject neutral grays/whites from matching vivid chromatic pieces;
            // keep value weight gentle so darker crimson red & shaded cells classify reliably
            val hDiff = circularHueDist(sample.h, proto.h) / 180f
            val sDiff = abs(sample.s - proto.s)
            val vDiff = abs(sample.v - proto.v)
            val neutralPenalty = if (sample.s < 0.16f) 0.55f else 0f
            (hDiff * 2.00f + sDiff * 0.40f + vDiff * 0.10f + neutralPenalty).coerceIn(0f, 1.5f)
        }
    }

    /**
     * Whole-board assignment margin comparing Normal vs Assist prototypes.
     * Callers apply 2-frame hysteresis before flipping profile mid-match.
     */
    fun chooseProfileForSamples(
        samples: List<HsvColor>,
        activePalette: List<PieceColor>,
        normalPrototypes: Map<PieceColor, HsvColor>,
        assistPrototypes: Map<PieceColor, HsvColor>,
        userOption: ColorBlindAssistOption,
        currentProfile: ColorProfileKind
    ): Pair<ColorProfileKind, Float> {
        when (userOption) {
            ColorBlindAssistOption.ON -> return ColorProfileKind.ASSIST to 1f
            ColorBlindAssistOption.OFF -> return ColorProfileKind.NORMAL to 1f
            ColorBlindAssistOption.AUTO -> Unit
        }
        if (samples.size < 20) return currentProfile to 0f
        val normalScore = samples.map { classify(it, activePalette, normalPrototypes, 0f).confidence }.average().toFloat()
        val assistScore = samples.map { classify(it, activePalette, assistPrototypes, 0f).confidence }.average().toFloat()
        val diff = assistScore - normalScore
        val chosen = when {
            diff > 0.085f -> ColorProfileKind.ASSIST
            diff < -0.085f -> ColorProfileKind.NORMAL
            else -> currentProfile
        }
        return chosen to abs(diff)
    }

    /**
     * Shadow- & highlight-resistant median HSV (uses circular vector median for Hue
     * after trimming very dark border pixels and neutral white specular glints).
     */
    fun medianHsv(pixels: List<Int>): HsvColor {
        if (pixels.isEmpty()) return HsvColor(0f, 0f, 0f)
        val filtered = ArrayList<HsvColor>(pixels.size)
        for (px in pixels) {
            val h = rgbToHsv(px)
            if (h.v < 0.20f) continue // skip dark cell frames/shadows
            filtered += h
        }
        val pool = if (filtered.size >= 4) {
            val vividOnly = filtered.filter { it.s >= 0.24f && it.v >= 0.26f }
            // If we have at least 3 vivid chromatic pixels, use them to bypass white/gray Color-Blind symbols
            if (vividOnly.size >= 3 && vividOnly.size * 4 >= filtered.size) vividOnly else filtered
        } else if (filtered.isNotEmpty()) {
            filtered
        } else {
            return averageHsv(pixels)
        }

        val sortedS = pool.map { it.s }.sorted()
        val sortedV = pool.map { it.v }.sorted()
        val medS = sortedS[sortedS.size / 2]
        val medV = sortedV[sortedV.size / 2]

        // Circular hue median: choose sample with smallest total circular distance to others
        var sinSum = 0.0
        var cosSum = 0.0
        for (c in pool) {
            val rad = Math.toRadians(c.h.toDouble())
            sinSum += kotlin.math.sin(rad)
            cosSum += kotlin.math.cos(rad)
        }
        val roughH = ((Math.toDegrees(kotlin.math.atan2(sinSum, cosSum)).toFloat()) + 360f) % 360f
        val relAngles = pool.map { c ->
            var d = c.h - roughH
            while (d > 180f) d -= 360f
            while (d < -180f) d += 360f
            d
        }.sorted()
        val medH = (roughH + relAngles[relAngles.size / 2] + 360f) % 360f
        return HsvColor(medH, medS, medV)
    }

    fun averageHsv(pixels: List<Int>): HsvColor {
        if (pixels.isEmpty()) return HsvColor(0f, 0f, 0f)
        var sinSum = 0.0
        var cosSum = 0.0
        var sSum = 0.0
        var vSum = 0.0
        var count = 0
        for (px in pixels) {
            val h = rgbToHsv(px)
            if (h.v < 0.18f) continue // skip dark cell frames
            val rad = Math.toRadians(h.h.toDouble())
            sinSum += kotlin.math.sin(rad)
            cosSum += kotlin.math.cos(rad)
            sSum += h.s
            vSum += h.v
            count++
        }
        if (count == 0) return HsvColor(0f, 0f, 0f)
        val avgH = ((Math.toDegrees(kotlin.math.atan2(sinSum / count, cosSum / count)).toFloat()) + 360f) % 360f
        return HsvColor(avgH, (sSum / count).toFloat(), (vSum / count).toFloat())
    }
}
