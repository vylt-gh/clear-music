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
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Single-pass `Beat This!` beat & downbeat tracker supporting both:
 * - **`small0`** (`15 MB`, `2.1M` params, `beat_this_small0.onnx` + `logmel.onnx`) — ultra-fast
 * - **`ft4`** (`82.6 MB`, `20.3M` params, `beat_this_core_fp32.onnx` + `beat_this_mel_fp32.onnx`)
 *
 * Uses ONNX Runtime `WebGpuExecutionProvider` (`CPU` fallback; `XNNPACK` for `ft4`) and runs
 * **1 forward pass** per window.
 */
class FastBeatTrackerOnnx(
    private val modelManager: AutomixModelManager,
    private val useSmallModel: Boolean = false,
) {
    private val mutex = Mutex()
    private var env: OrtEnvironment? = null
    private var melSession: OrtSession? = null
    private var coreSession: OrtSession? = null
    private var activeBackend: String = "CPU"
    private var gpuDisabledForSession: Boolean = false

    private val packId = if (useSmallModel) ModelPackId.BEAT_THIS_SMALL else ModelPackId.BEAT_THIS_FAST
    private val melFileName = if (useSmallModel) "logmel.onnx" else "beat_this_mel_fp32.onnx"
    private val coreFileName = if (useSmallModel) "beat_this_small0.onnx" else "beat_this_core_fp32.onnx"
    private val melInputName = if (useSmallModel) "audio" else "wav"
    private val modelLabel = if (useSmallModel) "beat_this_small0" else "beat_this_ft4"

    fun isReady(): Boolean = modelManager.isInstalled(packId)

    suspend fun analyzeWindow(
        mono22k: FloatArray,
        actualStartMs: Long,
    ): BeatGrid? = mutex.withLock {
        if (!isReady() || mono22k.size < SAMPLE_RATE) return null
        ensureSessionsLocked()
        val e = env ?: return null
        val melS = melSession ?: return null
        var activeCore = coreSession ?: return null

        val t0 = System.nanoTime()
        currentCoroutineContext().ensureActive()

        val mel2d = runMel(e, melS, mono22k) ?: return null
        val tMel = System.nanoTime()
        val totalFrames = mel2d.size / MEL_BINS
        if (totalFrames < 25) return null

        // Snap small0 to a fixed 1200-frame (24s) bucket so WebGPU shaders compile once and reuse
        // across every track while shrinking O(T^2) attention by 36% vs 1500 frames.
        val chunkFrames = if (useSmallModel) SMALL_CHUNK_SIZE else CHUNK_SIZE
        val chunkMel = FloatArray(chunkFrames * MEL_BINS)
        val copyFrames = min(totalFrames, chunkFrames - BORDER_SIZE)
        for (t in 0 until copyFrames) {
            System.arraycopy(mel2d, t * MEL_BINS, chunkMel, (t + BORDER_SIZE) * MEL_BINS, MEL_BINS)
        }

        val (beatLogits, downbeatLogits) = try {
            runCore(e, activeCore, chunkMel, chunkFrames)
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (ex: Exception) {
            if (activeBackend != "CPU") {
                Log.w(TAG, "$activeBackend inference failed on $modelLabel, falling back to CPU", ex)
                gpuDisabledForSession = true
                runCatching { coreSession?.close() }
                coreSession = null
                ensureSessionsLocked()
                activeCore = coreSession ?: return null
                runCore(e, activeCore, chunkMel, chunkFrames)
            } else {
                throw ex
            }
        }
        val tCore = System.nanoTime()

        // Minimal Beat This! postprocessor: positive local maxima within ±TOLERANCE frames
        val beatFrames = ArrayList<Int>()
        val dbCandidateFrames = ArrayList<Int>()
        val validEnd = min(chunkFrames, copyFrames + BORDER_SIZE)
        for (t in BORDER_SIZE until validEnd) {
            val bl = beatLogits[t]
            if (bl > 0f && isLocalMax(beatLogits, t, TOLERANCE)) {
                beatFrames.add(t - BORDER_SIZE)
            }
            val dl = downbeatLogits[t]
            if (dl > 0f && isLocalMax(downbeatLogits, t, TOLERANCE)) {
                dbCandidateFrames.add(t - BORDER_SIZE)
            }
        }

        // Snap every downbeat peak to nearest beat peak within ±3 frames (60ms)
        val beatTimes = LongArray(beatFrames.size) { actualStartMs + beatFrames[it].toLong() * FRAME_MS }
        val dbTimes = ArrayList<Long>()
        if (beatFrames.isNotEmpty()) {
            for (df in dbCandidateFrames) {
                val nearest = beatFrames.minByOrNull { abs(it - df) } ?: continue
                if (abs(nearest - df) <= TOLERANCE) {
                    val ms = actualStartMs + nearest.toLong() * FRAME_MS
                    if (dbTimes.isEmpty() || dbTimes.last() != ms) dbTimes.add(ms)
                }
            }
        }

        val melMs = (tMel - t0) / 1_000_000L
        val coreMs = (tCore - tMel) / 1_000_000L
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        val winDurMs = copyFrames.toLong() * FRAME_MS
        val grid = SignalFeatures.buildSmoothedBeatGrid(
            rawBeatsMs = beatTimes,
            rawDownbeatsMs = dbTimes.toLongArray(),
            windowDurationMs = winDurMs,
        )
        Log.i(
            TAG,
            "$modelLabel [$activeBackend] ${winDurMs}ms in ${elapsedMs}ms (mel=${melMs}ms core=${coreMs}ms): " +
                "bpm=${"%.1f".format(grid.bpm)} conf=${"%.2f".format(grid.bpmConfidence)} " +
                "stab=${"%.2f".format(grid.tempoStability)} beats=${grid.beatTimesMs.size} dbs=${grid.downbeatTimesMs.size}",
        )
        return grid
    }

    suspend fun release() = mutex.withLock {
        runCatching { coreSession?.close() }
        runCatching { melSession?.close() }
        coreSession = null
        melSession = null
    }

    private fun runMel(env: OrtEnvironment, session: OrtSession, wav: FloatArray): FloatArray? {
        val shape = if (useSmallModel) longArrayOf(1L, wav.size.toLong()) else longArrayOf(wav.size.toLong())
        val tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(wav), shape)
        return tensor.use { t ->
            session.run(mapOf(melInputName to t)).use { res ->
                val fb = (res.get(0) as OnnxTensor).floatBuffer
                val arr = FloatArray(fb.remaining())
                fb.get(arr)
                arr
            }
        }
    }

    private fun runCore(
        env: OrtEnvironment,
        session: OrtSession,
        chunkMel: FloatArray,
        chunkFrames: Int,
    ): Pair<FloatArray, FloatArray> {
        val tensor = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(chunkMel),
            longArrayOf(1L, chunkFrames.toLong(), MEL_BINS.toLong()),
        )
        val beats = FloatArray(chunkFrames)
        val downbeats = FloatArray(chunkFrames)
        tensor.use { t ->
            session.run(mapOf("mel" to t)).use { res ->
                (res.get(0) as OnnxTensor).floatBuffer.get(beats)
                (res.get(1) as OnnxTensor).floatBuffer.get(downbeats)
            }
        }
        return beats to downbeats
    }

    private fun ensureSessionsLocked() {
        if (melSession != null && coreSession != null) return
        val ortEnv = env ?: OrtEnvironment.getEnvironment().also { env = it }

        if (melSession == null) {
            val melOpts = baseCpuOptions()
            try {
                melSession = ortEnv.createSession(modelManager.fileFor(melFileName).absolutePath, melOpts)
            } finally {
                melOpts.close()
            }
        }

        val corePath = modelManager.fileFor(coreFileName).absolutePath
        if (!gpuDisabledForSession) {
            if (useSmallModel) {
                // Skip XNNPACK on small0 (allocates ~1.55 GB native arena without beating WebGPU/CPU).
                if (tryCreateCore(ortEnv, corePath, "WebGPU") { addWebGPU(emptyMap()) }) return
            } else {
                if (tryCreateCore(ortEnv, corePath, "WebGPU") { addWebGPU(emptyMap()) }) return
                if (tryCreateCore(ortEnv, corePath, "XNNPACK") { addXnnpack(emptyMap()) }) return
            }
        }

        val cpuOpts = baseCpuOptions()
        try {
            coreSession = ortEnv.createSession(corePath, cpuOpts)
            activeBackend = "CPU"
            Log.i(TAG, "Loaded $modelLabel on CPU")
        } finally {
            cpuOpts.close()
        }
    }

    private fun tryCreateCore(
        ortEnv: OrtEnvironment,
        corePath: String,
        label: String,
        configureEp: OrtSession.SessionOptions.() -> Unit,
    ): Boolean {
        val opts = baseCpuOptions()
        return try {
            opts.configureEp()
            coreSession = ortEnv.createSession(corePath, opts)
            activeBackend = label
            Log.i(TAG, "Loaded $modelLabel on $label")
            true
        } catch (e: Exception) {
            Log.w(TAG, "EP $label unavailable for $modelLabel: ${e.message}")
            false
        } finally {
            opts.close()
        }
    }

    private fun baseCpuOptions(): OrtSession.SessionOptions =
        OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(2)
            setInterOpNumThreads(1)
            addConfigEntry("session.intra_op.allow_spinning", "0")
            addConfigEntry("session.inter_op.allow_spinning", "0")
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }

    companion object {
        private const val TAG = "ClearMusicBeat"
        const val SMALL_ANALYZER_ID = "beat_this_small_2"
        const val ANALYZER_ID = "beat_this_ft4_1"
        const val SAMPLE_RATE = 22_050
        private const val FRAME_MS = 20L
        private const val MEL_BINS = 128
        private const val SMALL_CHUNK_SIZE = 1200
        private const val CHUNK_SIZE = 1500
        private const val BORDER_SIZE = 6
        private const val TOLERANCE = 3

        internal fun isLocalMax(arr: FloatArray, idx: Int, radius: Int): Boolean {
            val v = arr[idx]
            val lo = max(0, idx - radius)
            val hi = min(arr.lastIndex, idx + radius)
            for (j in lo..hi) {
                if (arr[j] > v || (j < idx && arr[j] == v)) return false
            }
            return true
        }
    }
}
