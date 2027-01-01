package dev.clearmusic.core.automix

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class ModelFileSpec(
    val fileName: String,
    val url: String,
    val sizeBytes: Long,
    val sha256: String,
)

enum class ModelPackId(
    val title: String,
    val subtitle: String,
    val files: List<ModelFileSpec>,
) {
    BEAT_THIS_SMALL(
        title = "beat_this Small (Ultra-Fast)",
        subtitle = "2.1M single-pass tracker · fastest scan · 15.0 MB",
        files = listOf(
            ModelFileSpec(
                fileName = "logmel.onnx",
                url = "https://huggingface.co/nilsbc/beat-this-onnx/resolve/main/logmel.onnx",
                sizeBytes = 4_468_830L,
                sha256 = "f5afa499f5a42b05ea89a214561170cd4b76f92d67d3227f7c9833e8d79bbb43",
            ),
            ModelFileSpec(
                fileName = "beat_this_small0.onnx",
                url = "https://huggingface.co/nilsbc/beat-this-onnx/resolve/main/beat_this_small0.onnx",
                sizeBytes = 10_555_642L,
                sha256 = "53fda6e96afae7f44d898fa5f020272eda967a92839306bf7a3d0898fb8a0d9a",
            ),
        ),
    ),
    BEAT_THIS_FAST(
        title = "beat_this Fast (WebGPU · FP32)",
        subtitle = "20M fine-tuned single-pass model · 86.6 MB",
        files = listOf(
            ModelFileSpec(
                fileName = "beat_this_mel_fp32.onnx",
                url = "https://huggingface.co/Dvaro/autochart-audio/resolve/main/beat-this-ft4-1/beat_this_mel_fp32.onnx",
                sizeBytes = 4_469_612L,
                sha256 = "c2cb6c713cca6a940f472fde3acc03ea7dbcf23ca404871d2cb664d9554f21ba",
            ),
            ModelFileSpec(
                fileName = "beat_this_core_fp32.onnx",
                url = "https://huggingface.co/Dvaro/autochart-audio/resolve/main/beat-this-ft4-1/beat_this_core_fp32.onnx",
                sizeBytes = 82_099_071L,
                sha256 = "d9c1f2d072aedf751b526df9ac807377a399b2e0e4ecbf82c766534371f3bbc8",
            ),
        ),
    ),
    VOCAL_GUARD_UMX(
        title = "Open-Unmix HQ Vocal Guard",
        subtitle = "Prevents overlapping lead vocals during transitions · 9.1 MB",
        files = listOf(
            ModelFileSpec(
                fileName = "model_vocals_umxhq_int8.onnx",
                url = "https://github.com/TeamBitChord/BitChord/releases/download/v1.12/model_vocals_umxhq_int8.onnx",
                sizeBytes = 9_054_206L,
                sha256 = "a2be987b55a29bc149d3a6ae99b08175d81f85ee292a8ea21f96c3a473bc94cb",
            ),
        ),
    );

    val totalSizeBytes: Long get() = files.sumOf { it.sizeBytes }
}

sealed interface PackDownloadState {
    data object NotInstalled : PackDownloadState
    data class Downloading(val progress: Float, val bytesDone: Long, val bytesTotal: Long) : PackDownloadState
    data object Installed : PackDownloadState
    data class Error(val message: String) : PackDownloadState
}

/**
 * Manages on-demand downloading, SHA-256 verification, and deletion of Automix ONNX models
 * under `filesDir/automix/models/`.
 */
class AutomixModelManager(context: Context) {

    private val modelsDir = File(context.applicationContext.filesDir, "automix/models")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = HashMap<ModelPackId, Job>()
    private val activeConnections = ConcurrentHashMap<Job, HttpURLConnection>()
    private val lock = Any()

    private val _states = MutableStateFlow(computeInitialStates())
    val states: StateFlow<Map<ModelPackId, PackDownloadState>> = _states.asStateFlow()

    init {
        scope.launch { cleanupObsoleteModels() }
    }

    private fun cleanupObsoleteModels() {
        val activeFiles = ModelPackId.entries.flatMapTo(HashSet()) { p -> p.files.map { it.fileName } }
        val activePartFiles = activeFiles.mapTo(HashSet()) { "$it.part" }
        val entries = modelsDir.listFiles() ?: return
        for (f in entries) {
            if (f.isFile && f.name !in activeFiles && f.name !in activePartFiles) {
                f.delete()
            }
        }
    }

