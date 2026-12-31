package com.example.vision

import com.example.model.PieceColor
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Online drift-capped moving-average HSV prototype learner.
 * Maintains completely isolated maps for [ColorProfileKind.NORMAL] and [ColorProfileKind.ASSIST]
 * so switching Color Blind Assist never pollutes the other profile.
 */
class OnlineCalibrator(
    initialNormal: Map<PieceColor, HsvColor> = HsvClassifier.DEFAULT_NORMAL_PROTOTYPES,
    initialAssist: Map<PieceColor, HsvColor> = HsvClassifier.DEFAULT_ASSIST_PROTOTYPES
) {
    private val normalMap = initialNormal.toMutableMap()
    private val assistMap = initialAssist.toMutableMap()

    fun normalPrototypes(): Map<PieceColor, HsvColor> = normalMap.toMap()

    fun assistPrototypes(): Map<PieceColor, HsvColor> = assistMap.toMap()

    /**
     * Stronger supervised update triggered when a user taps a frozen cell and picks its true color.
     */
    fun learnFromUserCorrection(
        profile: ColorProfileKind,
        color: PieceColor,
        sample: HsvColor
    ): Boolean {
        return applyDriftCappedUpdate(profile, color, sample, alpha = 0.35f, maxHueDriftDeg = 32f)
    }

    private fun applyDriftCappedUpdate(
        profile: ColorProfileKind,
        color: PieceColor,
        sample: HsvColor,
        alpha: Float,
        maxHueDriftDeg: Float
    ): Boolean {
        if (sample.v < 0.22f) return false
        val targetMap = if (profile == ColorProfileKind.ASSIST) assistMap else normalMap
        val anchorMap = if (profile == ColorProfileKind.ASSIST) {
            HsvClassifier.DEFAULT_ASSIST_PROTOTYPES
        } else {
            HsvClassifier.DEFAULT_NORMAL_PROTOTYPES
        }
        val current = targetMap[color] ?: anchorMap.getValue(color)
        val anchor = anchorMap.getValue(color)

        val blendedH = blendHueCircular(current.h, sample.h, alpha)
        val clampedH = if (color == PieceColor.WHITE) {
            blendedH
        } else {
            clampHueAroundAnchor(blendedH, anchor.h, maxHueDriftDeg)
        }

        val blendedS = (current.s * (1f - alpha) + sample.s * alpha)
            .coerceIn((anchor.s - 0.22f).coerceAtLeast(0.0f), (anchor.s + 0.22f).coerceAtMost(1.0f))
        val blendedV = (current.v * (1f - alpha) + sample.v * alpha)
            .coerceIn((anchor.v - 0.22f).coerceAtLeast(0.25f), (anchor.v + 0.22f).coerceAtMost(1.0f))

        // Prevent chromatic prototypes from colliding with another color's anchor
        if (color != PieceColor.WHITE) {
            val tooCloseToOther = anchorMap.any { (otherColor, otherProto) ->
                otherColor != color && otherColor != PieceColor.WHITE &&
                    HsvClassifier.circularHueDist(clampedH, otherProto.h) < 12f
            }
            if (tooCloseToOther) return false
        }

        targetMap[color] = HsvColor(clampedH, blendedS, blendedV)
        return true
    }

    fun resetProfile(profile: ColorProfileKind) {
        if (profile == ColorProfileKind.ASSIST) {
            assistMap.clear()
            assistMap.putAll(HsvClassifier.DEFAULT_ASSIST_PROTOTYPES)
        } else {
            normalMap.clear()
            normalMap.putAll(HsvClassifier.DEFAULT_NORMAL_PROTOTYPES)
        }
    }

    fun resetAll() {
        resetProfile(ColorProfileKind.NORMAL)
        resetProfile(ColorProfileKind.ASSIST)
    }

    fun loadFrom(normal: Map<PieceColor, HsvColor>?, assist: Map<PieceColor, HsvColor>?) {
        if (!normal.isNullOrEmpty()) {
            normalMap.clear()
            normalMap.putAll(HsvClassifier.DEFAULT_NORMAL_PROTOTYPES)
            normalMap.putAll(normal)
        }
        if (!assist.isNullOrEmpty()) {
            assistMap.clear()
            assistMap.putAll(HsvClassifier.DEFAULT_ASSIST_PROTOTYPES)
            assistMap.putAll(assist)
        }
    }

    private fun blendHueCircular(h1: Float, h2: Float, alpha: Float): Float {
        val r1 = Math.toRadians(h1.toDouble())
        val r2 = Math.toRadians(h2.toDouble())
        val x = cos(r1) * (1.0 - alpha) + cos(r2) * alpha
        val y = sin(r1) * (1.0 - alpha) + sin(r2) * alpha
        return ((Math.toDegrees(atan2(y, x)).toFloat()) + 360f) % 360f
    }

    private fun clampHueAroundAnchor(candidateH: Float, anchorH: Float, maxDrift: Float): Float {
        val rawDiff = ((candidateH - anchorH + 540f) % 360f) - 180f
        if (abs(rawDiff) <= maxDrift) return candidateH
        val clamped = anchorH + rawDiff.coerceIn(-maxDrift, maxDrift)
        return (clamped + 360f) % 360f
    }
}
