/*
 * Copyright 2026 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

internal interface OhosImeAnimationSpec {
    val durationMillis: Double

    fun fractionAt(elapsedMillis: Double): Float
}

/** Uses the WindowAnimationCurve values and parameter order from @ohos.window. */
internal fun createOhosImeAnimationSpec(
    curve: Int,
    durationMillis: Double,
    params: DoubleArray,
): OhosImeAnimationSpec? {
    if (params.any { !it.isFinite() }) return null
    return when (curve) {
        // LINEAR = 0; its optional parameters have no effect.
        0 -> {
            if (!durationMillis.isFinite() || durationMillis < 0.0) return null
            LinearImeAnimationSpec(durationMillis)
        }
        // INTERPOLATION_SPRING = 1; duration is determined by its physical parameters.
        1 -> {
            if (params.size != 4) return null
            SpringImeAnimationSpec.create(params[0], params[1], params[2], params[3])
        }
        // CUBIC_BEZIER = 2; parameters are x1, y1, x2, y2.
        2 -> {
            if (
                params.size != 4 ||
                    !durationMillis.isFinite() ||
                    durationMillis < 0.0 ||
                    params[0] !in 0.0..1.0 ||
                    params[2] !in 0.0..1.0 ||
                    abs(params[1]) > Float.MAX_VALUE ||
                    abs(params[3]) > Float.MAX_VALUE
            )
                return null
            CubicBezierImeAnimationSpec(durationMillis, params[0], params[1], params[2], params[3])
        }
        else -> null
    }
}

private class LinearImeAnimationSpec(override val durationMillis: Double) : OhosImeAnimationSpec {
    override fun fractionAt(elapsedMillis: Double): Float =
        timeFraction(elapsedMillis, durationMillis).toFloat()
}

private class CubicBezierImeAnimationSpec(
    override val durationMillis: Double,
    private val x1: Double,
    private val y1: Double,
    private val x2: Double,
    private val y2: Double,
) : OhosImeAnimationSpec {
    override fun fractionAt(elapsedMillis: Double): Float {
        val fraction = timeFraction(elapsedMillis, durationMillis)
        if (fraction == 0.0 || fraction == 1.0) return fraction.toFloat()
        // Time is the curve's x coordinate, not its Bézier parameter.
        var low = 0.0
        var high = 1.0
        repeat(24) {
            val parameter = (low + high) * 0.5
            if (bezier(parameter, x1, x2) < fraction) low = parameter else high = parameter
        }
        return bezier((low + high) * 0.5, y1, y2).toFloat()
    }

    private fun bezier(t: Double, first: Double, second: Double): Double {
        val remaining = 1.0 - t
        return 3.0 * remaining * remaining * t * first +
            3.0 * remaining * t * t * second +
            t * t * t
    }
}

private fun timeFraction(elapsedMillis: Double, durationMillis: Double): Double =
    when {
        elapsedMillis.isNaN() || elapsedMillis < 0.0 -> 0.0
        durationMillis == 0.0 || elapsedMillis >= durationMillis -> 1.0
        else -> elapsedMillis / durationMillis
    }

/**
 * Rosen's RSRenderInterpolatingSpringAnimation uses a normalized displacement of -1 and the
 * supplied normalized velocity. RSSpringModel determines its duration independently of duration.
 */