    fun isInstalled(pack: ModelPackId): Boolean =
        pack.files.all { spec ->
            val f = fileFor(spec.fileName)
            f.exists() && f.length() == spec.sizeBytes
        }

    fun fileFor(fileName: String): File = File(modelsDir, fileName)

    fun refreshStates() {
        synchronized(lock) {
            val cur = _states.value.toMutableMap()
            for (pack in ModelPackId.entries) {
                if (activeJobs[pack]?.isActive != true) {
                    cur[pack] = if (isInstalled(pack)) PackDownloadState.Installed else PackDownloadState.NotInstalled
                }
            }
            _states.value = cur
        }
    }

    fun downloadPack(pack: ModelPackId) {
        synchronized(lock) {
            if (activeJobs[pack]?.isActive == true) return
            if (isInstalled(pack)) {
                setState(pack, PackDownloadState.Installed)
                return
            }
            setState(pack, PackDownloadState.Downloading(0f, 0L, pack.totalSizeBytes))
            lateinit var job: Job
            job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    downloadPackInternal(pack, job)
                    synchronized(lock) {
                        if (activeJobs[pack] === job) setState(pack, PackDownloadState.Installed)
                    }
                } catch (ce: CancellationException) {
                    synchronized(lock) {
                        if (activeJobs[pack] === job) {
                            setState(pack, if (isInstalled(pack)) PackDownloadState.Installed else PackDownloadState.NotInstalled)
                        }
                    }
                    throw ce
                } catch (e: Exception) {
                    synchronized(lock) {
                        if (activeJobs[pack] === job) {
                            setState(pack, PackDownloadState.Error(e.localizedMessage ?: "Download failed"))
                        }
                    }
                } finally {
                    synchronized(lock) {
                        if (activeJobs[pack] === job) activeJobs.remove(pack)
                    }
                }
            }
            activeJobs[pack] = job
            job.start()
        }
    }

    fun downloadAllMissing() {
        val recommended = listOf(ModelPackId.BEAT_THIS_SMALL, ModelPackId.VOCAL_GUARD_UMX)
        for (pack in recommended) {
            if (!isInstalled(pack)) downloadPack(pack)
        }
    }

    fun cancelDownload(pack: ModelPackId) {
        val job = synchronized(lock) {
            val removed = activeJobs.remove(pack)
            if (activeJobs[pack] == null) {
                setState(pack, if (isInstalled(pack)) PackDownloadState.Installed else PackDownloadState.NotInstalled)
            }
            removed
        }
        job?.cancel()
        if (job != null) {
            activeConnections.remove(job)?.let { conn ->
                scope.launch { runCatching { conn.disconnect() } }
            }
        }
    }

    fun deletePack(pack: ModelPackId) {
        val job = synchronized(lock) {
            val removed = activeJobs.remove(pack)
            val retainedByOthers = ModelPackId.entries
                .filter { it != pack && isInstalled(it) }
                .flatMapTo(HashSet()) { other -> other.files.map { it.fileName } }
            for (spec in pack.files) {
                if (spec.fileName !in retainedByOthers) {
                    fileFor(spec.fileName).delete()
                    fileFor("${spec.fileName}.part").delete()
                }
            }
            setState(pack, PackDownloadState.NotInstalled)
            removed
        }
        job?.cancel()
        if (job != null) {
            activeConnections.remove(job)?.let { conn ->
                scope.launch { runCatching { conn.disconnect() } }
            }
        }
    }

    private fun setStateIfOwned(pack: ModelPackId, job: Job, state: PackDownloadState) {
        synchronized(lock) {
            if (activeJobs[pack] === job) {
                setState(pack, state)
            }
        }
    }

    private suspend fun downloadPackInternal(pack: ModelPackId, job: Job) = withContext(Dispatchers.IO) {
        modelsDir.mkdirs()
        val total = pack.totalSizeBytes.coerceAtLeast(1L)
        var completedBytes = 0L

        for (spec in pack.files) {
            val target = fileFor(spec.fileName)
            if (target.exists() && target.length() == spec.sizeBytes && verifySha256(target, spec.sha256)) {
                completedBytes += spec.sizeBytes
                setStateIfOwned(pack, job, PackDownloadState.Downloading(completedBytes.toFloat() / total, completedBytes, total))
                continue
            }

            val part = fileFor("${spec.fileName}.part")
            part.delete()
            var conn: HttpURLConnection? = null
            try {
                currentCoroutineContext().ensureActive()
                conn = openFollowingRedirects(spec.url) { hopConn ->
                    activeConnections[job] = hopConn
                }
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw IllegalStateException("HTTP $code downloading ${spec.fileName}")
                }
                val digest = MessageDigest.getInstance("SHA-256")
                val buf = ByteArray(32 * 1024)
                var fileRead = 0L
                var lastReportMs = 0L
                conn.inputStream.use { input ->
                    FileOutputStream(part).use { out ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            digest.update(buf, 0, n)
                            fileRead += n
                            val now = System.currentTimeMillis()
                            if (now - lastReportMs >= 120L) {
                                lastReportMs = now
                                val done = (completedBytes + fileRead).coerceAtMost(total)
                                setStateIfOwned(pack, job, PackDownloadState.Downloading(done.toFloat() / total, done, total))
                            }
                        }
                        out.fd.sync()
                    }
                }
                currentCoroutineContext().ensureActive()
                val actualHash = digest.digest().joinToString("") { String.format(Locale.ROOT, "%02x", it) }
                if (!actualHash.equals(spec.sha256, ignoreCase = true)) {
                    synchronized(lock) { if (activeJobs[pack] === job) part.delete() }
                    throw IllegalStateException("Checksum mismatch for ${spec.fileName}")
                }
                synchronized(lock) {
                    if (activeJobs[pack] !== job) {
                        throw CancellationException("Download superseded or deleted")
                    }
                    if (target.exists()) target.delete()
                    if (!part.renameTo(target)) {
                        part.copyTo(target, overwrite = true)
                        part.delete()
                    }
                }
                completedBytes += spec.sizeBytes
                setStateIfOwned(pack, job, PackDownloadState.Downloading((completedBytes.toFloat() / total).coerceIn(0f, 1f), completedBytes, total))
            } catch (e: Exception) {
                synchronized(lock) { if (activeJobs[pack] === job) part.delete() }
                throw e
            } finally {
                if (conn != null) activeConnections.remove(job, conn)
                else activeConnections.remove(job)
                conn?.disconnect()
            }
        }
    }

    private suspend fun openFollowingRedirects(
        startUrl: String,
        onConnect: (HttpURLConnection) -> Unit,
    ): HttpURLConnection {
        var current = startUrl
        repeat(6) {
            currentCoroutineContext().ensureActive()
            val conn = URL(current).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 12_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("User-Agent", "ClearMusic-Automix/1.0")
            onConnect(conn)
            if (!currentCoroutineContext().isActive) {
                runCatching { conn.disconnect() }
                throw CancellationException("Download cancelled before connect")
            }
            val code = try {
                conn.responseCode
            } catch (t: Throwable) {
                runCatching { conn.disconnect() }
                throw t
            }
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IllegalStateException("Redirect missing Location header")
                val nextUrl = URL(URL(current), loc)
                if (!nextUrl.protocol.equals("https", ignoreCase = true)) {
                    throw IllegalStateException("Refusing non-HTTPS redirect")
                }
                current = nextUrl.toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Too many redirects")
    }

    private fun verifySha256(file: File, expected: String): Boolean {
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(32 * 1024)
            file.inputStream().use { s ->
                while (true) {
                    val n = s.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
            val hex = digest.digest().joinToString("") { String.format(Locale.ROOT, "%02x", it) }
            hex.equals(expected, ignoreCase = true)
        }.getOrDefault(false)
    }

    private fun setState(pack: ModelPackId, state: PackDownloadState) {
        synchronized(lock) {
            val next = _states.value.toMutableMap()
            next[pack] = state
            _states.value = next
        }
    }

    private fun computeInitialStates(): Map<ModelPackId, PackDownloadState> =
        ModelPackId.entries.associateWith { pack ->
            if (isInstalled(pack)) PackDownloadState.Installed else PackDownloadState.NotInstalled
        }
}
