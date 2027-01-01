package dev.clearmusic.core.player

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Stereo 2-band **Linkwitz-Riley 4th-order (LR4)** crossover (`LP2² + HP2²` gives exact **0.0000 dB**
 * unity magnitude across all frequencies with `-24 dB/oct` slope and `-45 dB` sub-bass cut at 60 Hz,
 * matching club DJ mixers) plus an optional sweepable low-pass filter for `FILTER_FADE` transitions.
 *
 * Allocation-free per-sample processing with smooth gain interpolation to avoid zipper noise
 * or audible clicks during DJ bass swaps.
 */
class BiquadCrossoverFilter(
    sampleRate: Int = 48_000,
    crossoverHz: Double = 220.0,
) {
    private val sr = sampleRate.coerceAtLeast(8_000).toDouble()

    // Fixed LR4 crossover coefficients (two cascaded 2nd-order Butterworth LP/HP, Q = 1/sqrt(2))
    private val lpB0: Double
    private val lpB1: Double
    private val lpB2: Double
    private val hpB0: Double
    private val hpB1: Double
    private val hpB2: Double
    private val xA1: Double
    private val xA2: Double

    // Stereo Direct Form II Transposed state for 2 cascaded LP & 2 cascaded HP stages
    private var lp1Z1L = 0.0; private var lp1Z2L = 0.0
    private var lp1Z1R = 0.0; private var lp1Z2R = 0.0
    private var lp2Z1L = 0.0; private var lp2Z2L = 0.0
    private var lp2Z1R = 0.0; private var lp2Z2R = 0.0
    private var hp1Z1L = 0.0; private var hp1Z2L = 0.0
    private var hp1Z1R = 0.0; private var hp1Z2R = 0.0
    private var hp2Z1L = 0.0; private var hp2Z2L = 0.0
    private var hp2Z1R = 0.0; private var hp2Z2R = 0.0

    // Optional sweepable LPF (used during FILTER_FADE)
    private var sweepCutoffHz = 20_000.0
    private var lastCoeffCutoffHz = 20_000.0
    private var sweepActive = false
    private var crossoverEngaged = false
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
        if (lowGain.isFinite()) targetLowGain = lowGain.toDouble().coerceIn(0.0, 1.5)
        if (highGain.isFinite()) targetHighGain = highGain.toDouble().coerceIn(0.0, 1.5)
        if (abs(targetLowGain - 1.0) >= 1e-4 || abs(targetHighGain - 1.0) >= 1e-4) {
            crossoverEngaged = true
        }
        if (!sweepLpfHz.isFinite()) return
        val clampedCutoff = sweepLpfHz.toDouble().coerceIn(180.0, sr * 0.45)
        val wantSweep = clampedCutoff < sr * 0.38
        if (wantSweep && !sweepActive) {
            swZ1L = 0.0; swZ2L = 0.0; swZ1R = 0.0; swZ2R = 0.0
            updateSweepCoeffs(clampedCutoff)
            lastCoeffCutoffHz = clampedCutoff
        } else if (wantSweep && abs(clampedCutoff - lastCoeffCutoffHz) > 12.0) {
            updateSweepCoeffs(clampedCutoff)
            lastCoeffCutoffHz = clampedCutoff
        }
        sweepActive = wantSweep
        sweepCutoffHz = clampedCutoff
    }

    fun isBypassed(): Boolean =
        !sweepActive && !crossoverEngaged &&
            abs(curLowGain - 1.0) < 1e-4 &&
            abs(curHighGain - 1.0) < 1e-4 &&
            abs(targetLowGain - 1.0) < 1e-4 &&
            abs(targetHighGain - 1.0) < 1e-4

    fun reset() {
        lp1Z1L = 0.0; lp1Z2L = 0.0; lp1Z1R = 0.0; lp1Z2R = 0.0
        lp2Z1L = 0.0; lp2Z2L = 0.0; lp2Z1R = 0.0; lp2Z2R = 0.0
        hp1Z1L = 0.0; hp1Z2L = 0.0; hp1Z1R = 0.0; hp1Z2R = 0.0
        hp2Z1L = 0.0; hp2Z2L = 0.0; hp2Z1R = 0.0; hp2Z2R = 0.0
        swZ1L = 0.0; swZ2L = 0.0; swZ1R = 0.0; swZ2R = 0.0
        curLowGain = 1.0; curHighGain = 1.0
        targetLowGain = 1.0; targetHighGain = 1.0
        sweepActive = false
        crossoverEngaged = false
        sweepCutoffHz = 20_000.0
        lastCoeffCutoffHz = 20_000.0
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

            // LP stage 1 -> stage 2 (LR4 low band)
            val lp1L = lpB0 * inL + lp1Z1L
            lp1Z1L = lpB1 * inL - xA1 * lp1L + lp1Z2L
            lp1Z2L = lpB2 * inL - xA2 * lp1L
            val lpL = lpB0 * lp1L + lp2Z1L
            lp2Z1L = lpB1 * lp1L - xA1 * lpL + lp2Z2L
            lp2Z2L = lpB2 * lp1L - xA2 * lpL

            val lp1R = lpB0 * inR + lp1Z1R
            lp1Z1R = lpB1 * inR - xA1 * lp1R + lp1Z2R
            lp1Z2R = lpB2 * inR - xA2 * lp1R
            val lpR = lpB0 * lp1R + lp2Z1R
            lp2Z1R = lpB1 * lp1R - xA1 * lpR + lp2Z2R
            lp2Z2R = lpB2 * lp1R - xA2 * lpR

            // HP stage 1 -> stage 2 (LR4 high band)
            val hp1L = hpB0 * inL + hp1Z1L
            hp1Z1L = hpB1 * inL - xA1 * hp1L + hp1Z2L
            hp1Z2L = hpB2 * inL - xA2 * hp1L
            val hpL = hpB0 * hp1L + hp2Z1L
            hp2Z1L = hpB1 * hp1L - xA1 * hpL + hp2Z2L
            hp2Z2L = hpB2 * hp1L - xA2 * hpL

            val hp1R = hpB0 * inR + hp1Z1R
            hp1Z1R = hpB1 * inR - xA1 * hp1R + hp1Z2R
            hp1Z2R = hpB2 * inR - xA2 * hp1R
            val hpR = hpB0 * hp1R + hp2Z1R
            hp2Z1R = hpB1 * hp1R - xA1 * hpR + hp2Z2R
            hp2Z2R = hpB2 * hp1R - xA2 * hpR

            var outL = curLowGain * lpL + curHighGain * hpL
            var outR = curLowGain * lpR + curHighGain * hpR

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
