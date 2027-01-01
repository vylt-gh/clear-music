package dev.clearmusic.core.automix

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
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
        subtitle = "20M fine-tuned single-pass model · 82.6 MB",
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
    MD_BEAT_THIS_GPU(
        title = "md_beat_this GPU (FP32 Vulkan)",
        subtitle = "Full-precision Adreno/Vulkan model · fastest & best · 82.6 MB",
        files = listOf(
            ModelFileSpec(
                fileName = "md_beat_mel.onnx",
                url = "https://huggingface.co/Dvaro/autochart-audio/resolve/main/md-beat-1/md_beat_mel.onnx",
                sizeBytes = 4_469_117L,
                sha256 = "9803c2fe5f7af20abe118bc1971316661dde6b0b1151be54ca5ca7755c958b77",
            ),
            ModelFileSpec(
                fileName = "md_beat_frontend.onnx",
                url = "https://huggingface.co/Dvaro/autochart-audio/resolve/main/md-beat-1/md_beat_frontend.onnx",
                sizeBytes = 5_617_552L,
                sha256 = "e57ac78a0f72230184647ae21a58d60a5640223ca22cc038c65c42a7c16a716d",
            ),
            ModelFileSpec(
                fileName = "md_beat_core.onnx",
                url = "https://huggingface.co/Dvaro/autochart-audio/resolve/main/md-beat-1/md_beat_core.onnx",
                sizeBytes = 76_521_828L,
                sha256 = "40a11f685017d785ea875b91a035d8b8de637f17a764cf09d20187c3b5d245ae",
            ),
        ),
    ),
    MD_BEAT_THIS(
        title = "md_beat_this (ISMIR 2026)",
        subtitle = "Compact quantized beat & downbeat tracker · 26.8 MB",
        files = listOf(
            ModelFileSpec(
                fileName = "md_beat_mel.onnx",
                url = "https://huggingface.co/Dvaro/autochart-audio/resolve/main/md-beat-1/md_beat_mel.onnx",
                sizeBytes = 4_469_117L,
                sha256 = "9803c2fe5f7af20abe118bc1971316661dde6b0b1151be54ca5ca7755c958b77",
            ),
            ModelFileSpec(
                fileName = "md_beat_frontend_cpu.onnx",
                url = "https://huggingface.co/Dvaro/autochart-audio/resolve/main/md-beat-1/md_beat_frontend_cpu.onnx",
                sizeBytes = 2_616_379L,
                sha256 = "b529504ed42fb240160746a09f5af9a827b123696e449b6456b2e53a5b94aea9",
            ),
            ModelFileSpec(
                fileName = "md_beat_core_cpu.onnx",
                url = "https://huggingface.co/Dvaro/autochart-audio/resolve/main/md-beat-1/md_beat_core_cpu.onnx",
                sizeBytes = 19_747_164L,
                sha256 = "b688c1bb344cc117a15880ffd2bf4fc769752851e28f9ad83a470ce253519464",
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
    private val lock = Any()

    private val _states = MutableStateFlow(computeInitialStates())
    val states: StateFlow<Map<ModelPackId, PackDownloadState>> = _states.asStateFlow()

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
            val job = scope.launch {
                try {
                    downloadPackInternal(pack)
                    setState(pack, PackDownloadState.Installed)
                } catch (ce: CancellationException) {
                    setState(pack, if (isInstalled(pack)) PackDownloadState.Installed else PackDownloadState.NotInstalled)
                    throw ce
                } catch (e: Exception) {
                    setState(pack, PackDownloadState.Error(e.localizedMessage ?: "Download failed"))
                } finally {
                    synchronized(lock) { activeJobs.remove(pack) }
                }
            }
            activeJobs[pack] = job
        }
    }

    fun downloadAllMissing() {
        val recommended = listOf(ModelPackId.BEAT_THIS_SMALL, ModelPackId.VOCAL_GUARD_UMX)
        for (pack in recommended) {
            if (!isInstalled(pack)) downloadPack(pack)
        }
    }

    fun cancelDownload(pack: ModelPackId) {
        synchronized(lock) {
            activeJobs.remove(pack)?.cancel()
        }
    }

    fun deletePack(pack: ModelPackId) {
        cancelDownload(pack)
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
    }

    private suspend fun downloadPackInternal(pack: ModelPackId) = withContext(Dispatchers.IO) {
        modelsDir.mkdirs()
        val total = pack.totalSizeBytes.coerceAtLeast(1L)
        var completedBytes = 0L

        for (spec in pack.files) {
            val target = fileFor(spec.fileName)
            if (target.exists() && target.length() == spec.sizeBytes && verifySha256(target, spec.sha256)) {
                completedBytes += spec.sizeBytes
                setState(pack, PackDownloadState.Downloading(completedBytes.toFloat() / total, completedBytes, total))
                continue
            }

            val part = fileFor("${spec.fileName}.part")
            part.delete()
            var conn: HttpURLConnection? = null
            try {
                conn = openFollowingRedirects(spec.url)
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
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            digest.update(buf, 0, n)
                            fileRead += n
                            val now = System.currentTimeMillis()
                            if (now - lastReportMs >= 120L) {
                                lastReportMs = now
                                val done = (completedBytes + fileRead).coerceAtMost(total)
                                setState(pack, PackDownloadState.Downloading(done.toFloat() / total, done, total))
                            }
                        }
                        out.fd.sync()
                    }
                }
                val actualHash = digest.digest().joinToString("") { String.format(Locale.ROOT, "%02x", it) }
                if (!actualHash.equals(spec.sha256, ignoreCase = true)) {
                    part.delete()
                    throw IllegalStateException("Checksum mismatch for ${spec.fileName}")
                }
                if (target.exists()) target.delete()
                if (!part.renameTo(target)) {
                    part.copyTo(target, overwrite = true)
                    part.delete()
                }
                completedBytes += spec.sizeBytes
                setState(pack, PackDownloadState.Downloading((completedBytes.toFloat() / total).coerceIn(0f, 1f), completedBytes, total))
            } finally {
                conn?.disconnect()
            }
        }
    }

    private fun openFollowingRedirects(startUrl: String): HttpURLConnection {
        var current = startUrl
        repeat(6) {
            val conn = URL(current).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 12_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("User-Agent", "ClearMusic-Automix/1.0")
            val code = conn.responseCode
            if (code in 301..308) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IllegalStateException("Redirect missing Location header")
                current = URL(URL(current), loc).toString()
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