private class SpringImeAnimationSpec
private constructor(
    private val omega: Double,
    private val dampingRatio: Double,
    private val velocity: Double,
) : OhosImeAnimationSpec {
    private val decay = -dampingRatio * omega
    private val frequency = omega * sqrt(abs(1.0 - dampingRatio * dampingRatio))
    private val critical = dampingRatio >= 1.0 && abs(dampingRatio - 1.0) <= Epsilon
    private val scale =
        when {
            dampingRatio < 1.0 -> (velocity + decay) / frequency
            critical -> velocity - omega
            else -> (velocity + decay - frequency) / (2.0 * frequency)
        }
    private val alternateScale = -1.0 - scale
    override val durationMillis: Double =
        floor(
            estimateDurationSeconds().coerceIn(MinDurationSeconds, MaxDurationSeconds) * 1000.0 +
                0.5
        )

    override fun fractionAt(elapsedMillis: Double): Float =
        when {
            elapsedMillis.isNaN() || elapsedMillis <= 0.0 -> 0f
            elapsedMillis >= durationMillis -> 1f
            else -> (1.0 + displacement(elapsedMillis / 1000.0)).toFloat()
        }

    private fun displacement(time: Double): Double =
        when {
            dampingRatio < 1.0 ->
                exp(decay * time) * (-cos(frequency * time) + scale * sin(frequency * time))
            critical -> (-1.0 + scale * time) * exp(-omega * time)
            else ->
                scale * exp((decay + frequency) * time) +
                    alternateScale * exp((decay - frequency) * time)
        }

    private fun estimateDurationSeconds(): Double {
        if (dampingRatio < 1.0) {
            val amplitude = sqrt(1.0 + scale * scale)
            return ln(amplitude / AmplitudeThreshold) / -decay
        }
        val extremumTime =
            if (critical) {
                    if (abs(scale) <= Epsilon) return ln(1.0 / AmplitudeThreshold) / omega
                    velocity / (omega * scale)
                } else {
                    val a = dampingRatio + sqrt(dampingRatio * dampingRatio - 1.0)
                    val b = dampingRatio - sqrt(dampingRatio * dampingRatio - 1.0)
                    val c = -omega + velocity * a
                    val d = -omega + velocity * b
                    val inverseDifference = 1.0 / (2.0 * frequency)
                    if (abs(c) <= Epsilon) {
                        return ln(
                            abs(inverseDifference * AmplitudeThreshold / (-omega * a + velocity))
                        ) / (-b * omega)
                    }
                    if (abs(d) <= Epsilon) {
                        return ln(
                            abs(inverseDifference * AmplitudeThreshold / (omega * b - velocity))
                        ) / (-a * omega)
                    }
                    if (c / d > Epsilon) inverseDifference * ln(c / d) else MinDurationSeconds
                }
                .coerceIn(MinDurationSeconds, MaxDurationSeconds)
        val extremum = displacement(extremumTime)
        val threshold = if (extremum > 0.0) AmplitudeThreshold else -AmplitudeThreshold
        return if (abs(extremum) < AmplitudeThreshold) {
            findThresholdTime(MinDurationSeconds, extremumTime, threshold)
        } else {
            findThresholdTime(extremumTime, MaxDurationSeconds, threshold)
        }
    }

    private fun findThresholdTime(start: Double, end: Double, threshold: Double): Double {
        var low = start
        var high = end
        val increasing = displacement(low) < displacement(high)
        while (low < high - MinDurationSeconds) {
            val middle = (low + high) * 0.5
            val value = displacement(middle)
            if (!value.isFinite()) return high
            if (abs(value - threshold) <= Epsilon) return middle
            if ((value < threshold) != increasing) high = middle else low = middle
        }
        return high
    }

    companion object {
        // RSAnimationTimingCurve::CreateInterpolatingSpring default ending accuracy.
        private const val AmplitudeThreshold = 0.00025
        private const val MinDurationSeconds = 0.001
        private const val MaxDurationSeconds = 300.0
        private const val Epsilon = 0.000001

        fun create(
            velocity: Double,
            mass: Double,
            stiffness: Double,
            damping: Double,
        ): SpringImeAnimationSpec? {
            if (mass <= 0.0 || stiffness <= 0.0 || damping <= 0.0) return null
            val naturalFrequency = sqrt(stiffness / mass)
            val ratio = damping / (2.0 * sqrt(mass * stiffness))
            if (!naturalFrequency.isFinite() || naturalFrequency <= 0.0 || !ratio.isFinite())
                return null
            val spec =
                SpringImeAnimationSpec(
                    omega = naturalFrequency.coerceAtMost(2.0 * PI / 0.00000001),
                    dampingRatio = ratio.coerceIn(0.0001, 10000.0),
                    velocity = velocity,
                )
            return spec.takeIf {
                abs(it.scale) <= Float.MAX_VALUE &&
                    abs(it.alternateScale) <= Float.MAX_VALUE &&
                    it.durationMillis.isFinite()
            }
        }
    }
}
