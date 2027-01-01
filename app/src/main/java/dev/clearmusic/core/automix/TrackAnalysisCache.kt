package dev.clearmusic.core.automix

import android.util.Log
import dev.clearmusic.core.data.AtomicJsonFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Persistent per-track Automix analysis cache stored atomically as JSON files under
 * `filesDir/automix/cache/`. Cache entries self-invalidate when file size, mtime,
 * schema version, or analyzer revision changes.
 */
class TrackAnalysisCache(private val cacheDir: File) {

    fun get(
        trackId: Long,
        fileSizeBytes: Long,
        lastModifiedMs: Long,
        expectedAnalyzerId: String,
        requireVocal: Boolean = false,
    ): TrackAnalysis? {
        val file = fileFor(trackId)
        val raw = AtomicJsonFile.readTextOrNull(file) ?: return null
        val parsed = runCatching { decode(JSONObject(raw)) }.getOrNull() ?: return null
        if (parsed.schemaVersion != TrackAnalysis.CURRENT_SCHEMA_VERSION) return null
        if (parsed.fileSizeBytes != fileSizeBytes || parsed.lastModifiedMs != lastModifiedMs) return null
        if (parsed.analyzerId != expectedAnalyzerId) return null
        if (requireVocal && (parsed.introEnvelope.vocalActivity == null || parsed.outroEnvelope.vocalActivity == null)) {
            return null
        }
        return parsed
    }

    fun put(analysis: TrackAnalysis) {
        val file = fileFor(analysis.trackId)
        runCatching {
            AtomicJsonFile.write(file, encode(analysis).toString())
        }.onFailure { err ->
            Log.w("ClearMusicCache", "Failed to write analysis cache for track ${analysis.trackId}", err)
        }
    }

    fun cacheSizeBytes(): Long {
        if (!cacheDir.exists()) return 0L
        return cacheDir.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L
    }

    fun cachedTrackCount(): Int {
        if (!cacheDir.exists()) return 0
        return cacheDir.listFiles()?.count { it.isFile && it.name.endsWith(".json") } ?: 0
    }

    fun clear() {
        cacheDir.listFiles()?.forEach { f ->
            if (f.isFile) f.delete()
        }
    }

    private fun fileFor(trackId: Long): File = File(cacheDir, "track_$trackId.json")

    companion object {
        internal fun encode(a: TrackAnalysis): JSONObject = JSONObject().apply {
            put("v", a.schemaVersion)
            put("id", a.trackId)
            put("dur", a.durationMs)
            put("sz", a.fileSizeBytes)
            put("mt", a.lastModifiedMs)
            put("an", a.analyzerId)
            put("ig", encodeGrid(a.introGrid))
            put("og", encodeGrid(a.outroGrid))
            put("ie", encodeEnvelope(a.introEnvelope))
            put("oe", encodeEnvelope(a.outroEnvelope))
            a.introKey?.let { put("ik", encodeKey(it)) }
            a.outroKey?.let { put("ok", encodeKey(it)) }
            put("as", a.audibleStartMs)
            put("ae", a.audibleEndMs)
        }

        internal fun decode(o: JSONObject): TrackAnalysis = TrackAnalysis(
            schemaVersion = o.optInt("v", 0),
            trackId = o.getLong("id"),
            durationMs = o.getLong("dur"),
            fileSizeBytes = o.optLong("sz", 0L),
            lastModifiedMs = o.optLong("mt", 0L),
            analyzerId = o.optString("an", ""),
            introGrid = decodeGrid(o.getJSONObject("ig")),
            outroGrid = decodeGrid(o.getJSONObject("og")),
            introEnvelope = decodeEnvelope(o.getJSONObject("ie")),
            outroEnvelope = decodeEnvelope(o.getJSONObject("oe")),
            introKey = o.optJSONObject("ik")?.let { decodeKey(it) },
            outroKey = o.optJSONObject("ok")?.let { decodeKey(it) },
            audibleStartMs = o.optLong("as", 0L),
            audibleEndMs = o.optLong("ae", o.getLong("dur")),
        )

        private fun encodeGrid(g: BeatGrid): JSONObject = JSONObject().apply {
            put("b", longArrayToJson(g.beatTimesMs))
            put("d", longArrayToJson(g.downbeatTimesMs))
            put("bpm", g.bpm.toDouble())
            put("conf", g.bpmConfidence.toDouble())
            put("stab", g.tempoStability.toDouble())
            put("bpb", g.beatsPerBar)
        }

        private fun decodeGrid(o: JSONObject): BeatGrid = BeatGrid(
            beatTimesMs = jsonToLongArray(o.optJSONArray("b")),
            downbeatTimesMs = jsonToLongArray(o.optJSONArray("d")),
            bpm = o.optDouble("bpm", 0.0).toFloat(),
            bpmConfidence = o.optDouble("conf", 0.0).toFloat(),
            tempoStability = o.optDouble("stab", 0.0).toFloat(),
            beatsPerBar = o.optInt("bpb", 4),
        )

        private fun encodeEnvelope(e: WindowEnvelope): JSONObject = JSONObject().apply {
            put("off", e.startOffsetMs)
            put("hop", e.hopMs)
            put("rms", floatArrayToJson(e.rms))
            put("flx", floatArrayToJson(e.spectralFlux))
            e.vocalActivity?.let { put("voc", floatArrayToJson(it)) }
        }

        private fun decodeEnvelope(o: JSONObject): WindowEnvelope = WindowEnvelope(
            startOffsetMs = o.optLong("off", 0L),
            hopMs = o.optInt("hop", 100),
            rms = jsonToFloatArray(o.optJSONArray("rms")),
            spectralFlux = jsonToFloatArray(o.optJSONArray("flx")),
            vocalActivity = o.optJSONArray("voc")?.let { jsonToFloatArray(it) },
        )

        private fun encodeKey(k: MusicalKey): JSONObject = JSONObject().apply {
            put("pc", k.pitchClass)
            put("maj", k.isMajor)
            put("cn", k.camelotNumber)
            put("cl", k.camelotLetter.toString())
            put("conf", k.confidence.toDouble())
        }

        private fun decodeKey(o: JSONObject): MusicalKey = MusicalKey(
            pitchClass = o.optInt("pc", 0),
            isMajor = o.optBoolean("maj", true),
            camelotNumber = o.optInt("cn", 1),
            camelotLetter = o.optString("cl", "A").firstOrNull() ?: 'A',
            confidence = o.optDouble("conf", 0.0).toFloat(),
        )

        private fun longArrayToJson(arr: LongArray): JSONArray = JSONArray().apply {
            for (v in arr) put(v)
        }

        private fun jsonToLongArray(arr: JSONArray?): LongArray {
            if (arr == null) return LongArray(0)
            return LongArray(arr.length()) { arr.optLong(it, 0L) }
        }

        private fun floatArrayToJson(arr: FloatArray): JSONArray = JSONArray().apply {
            for (v in arr) put(kotlin.math.round(v * 10_000.0) / 10_000.0)
        }

        private fun jsonToFloatArray(arr: JSONArray?): FloatArray {
            if (arr == null) return FloatArray(0)
            return FloatArray(arr.length()) { arr.optDouble(it, 0.0).toFloat() }
        }
    }
}
