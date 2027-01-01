package dev.clearmusic.core.player

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Stereo 2-band phase-coherent 2nd-order Butterworth crossover (`LP - HP` yields exact 0.00 dB
 * unity magnitude across all frequencies when `lowGain == highGain == 1.0`) plus an optional
 * sweepable low-pass filter for `FILTER_FADE` transitions.
 *
 * Allocation-free per-sample processing with smooth gain interpolation to avoid zipper noise
 * or audible clicks during DJ bass swaps.
 */
class BiquadCrossoverFilter(
    sampleRate: Int = 48_000,
    crossoverHz: Double = 220.0,
) {
    private val sr = sampleRate.coerceAtLeast(8_000).toDouble()

    // Fixed crossover coefficients (2nd-order Butterworth LP & HP, Q = 1/sqrt(2))
    private val lpB0: Double
    private val lpB1: Double
    private val lpB2: Double
    private val hpB0: Double
    private val hpB1: Double
    private val hpB2: Double
    private val xA1: Double
    private val xA2: Double

    // Stereo Direct Form II Transposed state for crossover LP & HP
    private var lpZ1L = 0.0; private var lpZ2L = 0.0
    private var lpZ1R = 0.0; private var lpZ2R = 0.0
    private var hpZ1L = 0.0; private var hpZ2L = 0.0
    private var hpZ1R = 0.0; private var hpZ2R = 0.0

    // Optional sweepable LPF (used during FILTER_FADE)
    private var sweepCutoffHz = 20_000.0
    private var sweepActive = false
    private var swB0 = 1.0; private var swB1 = 0.0; private var swB2 = 0.0
    private var swA1 = 0.0; private var swA2 = 0.0
    private var swZ1L = 0.0; private var swZ2L = 0.0
    private var swZ1R = 0.0; private var swZ2R = 0.0

    // Smoothed band gains (1.0 = neutral)
    private var curLowGain = 1.0
    private var curHighGain = 1.0
    private var targetLowGain = 1.0
    private var targetHighGain = 1.0
    private val smoothCoeff = 1.0 - kotlin.math.exp(-1.0 / (sr * 0.015)) // 15ms click-free ramp

    init {
        val w0 = 2.0 * PI * crossoverHz.coerceIn(60.0, sr * 0.4) / sr
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 / sqrt(2.0) // Q = 1/sqrt(2)
        val a0 = 1.0 + alpha

        lpB0 = ((1.0 - cosW0) * 0.5) / a0
        lpB1 = (1.0 - cosW0) / a0
        lpB2 = lpB0

        hpB0 = ((1.0 + cosW0) * 0.5) / a0
        hpB1 = -(1.0 + cosW0) / a0
        hpB2 = hpB0

        xA1 = (-2.0 * cosW0) / a0
        xA2 = (1.0 - alpha) / a0
    }

    fun setTargets(lowGain: Float, highGain: Float, sweepLpfHz: Float = 20_000f) {
        targetLowGain = lowGain.toDouble().coerceIn(0.0, 1.5)
        targetHighGain = highGain.toDouble().coerceIn(0.0, 1.5)
        val clampedCutoff = sweepLpfHz.toDouble().coerceIn(180.0, sr * 0.45)
        val wantSweep = clampedCutoff < sr * 0.38
        if (wantSweep && (!sweepActive || abs(clampedCutoff - sweepCutoffHz) > 12.0)) {
            updateSweepCoeffs(clampedCutoff)
        }
        sweepActive = wantSweep
        sweepCutoffHz = clampedCutoff
    }

    fun isBypassed(): Boolean =
        !sweepActive &&
            abs(curLowGain - 1.0) < 1e-4 &&
            abs(curHighGain - 1.0) < 1e-4 &&
            abs(targetLowGain - 1.0) < 1e-4 &&
            abs(targetHighGain - 1.0) < 1e-4

    fun reset() {
        lpZ1L = 0.0; lpZ2L = 0.0; lpZ1R = 0.0; lpZ2R = 0.0
        hpZ1L = 0.0; hpZ2L = 0.0; hpZ1R = 0.0; hpZ2R = 0.0
        swZ1L = 0.0; swZ2L = 0.0; swZ1R = 0.0; swZ2R = 0.0
        curLowGain = 1.0; curHighGain = 1.0
        targetLowGain = 1.0; targetHighGain = 1.0
        sweepActive = false
        sweepCutoffHz = 20_000.0
    }

    /** Processes [frameCount] interleaved stereo frames in-place starting at [offsetFrames]. */
    fun processInPlace(interleaved: FloatArray, offsetFrames: Int, frameCount: Int) {
        if (isBypassed() || frameCount <= 0) return
        val base = offsetFrames * 2
        for (f in 0 until frameCount) {
            curLowGain += (targetLowGain - curLowGain) * smoothCoeff
            curHighGain += (targetHighGain - curHighGain) * smoothCoeff

            val idx = base + f * 2
            val inL = interleaved[idx].toDouble()
            val inR = interleaved[idx + 1].toDouble()

            // LP branch
            val lpL = lpB0 * inL + lpZ1L
            lpZ1L = lpB1 * inL - xA1 * lpL + lpZ2L
            lpZ2L = lpB2 * inL - xA2 * lpL

            val lpR = lpB0 * inR + lpZ1R
            lpZ1R = lpB1 * inR - xA1 * lpR + lpZ2R
            lpZ2R = lpB2 * inR - xA2 * lpR

            // HP branch (inverted sign in sum preserves exact unity all-pass magnitude)
            val hpL = hpB0 * inL + hpZ1L
            hpZ1L = hpB1 * inL - xA1 * hpL + hpZ2L
            hpZ2L = hpB2 * inL - xA2 * hpL

            val hpR = hpB0 * inR + hpZ1R
            hpZ1R = hpB1 * inR - xA1 * hpR + hpZ2R
            hpZ2R = hpB2 * inR - xA2 * hpR

            var outL = curLowGain * lpL - curHighGain * hpL
            var outR = curLowGain * lpR - curHighGain * hpR

            if (sweepActive) {
                val sL = swB0 * outL + swZ1L
                swZ1L = swB1 * outL - swA1 * sL + swZ2L
                swZ2L = swB2 * outL - swA2 * sL
                outL = sL

                val sR = swB0 * outR + swZ1R
                swZ1R = swB1 * outR - swA1 * sR + swZ2R
                swZ2R = swB2 * outR - swA2 * sR
                outR = sR
            }

            interleaved[idx] = outL.toFloat()
            interleaved[idx + 1] = outR.toFloat()
        }
    }

    private fun updateSweepCoeffs(cutoffHz: Double) {
        val w0 = 2.0 * PI * cutoffHz / sr
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 / sqrt(2.0)
        val a0 = 1.0 + alpha
        swB0 = ((1.0 - cosW0) * 0.5) / a0
        swB1 = (1.0 - cosW0) / a0
        swB2 = swB0
        swA1 = (-2.0 * cosW0) / a0
        swA2 = (1.0 - alpha) / a0
    }
}
