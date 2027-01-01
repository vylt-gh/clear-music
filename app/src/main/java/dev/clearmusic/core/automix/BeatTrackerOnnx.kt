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
import java.nio.LongBuffer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * On-device ISMIR 2026 `md_beat_this` masked-diffusion beat & downbeat tracker running via
 * ONNX Runtime Android across its 3 split graphs:
 * 1. `md_beat_mel.onnx`: `wav[samples]` (22050 Hz mono) -> `logmel[frames, 128]`
 * 2. `md_beat_frontend_cpu.onnx`: `spect[1, 1500, 128]` -> `features[1, 1500, 512]` (1× per chunk)
 * 3. `md_beat_core_cpu.onnx`: `features + beat_tokens + downbeat_tokens` -> `beat_logits + downbeat_logits` (8 unmask steps)
 */
class BeatTrackerOnnx(
    private val modelManager: AutomixModelManager,
) {
    private val mutex = Mutex()
    private var env: OrtEnvironment? = null
    private var melSession: OrtSession? = null
    private var frontendSession: OrtSession? = null
    private var coreSession: OrtSession? = null

    private var activeBackend: String = "CPU"
    private var gpuDisabledForSession: Boolean = false

    fun isReady(): Boolean =
        modelManager.isInstalled(ModelPackId.MD_BEAT_THIS_GPU) ||
            modelManager.isInstalled(ModelPackId.MD_BEAT_THIS)

    fun backendLabel(): String = activeBackend

    suspend fun analyzeWindow(
        mono22k: FloatArray,
        actualStartMs: Long,
    ): BeatGrid? = mutex.withLock {
        if (!isReady() || mono22k.size < SAMPLE_RATE) return null
        ensureSessionsLocked()
        val e = env ?: return null
        val melS = melSession ?: return null
        val feS = frontendSession ?: return null
        val coreS = coreSession ?: return null

        val t0 = System.nanoTime()
        currentCoroutineContext().ensureActive()

        // 1. Run exact torchaudio log-mel frontend graph
        val mel2d = runMel(e, melS, mono22k) ?: return null
        val totalFrames = mel2d.size / MEL_BINS
        if (totalFrames < 25) return null

        // 2. Split into 30s (1500-frame) overlapping chunks with 6-frame left border
        val paddedFrames = totalFrames + BORDER_SIZE
        val starts = ArrayList<Int>()
        if (paddedFrames <= CHUNK_SIZE) {
            starts.add(0)
        } else {
            var pos = 0
            while (pos < paddedFrames - CHUNK_SIZE) {
                starts.add(pos)
                pos += (CHUNK_SIZE - OVERLAP)
            }
            starts.add(paddedFrames - CHUNK_SIZE)
        }

        val predBeats = ArrayList<BooleanArray>(starts.size)
        val predDownbeats = ArrayList<BooleanArray>(starts.size)

        var activeFe = feS
        var activeCore = coreS
        for (i in starts.indices) {
            currentCoroutineContext().ensureActive()
            val start = starts[i]
            val chunkMel = FloatArray(CHUNK_SIZE * MEL_BINS)
            val validChunkLen = min(CHUNK_SIZE, paddedFrames - start)
            for (t in 0 until validChunkLen) {
                val srcFrame = start + t - BORDER_SIZE
                if (srcFrame in 0 until totalFrames) {
                    System.arraycopy(mel2d, srcFrame * MEL_BINS, chunkMel, t * MEL_BINS, MEL_BINS)
                }
            }

            // Prefix conditioning from previous overlapping chunk (excluding last DISCARD=100 frames)
            var prefixBeat: BooleanArray? = null
            var prefixDownbeat: BooleanArray? = null
            if (i > 0) {
                val overlapStart = starts[i] - starts[i - 1]
                val prefixLen = (CHUNK_SIZE - DISCARD - overlapStart).coerceAtLeast(0)
                if (prefixLen > 0) {
                    prefixBeat = predBeats[i - 1].copyOfRange(overlapStart, overlapStart + prefixLen)
                    prefixDownbeat = predDownbeats[i - 1].copyOfRange(overlapStart, overlapStart + prefixLen)
                }
            }

            val (features, beatPair) = try {
                val f = runFrontend(e, activeFe, chunkMel) ?: return null
                val bp = runMaskedDiffusion(
                    env = e,
                    core = activeCore,
                    features = f,
                    validLen = validChunkLen,
                    prefixBeat = prefixBeat,
                    prefixDownbeat = prefixDownbeat,
                )
                f to bp
            } catch (ex: kotlinx.coroutines.CancellationException) {
                throw ex
            } catch (ex: Exception) {
                if (activeBackend != "CPU") {
                    Log.w(TAG, "$activeBackend inference failed, falling back to CPU", ex)
                    gpuDisabledForSession = true
                    releaseCoreAndFrontendLocked()
                    ensureSessionsLocked()
                    activeFe = frontendSession ?: return null
                    activeCore = coreSession ?: return null
                    val f = runFrontend(e, activeFe, chunkMel) ?: return null
                    val bp = runMaskedDiffusion(
                        env = e,
                        core = activeCore,
                        features = f,
                        validLen = validChunkLen,
                        prefixBeat = prefixBeat,
                        prefixDownbeat = prefixDownbeat,
                    )
                    f to bp
                } else {
                    throw ex
                }
            }
            @Suppress("UNUSED_VARIABLE")
            val ignored = features
            predBeats.add(beatPair.first)
            predDownbeats.add(beatPair.second)
        }

        // 3. Aggregate chunk predictions back to full spectrogram length
        val aggBeat = aggregatePredictions(predBeats, starts, totalFrames)
        val aggDownbeat = aggregatePredictions(predDownbeats, starts, totalFrames)

        val beatTimes = ArrayList<Long>()
        val downbeatTimes = ArrayList<Long>()
        for (f in 0 until totalFrames) {
            val ms = actualStartMs + f.toLong() * FRAME_MS
            if (aggBeat[f]) beatTimes.add(ms)
            if (aggDownbeat[f]) downbeatTimes.add(ms)
        }

        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        val winDurMs = (mono22k.size * 1000L) / SAMPLE_RATE
        val grid = SignalFeatures.buildSmoothedBeatGrid(
            rawBeatsMs = beatTimes.toLongArray(),
            rawDownbeatsMs = downbeatTimes.toLongArray(),
            windowDurationMs = winDurMs,
        )
        Log.i(
            TAG,
            "md_beat_this [$activeBackend] analyzed ${winDurMs}ms window in ${elapsedMs}ms: bpm=${"%.1f".format(grid.bpm)} " +
                "conf=${"%.2f".format(grid.bpmConfidence)} stab=${"%.2f".format(grid.tempoStability)} " +
                "beats=${grid.beatTimesMs.size} downbeats=${grid.downbeatTimesMs.size}",
        )
        return grid
    }

    suspend fun release() = mutex.withLock {
        releaseCoreAndFrontendLocked()
        runCatching { melSession?.close() }
        melSession = null
    }

    private fun releaseCoreAndFrontendLocked() {
        runCatching { coreSession?.close() }
        runCatching { frontendSession?.close() }
        coreSession = null
        frontendSession = null
    }

    private fun ensureSessionsLocked() {
        if (melSession != null && frontendSession != null && coreSession != null) return
        val ortEnv = env ?: OrtEnvironment.getEnvironment().also { env = it }

        if (melSession == null) {
            val melOpts = baseCpuOptions(threads = 2)
            try {
                melSession = ortEnv.createSession(modelManager.fileFor("md_beat_mel.onnx").absolutePath, melOpts)
            } finally {
                melOpts.close()
            }
        }

        val useGpuModel = modelManager.isInstalled(ModelPackId.MD_BEAT_THIS_GPU)
        val feFile = if (useGpuModel) "md_beat_frontend.onnx" else "md_beat_frontend_cpu.onnx"
        val coreFile = if (useGpuModel) "md_beat_core.onnx" else "md_beat_core_cpu.onnx"
        val fePath = modelManager.fileFor(feFile).absolutePath
        val corePath = modelManager.fileFor(coreFile).absolutePath

        if (!gpuDisabledForSession) {
            // 1. Prefer WebGPU (Vulkan via Dawn on Adreno 810): verified on A059P (394 MB RAM, ~43% CPU).
            //    NNAPI-FP16 is skipped because ORT fails at runtime on md_beat_this ("0 size output").
            if (tryCreatePair(ortEnv, fePath, corePath, "WebGPU") { addWebGPU(emptyMap()) }) return
            // 2. Fallback: XNNPACK accelerated CPU kernels
            if (tryCreatePair(ortEnv, fePath, corePath, "XNNPACK") { addXnnpack(emptyMap()) }) return
        }

        // 4. Final safe fallback: CPU (2 threads, no busy-spin)
        val cpuOpts = baseCpuOptions(threads = 2)
        try {
            frontendSession = ortEnv.createSession(fePath, cpuOpts)
            coreSession = ortEnv.createSession(corePath, cpuOpts)
            activeBackend = "CPU"
            Log.i(TAG, "Loaded md_beat_this on CPU ($coreFile)")
        } catch (e: Exception) {
            releaseCoreAndFrontendLocked()
            throw e
        } finally {
            cpuOpts.close()
        }
    }

    private fun tryCreatePair(
        ortEnv: OrtEnvironment,
        fePath: String,
        corePath: String,
        label: String,
        configureEp: OrtSession.SessionOptions.() -> Unit,
    ): Boolean {
        val opts = baseCpuOptions(threads = 2)
        return try {
            opts.configureEp()
            val fe = ortEnv.createSession(fePath, opts)
            val core = try {
                ortEnv.createSession(corePath, opts)
            } catch (e: Exception) {
                runCatching { fe.close() }
                throw e
            }
            frontendSession = fe
            coreSession = core
            activeBackend = label
            Log.i(TAG, "Loaded md_beat_this on $label (${corePath.substringAfterLast('/')})")
            true
        } catch (e: Exception) {
            Log.w(TAG, "EP $label unavailable for md_beat_this: ${e.message}")
            releaseCoreAndFrontendLocked()
            false
        } finally {
            opts.close()
        }
    }

    private fun baseCpuOptions(threads: Int): OrtSession.SessionOptions =
        OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(threads)
            setInterOpNumThreads(1)
            addConfigEntry("session.intra_op.allow_spinning", "0")
            addConfigEntry("session.inter_op.allow_spinning", "0")
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }

    private fun runMel(env: OrtEnvironment, session: OrtSession, wav: FloatArray): FloatArray? {
        val tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(wav), longArrayOf(wav.size.toLong()))
        return tensor.use { t ->
            session.run(mapOf("wav" to t)).use { res ->
                val outTensor = res.get(0) as? OnnxTensor ?: return null
                val fb = outTensor.floatBuffer
                val arr = FloatArray(fb.remaining())
                fb.get(arr)
                arr
            }
        }
    }

    private fun runFrontend(env: OrtEnvironment, session: OrtSession, chunkMel: FloatArray): FloatArray? {
        val tensor = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(chunkMel),
            longArrayOf(1L, CHUNK_SIZE.toLong(), MEL_BINS.toLong()),
        )
        return tensor.use { t ->
            session.run(mapOf("spect" to t)).use { res ->
                val outTensor = res.get(0) as? OnnxTensor ?: return null
                val fb = outTensor.floatBuffer
                val arr = FloatArray(fb.remaining())
                fb.get(arr)
                arr
            }
        }
    }

    /**
     * Exact port of `md_beat_this/diffusion.py:unmask` (8 iterative unmasking steps).
     */
    private suspend fun runMaskedDiffusion(
        env: OrtEnvironment,
        core: OrtSession,
        features: FloatArray,
        validLen: Int,
        prefixBeat: BooleanArray?,
        prefixDownbeat: BooleanArray?,
    ): Pair<BooleanArray, BooleanArray> {
        val beatTokens = LongArray(CHUNK_SIZE) { TOKEN_MASK }
        val downbeatTokens = LongArray(CHUNK_SIZE) { TOKEN_MASK }
        val beatMasked = BooleanArray(CHUNK_SIZE) { true }
        val downbeatMasked = BooleanArray(CHUNK_SIZE) { true }

        if (prefixBeat != null && prefixDownbeat != null) {
            val n = min(prefixBeat.size, CHUNK_SIZE)
            for (i in 0 until n) {
                beatTokens[i] = if (prefixBeat[i]) TOKEN_EVENT else TOKEN_NO_EVENT
                downbeatTokens[i] = if (prefixDownbeat[i]) TOKEN_EVENT else TOKEN_NO_EVENT
                beatMasked[i] = false
                downbeatMasked[i] = false
            }
        }
        if (validLen < CHUNK_SIZE) {
            for (i in validLen until CHUNK_SIZE) {
                beatTokens[i] = TOKEN_PAD
                downbeatTokens[i] = TOKEN_PAD
                beatMasked[i] = false
                downbeatMasked[i] = false
            }
        }

        val featTensor = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(features),
            longArrayOf(1L, CHUNK_SIZE.toLong(), FEAT_DIM.toLong()),
        )
        var lastPredBeat = LongArray(CHUNK_SIZE) { TOKEN_NO_EVENT }
        var lastPredDownbeat = LongArray(CHUNK_SIZE) { TOKEN_NO_EVENT }

        featTensor.use { ft ->
            for (step in 0 until DIFFUSION_STEPS) {
                currentCoroutineContext().ensureActive()
                val btTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(beatTokens), longArrayOf(1L, CHUNK_SIZE.toLong()))
                val dtTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(downbeatTokens), longArrayOf(1L, CHUNK_SIZE.toLong()))
                val beatLogits = FloatArray(CHUNK_SIZE)
                val downbeatLogits = FloatArray(CHUNK_SIZE)
                btTensor.use { btt ->
                    dtTensor.use { dtt ->
                        core.run(
                            mapOf(
                                "features" to ft,
                                "beat_tokens" to btt,
                                "downbeat_tokens" to dtt,
                            ),
                        ).use { res ->
                            (res.get(0) as OnnxTensor).floatBuffer.get(beatLogits)
                            (res.get(1) as OnnxTensor).floatBuffer.get(downbeatLogits)
                        }
                    }
                }

                // predict_tokens: positive local maxima within ±TOLERANCE for beat; beat & downbeat > 0 for downbeat
                val predBeat = LongArray(CHUNK_SIZE) { TOKEN_NO_EVENT }
                val predDownbeat = LongArray(CHUNK_SIZE) { TOKEN_NO_EVENT }
                for (i in 0 until CHUNK_SIZE) {
                    val v = beatLogits[i]
                    if (v > 0f && isLocalMax(beatLogits, i, TOLERANCE)) {
                        predBeat[i] = TOKEN_EVENT
                        if (downbeatLogits[i] > 0f) {
                            predDownbeat[i] = TOKEN_EVENT
                        }
                    }
                }
                lastPredBeat = predBeat
                lastPredDownbeat = predDownbeat

                val remSteps = DIFFUSION_STEPS - step
                val selBeat = spareSuppressed(
                    selected = selectFrames(beatLogits, beatMasked, remSteps),
                    predictions = predBeat,
                    masked = beatMasked,
                    logits = beatLogits,
                    tolerance = TOLERANCE,
                )
                val selDownbeat = spareSuppressed(
                    selected = selectFrames(downbeatLogits, downbeatMasked, remSteps),
                    predictions = predDownbeat,
                    masked = downbeatMasked,
                    logits = downbeatLogits,
                    tolerance = TOLERANCE,
                )

                for (i in 0 until CHUNK_SIZE) {
                    if (selBeat[i]) {
                        beatTokens[i] = predBeat[i]
                        beatMasked[i] = false
                    }
                    if (selDownbeat[i]) {
                        downbeatTokens[i] = predDownbeat[i]
                        downbeatMasked[i] = false
                    }
                }

                // Downbeats force beats and resolve conflicts within tolerance
                val forced = BooleanArray(CHUNK_SIZE)
                var anyForced = false
                for (i in 0 until CHUNK_SIZE) {
                    if (selDownbeat[i] && downbeatTokens[i] == TOKEN_EVENT && beatMasked[i]) {
                        forced[i] = true
                        anyForced = true
                        beatTokens[i] = TOKEN_EVENT
                        beatMasked[i] = false
                        selBeat[i] = true
                    }
                }
                if (anyForced) {
                    val otherBeats = BooleanArray(CHUNK_SIZE) { i ->
                        selBeat[i] && !forced[i] && beatTokens[i] == TOKEN_EVENT
                    }
                    val conflict = nearEvents(forced, otherBeats, TOLERANCE)
                    for (i in 0 until CHUNK_SIZE) {
                        if (conflict[i]) {
                            beatTokens[i] = TOKEN_NO_EVENT
                            selBeat[i] = false
                        }
                    }
                }

                // Suppress masked neighbours within tolerance of newly committed events
                val newBeatEvents = BooleanArray(CHUNK_SIZE) { i -> selBeat[i] && beatTokens[i] == TOKEN_EVENT }
                val supBeat = nearEvents(newBeatEvents, beatMasked, TOLERANCE)
                for (i in 0 until CHUNK_SIZE) {
                    if (supBeat[i]) {
                        beatTokens[i] = TOKEN_NO_EVENT
                        beatMasked[i] = false
                    }
                }
                val newDbEvents = BooleanArray(CHUNK_SIZE) { i -> selDownbeat[i] && downbeatTokens[i] == TOKEN_EVENT }
                val supDb = nearEvents(newDbEvents, downbeatMasked, TOLERANCE)
                for (i in 0 until CHUNK_SIZE) {
                    if (supDb[i]) {
                        downbeatTokens[i] = TOKEN_NO_EVENT
                        downbeatMasked[i] = false
                    }
                }

                val anyMasked = beatMasked.any { it } || downbeatMasked.any { it }
                val anySelected = selBeat.any { it } || selDownbeat.any { it }
                if (!anyMasked || !anySelected) break
            }
        }

        for (i in 0 until CHUNK_SIZE) {
            if (beatMasked[i]) beatTokens[i] = lastPredBeat[i]
            if (downbeatMasked[i]) downbeatTokens[i] = lastPredDownbeat[i]
        }

        val outDownbeat = BooleanArray(CHUNK_SIZE) { downbeatTokens[it] == TOKEN_EVENT }
        val outBeat = BooleanArray(CHUNK_SIZE) { beatTokens[it] == TOKEN_EVENT || outDownbeat[it] }
        return outBeat to outDownbeat
    }

    private fun aggregatePredictions(
        chunks: List<BooleanArray>,
        starts: List<Int>,
        fullSize: Int,
    ): BooleanArray {
        val hop = CHUNK_SIZE - OVERLAP
        val context = (CHUNK_SIZE - 1) / 2 - (hop - 1) / 2 - BORDER_SIZE
        val result = BooleanArray(fullSize)
        for (i in starts.indices) {
            val start = starts[i]
            val pchunk = chunks[i]
            val begin = if (i == 0) 0 else (i * hop + context).coerceIn(0, fullSize)
            val end = if (i == starts.lastIndex) fullSize else ((i + 1) * hop + context).coerceIn(begin, fullSize)
            val shift = BORDER_SIZE - start
            for (pos in begin until end) {
                val src = pos + shift
                if (src in pchunk.indices) {
                    result[pos] = pchunk[src]
                }
            }
        }
        return result
    }

    companion object {
        private const val TAG = "ClearMusicBeat"
        const val ANALYZER_ID = "md_beat_1"
        const val SAMPLE_RATE = 22_050
        private const val FRAME_MS = 20L
        private const val MEL_BINS = 128
        private const val FEAT_DIM = 512
        private const val CHUNK_SIZE = 1500
        private const val OVERLAP = 500
        private const val BORDER_SIZE = 6
        private const val DISCARD = 100
        private const val DIFFUSION_STEPS = 8
        private const val TOLERANCE = 3

        private const val TOKEN_MASK = 0L
        private const val TOKEN_PAD = 1L
        private const val TOKEN_NO_EVENT = 2L
        private const val TOKEN_EVENT = 3L

        internal fun isLocalMax(arr: FloatArray, idx: Int, radius: Int): Boolean {
            val v = arr[idx]
            val lo = max(0, idx - radius)
            val hi = min(arr.lastIndex, idx + radius)
            for (j in lo..hi) {
                if (arr[j] > v) return false
            }
            return true
        }

        internal fun nearEvents(events: BooleanArray, candidates: BooleanArray, tolerance: Int): BooleanArray {
            val n = events.size
            val out = BooleanArray(n)
            for (i in 0 until n) {
                if (!events[i]) continue
                val lo = max(0, i - tolerance)
                val hi = min(n - 1, i + tolerance)
                for (j in lo..hi) {
                    if (j != i && !events[j] && candidates[j]) {
                        out[j] = true
                    }
                }
            }
            return out
        }

        internal fun selectFrames(logits: FloatArray, masked: BooleanArray, remainingSteps: Int): BooleanArray {
            val n = logits.size
            val posIndices = ArrayList<Int>()
            val negIndices = ArrayList<Int>()
            for (i in 0 until n) {
                if (!masked[i]) continue
                if (logits[i] > 0f) posIndices.add(i) else negIndices.add(i)
            }
            val nPos = posIndices.size
            val nNeg = negIndices.size
            val total = nPos + nNeg
            val out = BooleanArray(n)
            if (total == 0) return out

            val negPosRatio = if (nPos > 0 && nNeg > 0) nNeg.toDouble() / nPos.toDouble() else 1.0
            val budget = ceil(total.toDouble() / remainingSteps.coerceAtLeast(1)).toInt()
            val kPos = min(max(1, (budget / (1.0 + negPosRatio)).roundToInt()), nPos)
            val kNeg = min(max(0, budget - kPos), nNeg)

            if (kPos > 0) {
                posIndices.sortByDescending { abs(logits[it]) }
                for (i in 0 until kPos) out[posIndices[i]] = true
            }
            if (kNeg > 0) {
                negIndices.sortByDescending { abs(logits[it]) }
                for (i in 0 until kNeg) out[negIndices[i]] = true
            }
            return out
        }

        internal fun spareSuppressed(
            selected: BooleanArray,
            predictions: LongArray,
            masked: BooleanArray,
            logits: FloatArray,
            tolerance: Int,
        ): BooleanArray {
            val n = selected.size
            val newEvents = BooleanArray(n) { i -> selected[i] && predictions[i] == TOKEN_EVENT }
            val maskedNotSel = BooleanArray(n) { i -> masked[i] && !selected[i] }
            val suppressed = nearEvents(newEvents, maskedNotSel, tolerance)
            val nSuppressed = suppressed.count { it }
            if (nSuppressed == 0) return selected

            val nearAny = nearEvents(newEvents, masked, tolerance)
            val removable = ArrayList<Int>()
            for (i in 0 until n) {
                if (selected[i] && predictions[i] != TOKEN_EVENT && !nearAny[i]) {
                    removable.add(i)
                }
            }
            val nRemove = min(nSuppressed, removable.size)
            if (nRemove == 0) return selected

            removable.sortBy { abs(logits[it]) }
            val copy = selected.copyOf()
            for (i in 0 until nRemove) {
                copy[removable[i]] = false
            }
            return copy
        }
    }
}
