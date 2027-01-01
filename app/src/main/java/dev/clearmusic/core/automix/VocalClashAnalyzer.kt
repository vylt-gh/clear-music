package dev.clearmusic.core.automix

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.util.Log
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.FloatBuffer
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Optional vocal-presence estimator backed by `model_vocals_umxhq_int8.onnx` (Open-Unmix HQ).
 * Runs a single forward pass on a 22.3s stereo 44.1 kHz window (`[1, 2, 2049, 960]`) and returns
 * a normalized vocal-presence envelope (`0..1`) aligned to [WindowEnvelope.hopMs] bins so
 * [TransitionPlanner] avoids overlapping lead vocals across Track A and Track B.
 */
class VocalClashAnalyzer(
    private val modelManager: AutomixModelManager,
) {
    private val mutex = Mutex()
    private var env: OrtEnvironment? = null
    private var session: OrtSession? = null

    fun isReady(): Boolean = modelManager.isInstalled(ModelPackId.VOCAL_GUARD_UMX)

    suspend fun analyzeVocalEnvelope(
        left44k: FloatArray,
        right44k: FloatArray,
        windowStartMs: Long,
        targetEnvelope: WindowEnvelope,
    ): FloatArray? = mutex.withLock {
        if (!isReady() || left44k.isEmpty() || targetEnvelope.rms.isEmpty()) return null
        ensureSessionLocked()
        val e = env ?: return null
        val s = session ?: return null

        val t0 = System.nanoTime()
        currentCoroutineContext().ensureActive()

        val mixMag = SignalFeatures.computeUmxHqMagnitude(left44k, right44k, UMX_FRAMES)
        currentCoroutineContext().ensureActive()

        val vocalMag = FloatArray(mixMag.size)
        val inputTensor = OnnxTensor.createTensor(
            e,
            FloatBuffer.wrap(mixMag),
            longArrayOf(1L, 2L, UMX_BINS.toLong(), UMX_FRAMES.toLong()),
        )
        inputTensor.use { tensor ->
            s.run(mapOf("mix_magnitude" to tensor)).use { res ->
                (res.get(0) as OnnxTensor).floatBuffer.get(vocalMag)
            }
        }

        // Compute per-STFT-frame vocal presence score in vocal band (~180 Hz .. 4.5 kHz -> bins 17..420)
        val rawVocalPerFrame = FloatArray(UMX_FRAMES)
        val binLo = 17
        val binHi = 420
        val chStride = UMX_BINS * UMX_FRAMES
        var maxScore = MIN_VOCAL_NORM_FLOOR
        for (f in 0 until UMX_FRAMES) {
            var vSum = 0.0
            var mSum = 0.0
            for (b in binLo..binHi) {
                val idx0 = b * UMX_FRAMES + f
                val idx1 = chStride + idx0
                val vmRaw = (vocalMag[idx0] + vocalMag[idx1]) * 0.5
                val mmRaw = (mixMag[idx0] + mixMag[idx1]) * 0.5
                if (vmRaw.isFinite()) vSum += vmRaw * vmRaw
                if (mmRaw.isFinite()) mSum += mmRaw * mmRaw
            }
            val vRms = sqrt(vSum / (binHi - binLo + 1))
            val mRms = sqrt(mSum / (binHi - binLo + 1))
            val ratio = if (mRms > 1e-4) (vRms / (mRms + 1e-4)).coerceIn(0.0, 1.0) else 0.0
            val rawScore = (vRms * ratio).toFloat()
            val score = if (rawScore.isFinite()) rawScore else 0f
            rawVocalPerFrame[f] = score
            if (score > maxScore) maxScore = score
        }

        // Map UMX frames (hop = 1024 / 44100 ≈ 23.22 ms) onto targetEnvelope bins
        val out = FloatArray(targetEnvelope.rms.size)
        val counts = IntArray(targetEnvelope.rms.size)
        val validUmxFrames = min(UMX_FRAMES, (left44k.size / UMX_HOP).coerceAtLeast(1))
        val normInv = 1f / maxScore
        for (f in 0 until validUmxFrames) {
            val frameMs = windowStartMs + (f * 1024L * 1000L) / SAMPLE_RATE
            val bin = Math.floorDiv(frameMs - targetEnvelope.startOffsetMs, targetEnvelope.hopMs.toLong()).toInt()
            if (bin in out.indices) {
                val norm = rawVocalPerFrame[f] * normInv
                out[bin] += if (norm.isFinite()) norm.coerceIn(0f, 1f) else 0f
                counts[bin]++
            }
        }
        for (i in out.indices) {
            if (counts[i] > 0) out[i] = (out[i] / counts[i]).coerceIn(0f, 1f)
        }

        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        Log.i(TAG, "UMX-HQ vocal guard analyzed ${validUmxFrames} frames in ${elapsedMs}ms")
        return out
    }

    suspend fun release() = mutex.withLock {
        runCatching { session?.close() }
        session = null
    }

    private fun ensureSessionLocked() {
        if (session != null) return
        val ortEnv = env ?: OrtEnvironment.getEnvironment().also { env = it }
        val opts = OrtSession.SessionOptions().apply {
            // Leave big cores free for UI/RenderThread/audio and prevent futex busy-spinning.
            setIntraOpNumThreads(2)
            setInterOpNumThreads(1)
            addConfigEntry("session.intra_op.allow_spinning", "0")
            addConfigEntry("session.inter_op.allow_spinning", "0")
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        try {
            session = ortEnv.createSession(
                modelManager.fileFor("model_vocals_umxhq_int8.onnx").absolutePath,
                opts,
            )
        } finally {
            opts.close()
        }
    }

    companion object {
        private const val TAG = "ClearMusicVocal"
        const val SAMPLE_RATE = 44_100
        const val WINDOW_DURATION_MS = 22_290L // 960 * 1024 / 44100 s
        private const val UMX_BINS = 2049
        private const val UMX_FRAMES = 960
        private const val UMX_HOP = 1024
        private const val MIN_VOCAL_NORM_FLOOR = 0.08f // Prevents quiet bleed/noise from normalizing to 1.0
    }
}
