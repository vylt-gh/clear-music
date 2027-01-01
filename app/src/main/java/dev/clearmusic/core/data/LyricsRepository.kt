package dev.clearmusic.core.data

import android.content.Context
import androidx.core.net.toUri
import dev.clearmusic.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import kotlin.math.abs

/**
 * Resolves lyrics in priority order, favoring word-synced TTML / enhanced LRC:
 * 1. Sidecar `.ttml` / `.lrc` next to the audio file
 * 2. Embedded tags (`EmbeddedLyricsReader` for FLAC Vorbis / Ogg Opus / ID3v2 USLT & SYLT)
 * 3. Disk-cached online response (`cacheDir/lyrics/`, schema v2)
 * 4. Opt-in online cascade when `lrclibEnabled == true`:
 *    - Binimum / lrc.red (Apple Music-style TTML, word- & line-synced)
 *    - Unison / BetterLyrics (`unison.betterlyrics.org`, word- & line-synced TTML/LRC)
 *    - LRCLIB (`/api/get`, then `/api/search`)
 *    - KuGou (`lyrics.kugou.com`, synced LRC)
 *    - NetEase Cloud Music (`music.163.com`, synced LRC)
 *    - lyrics.ovh (plain text last resort)
 */
class LyricsRepository(
    context: Context,
    private val settingsStore: SettingsStore,
) {
    private val appContext = context.applicationContext
    private val cacheDir = File(appContext.cacheDir, "lyrics")

    suspend fun loadLyrics(track: Track, forceOnline: Boolean = false): LyricsDoc? = withContext(Dispatchers.IO) {
        val settings = settingsStore.settings.value
        val sourceOrder = LyricsSource.normalizeOrder(settings.lyricsSourceOrder)
        val orderKey = sourceOrder.joinToString(",") { it.name }
        val cacheFile = cacheFileFor(track)

        val cached = if (!forceOnline) readCachedEntry(cacheFile) else null
        val cacheMatchesOrder = cached != null && cached.orderKey == orderKey &&
            (cached.sourceId.isBlank() || sourceOrder.any { it.name == cached.sourceId })
        val artist = track.primaryArtist.takeIf { it.isNotBlank() && it != "Unknown Artist" }
        val title = track.title.takeIf { it.isNotBlank() }
        val album = track.album.takeIf { it.isNotBlank() && it != "Unknown Album" }.orEmpty()
        val durationSec = (track.durationMs / 1000L).coerceAtLeast(0L)
        val canQueryOnline = settings.lrclibEnabled && artist != null && title != null

        var bestPlain: Pair<OnlineHit, LyricsDoc>? = null
        var hadNetworkError = false
        var queriedOnline = false
        var cacheHitConsidered = false

        fun existingQualityRank(existing: CachedEntry?): Int {
            if (existing == null) return 0
            return when {
                existing.notFound -> 0
                existing.instrumental -> 3
                existing.doc?.synced == true && existing.doc.hasWordSync() -> 3
                existing.doc?.synced == true -> 2
                existing.doc != null -> 1
                else -> 0
            }
        }

        fun writeIfNotDegraded(hit: OnlineHit, doc: LyricsDoc, qualityRank: Int) {
            if (hadNetworkError && qualityRank < 3) return
            val existing = readCachedEntry(cacheFile)
            if (hadNetworkError && existing?.orderKey == orderKey && existingQualityRank(existing) > qualityRank) return
            writeCache(
                cacheFile = cacheFile,
                sourceName = hit.sourceName,
                format = hit.format,
                raw = hit.raw,
                instrumental = doc.instrumental,
                notFound = false,
                orderKey = orderKey,
                sourceId = hit.sourceId,
            )
        }

        for (source in sourceOrder) {
            currentCoroutineContext().ensureActive()
            when (source) {
                LyricsSource.LOCAL -> {
                    for (raw in readSidecarLyricsCandidates(track.filePath)) {
                        LyricsParser.parseAuto(raw, sourceName = "Local")?.let { return@withContext it }
                    }
                }
                LyricsSource.EMBEDDED -> {
                    readEmbeddedLyrics(track)?.let { raw ->
                        LyricsParser.parseAuto(raw, sourceName = "Embedded")?.let { return@withContext it }
                    }
                }
                else -> {
                    if (cacheMatchesOrder) {
                        if (cached.notFound) continue
                        val matchesThisSlot = cached.sourceId == source.name ||
                            (cached.sourceId.isBlank() && !cacheHitConsidered)
                        if (matchesThisSlot) {
                            cacheHitConsidered = true
                            val doc = if (cached.instrumental) {
                                LyricsDoc(instrumental = true, sourceName = cached.sourceName)
                            } else {
                                cached.doc
                            }
                            if (doc != null) return@withContext doc
                        }
                        continue
                    }
                    if (!canQueryOnline) continue
                    queriedOnline = true
                    val res = when (source) {
                        LyricsSource.BINIMUM -> fetchFromBinimum(artist, title, durationSec)
                        LyricsSource.UNISON -> fetchFromUnison(artist, title, durationSec)
                        LyricsSource.LRCLIB -> fetchFromLrclib(artist, title, album, durationSec)
                        LyricsSource.KUGOU -> fetchFromKugou(artist, title, track.durationMs)
                        LyricsSource.NETEASE -> fetchFromNetease(artist, title, track.durationMs)
                        LyricsSource.LYRICS_OVH -> fetchFromLyricsOvh(artist, title)
                        LyricsSource.LOCAL, LyricsSource.EMBEDDED -> continue
                    }
                    if (res.networkError) hadNetworkError = true
                    val (hit, doc) = res.value ?: continue
                    if (doc.instrumental) {
                        writeIfNotDegraded(hit.copy(raw = ""), doc, qualityRank = 3)
                        return@withContext doc
                    }
                    if (doc.synced) {
                        val rank = if (doc.hasWordSync()) 3 else 2
                        writeIfNotDegraded(hit, doc, qualityRank = rank)
                        return@withContext doc
                    }
                    if (bestPlain == null) {
                        bestPlain = hit to doc
                    }
                }
            }
        }

        bestPlain?.let { (hit, doc) ->
            writeIfNotDegraded(hit, doc, qualityRank = 1)
            return@withContext doc
        }

        // Never negative-cache offline/transport errors and never clobber valid cached lyrics
        if (queriedOnline && !hadNetworkError) {
            val existing = readCachedEntry(cacheFile)
            if (existing == null || existing.notFound || (existing.doc == null && !existing.instrumental && existing.orderKey != orderKey)) {
                writeCache(
                    cacheFile = cacheFile,
                    sourceName = "",
                    format = "none",
                    raw = "",
                    instrumental = false,
                    notFound = true,
                    orderKey = orderKey,
                    sourceId = "",
                )
            }
        }
        null
    }

    suspend fun clearCache() = withContext(Dispatchers.IO) {
        cacheDir.listFiles()?.forEach { it.delete() }
    }

    private suspend fun fetchFromBinimum(artist: String, title: String, durationSec: Long): ProviderResult<Pair<OnlineHit, LyricsDoc>> {
        val url = "https://lyrics-api.binimum.org/?artist=${enc(artist)}&title=${enc(title)}"
        val resp = httpGet(url)
        if (resp is HttpResult.NetworkError) return ProviderResult(null, networkError = true)
        val body = (resp as? HttpResult.Ok)?.body ?: return ProviderResult(null)
        val results = runCatching { JSONObject(body).optJSONArray("results") }.getOrNull() ?: return ProviderResult(null)

        val wantTitle = normalizeForMatch(title)
        val wantArtist = normalizeForMatch(artist)

        var bestObj: JSONObject? = null
        var bestScore = Int.MIN_VALUE
        for (i in 0 until results.length()) {
            val item = results.optJSONObject(i) ?: continue
            val tName = normalizeForMatch(item.optString("track_name"))
            val aName = normalizeForMatch(item.optString("artist_name"))
            val dur = item.optInt("duration", -1)
            val lyricsUrl = item.optString("lyricsUrl").trim().takeIf { it.isNotEmpty() && it != "null" } ?: continue
            if (!isSafeHttpsUrl(lyricsUrl)) continue
            val score = matchScore(wantTitle, wantArtist, durationSec, tName, aName, dur.toLong()) ?: continue
            val wordBonus = if (item.optString("timing_type").equals("word", ignoreCase = true)) 30 else 0
            val total = score + wordBonus
            if (total > bestScore) {
                bestScore = total
                bestObj = item
            }
        }

        val chosen = bestObj ?: return ProviderResult(null)
        val lyricsUrl = chosen.optString("lyricsUrl").trim()
        val rawResp = httpGet(lyricsUrl, accept = "application/ttml+xml, text/xml, text/plain, */*")
        if (rawResp is HttpResult.NetworkError) return ProviderResult(null, networkError = true)
        val raw = (rawResp as? HttpResult.Ok)?.body ?: return ProviderResult(null)
        val host = runCatching { URL(lyricsUrl).host.lowercase(Locale.ROOT) }.getOrDefault("")
        val source = if (host == "lrc.red" || host.endsWith(".lrc.red")) "lrc.red" else "Binimum"
        val doc = LyricsParser.parseAuto(raw, sourceName = source) ?: return ProviderResult(null)
        val fmt = if (LyricsParser.looksLikeTtml(raw)) "ttml" else if (doc.synced) "lrc" else "plain"
        return ProviderResult(OnlineHit(sourceId = LyricsSource.BINIMUM.name, sourceName = source, format = fmt, raw = raw) to doc)
    }

    private suspend fun fetchFromUnison(artist: String, title: String, durationSec: Long): ProviderResult<Pair<OnlineHit, LyricsDoc>> {
        var hadErr = false
        // Direct exact lookup first
        val directUrl = buildString {
            append("https://unison.betterlyrics.org/lyrics?song=")
            append(enc(title))
            append("&artist=")
            append(enc(artist))
            if (durationSec > 0L) {
                append("&duration=")
                append(durationSec)
            }
        }
        val directResp = httpGet(directUrl)
        if (directResp is HttpResult.NetworkError) hadErr = true
        if (directResp is HttpResult.Ok) {
            parseUnisonResponse(directResp.body)?.let { return ProviderResult(it) }
        }

        // Fallback search by title + artist
        val searchUrl = "https://unison.betterlyrics.org/lyrics/search?q=${enc("$artist $title")}"
        val searchResp = httpGet(searchUrl)
        if (searchResp is HttpResult.NetworkError) return ProviderResult(null, networkError = true)
        val searchBody = (searchResp as? HttpResult.Ok)?.body ?: return ProviderResult(null, networkError = hadErr)
        val data = runCatching {
            val obj = JSONObject(searchBody)
            if (!obj.optBoolean("success", false)) null else obj.optJSONArray("data")
        }.getOrNull() ?: return ProviderResult(null, networkError = hadErr)

        val wantTitle = normalizeForMatch(title)
        val wantArtist = normalizeForMatch(artist)

        var bestId = -1
        var bestScore = Int.MIN_VALUE
        for (i in 0 until data.length()) {
            val item = data.optJSONObject(i) ?: continue
            val id = item.optInt("id", -1)
            if (id <= 0) continue
            val tName = normalizeForMatch(item.optString("song"))
            val aName = normalizeForMatch(item.optString("artist"))
            val dur = item.optInt("duration", -1)
            val score = matchScore(wantTitle, wantArtist, durationSec, tName, aName, dur.toLong()) ?: continue
            val syncBonus = if (item.optString("syncType").equals("richsync", ignoreCase = true)) 30 else 15
            val total = score + syncBonus
            if (total > bestScore) {
                bestScore = total
                bestId = id
            }
        }
        if (bestId <= 0) return ProviderResult(null, networkError = hadErr)
        val byIdResp = httpGet("https://unison.betterlyrics.org/lyrics/$bestId")
        if (byIdResp is HttpResult.NetworkError) return ProviderResult(null, networkError = true)
        return ProviderResult(parseUnisonResponse((byIdResp as? HttpResult.Ok)?.body), networkError = hadErr)
    }

    private fun parseUnisonResponse(body: String?): Pair<OnlineHit, LyricsDoc>? {
        if (body.isNullOrBlank()) return null
        val data = runCatching {
            val obj = JSONObject(body)
            if (!obj.optBoolean("success", false)) null else obj.optJSONObject("data")
        }.getOrNull() ?: return null
        val raw = data.optString("lyrics").takeIf { it.isNotBlank() && it != "null" } ?: return null
        val doc = LyricsParser.parseAuto(raw, sourceName = "Unison") ?: return null
        val fmt = if (data.optString("format").equals("ttml", ignoreCase = true) || LyricsParser.looksLikeTtml(raw)) {
            "ttml"
        } else if (doc.synced) {
            "lrc"
        } else {
            "plain"
        }
        return OnlineHit(sourceId = LyricsSource.UNISON.name, sourceName = "Unison", format = fmt, raw = raw) to doc
    }

    private suspend fun fetchFromLrclib(
        artist: String,
        title: String,
        album: String,
        durationSec: Long,
    ): ProviderResult<Pair<OnlineHit, LyricsDoc>> {
        var hadErr = false
        val exactUrl = buildString {
            append("https://lrclib.net/api/get?artist_name=")
            append(enc(artist))
            append("&track_name=")
            append(enc(title))
            if (album.isNotBlank()) {
                append("&album_name=")
                append(enc(album))
            }
            if (durationSec > 0L) {
                append("&duration=")
                append(durationSec)
            }
        }
        when (val exactResp = httpGet(exactUrl)) {
            is HttpResult.NetworkError -> hadErr = true
            is HttpResult.Ok -> {
                runCatching { JSONObject(exactResp.body) }.getOrNull()?.let { obj ->
                    parseLrclibObject(obj)?.let { return ProviderResult(it) }
                }
            }
            HttpResult.NotFound -> Unit
        }

        // Fallback search when album tag or duration differs slightly
        val searchUrl = "https://lrclib.net/api/search?track_name=${enc(title)}&artist_name=${enc(artist)}"
        val searchResp = httpGet(searchUrl)
        if (searchResp is HttpResult.NetworkError) return ProviderResult(null, networkError = true)
        val arr = (searchResp as? HttpResult.Ok)?.body?.let { runCatching { JSONArray(it) }.getOrNull() }
            ?: return ProviderResult(null, networkError = hadErr)
        val wantTitle = normalizeForMatch(title)
        val wantArtist = normalizeForMatch(artist)

        var bestObj: JSONObject? = null
        var bestScore = Int.MIN_VALUE
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val tName = normalizeForMatch(item.optString("trackName"))
            val aName = normalizeForMatch(item.optString("artistName"))
            val dur = item.optDouble("duration", -1.0).toLong()
            val score = matchScore(wantTitle, wantArtist, durationSec, tName, aName, dur) ?: continue
            val syncBonus = when {
                item.optBoolean("hasWordSync", false) -> 30
                item.optString("syncedLyrics").let { it.isNotBlank() && it != "null" } -> 15
                else -> 0
            }
            val total = score + syncBonus
            if (total > bestScore) {
                bestScore = total
                bestObj = item
            }
        }
        return ProviderResult(bestObj?.let { parseLrclibObject(it) }, networkError = hadErr)
    }

    private fun parseLrclibObject(json: JSONObject): Pair<OnlineHit, LyricsDoc>? {
        val instrumental = json.optBoolean("instrumental", false)
        if (instrumental) {
            return OnlineHit(sourceId = LyricsSource.LRCLIB.name, sourceName = "LRCLIB", format = "instrumental", raw = "") to
                LyricsDoc(instrumental = true, sourceName = "LRCLIB")
        }
        val synced = json.optString("syncedLyrics", "").takeIf { it != "null" }.orEmpty().trim()
        val plain = json.optString("plainLyrics", "").takeIf { it != "null" }.orEmpty().trim()
        return when {
            synced.isNotEmpty() -> {
                LyricsParser.parseLrc(synced, sourceName = "LRCLIB")?.let {
                    OnlineHit(LyricsSource.LRCLIB.name, "LRCLIB", "lrc", synced) to it
                }
            }
            plain.isNotEmpty() -> {
                LyricsParser.parsePlain(plain, sourceName = "LRCLIB")?.let {
                    OnlineHit(LyricsSource.LRCLIB.name, "LRCLIB", "plain", plain) to it
                }
            }
            else -> null
        }
    }

    private suspend fun fetchFromKugou(artist: String, title: String, durationMs: Long): ProviderResult<Pair<OnlineHit, LyricsDoc>> {
        val searchUrl = "https://lyrics.kugou.com/search?ver=1&man=yes&client=pc&keyword=${enc("$artist $title")}&duration=$durationMs"
        val searchResp = httpGet(searchUrl)
        if (searchResp is HttpResult.NetworkError) return ProviderResult(null, networkError = true)
        val candidates = (searchResp as? HttpResult.Ok)?.body
            ?.let { runCatching { JSONObject(it).optJSONArray("candidates") }.getOrNull() }
            ?: return ProviderResult(null)

        val wantTitle = normalizeForMatch(title)
        val wantArtist = normalizeForMatch(artist)
        val wantSec = (durationMs / 1000L).coerceAtLeast(0L)

        var chosen: JSONObject? = null
        var bestScore = Int.MIN_VALUE
        for (i in 0 until candidates.length()) {
            val c = candidates.optJSONObject(i) ?: continue
            val tName = normalizeForMatch(c.optString("song"))
            val aName = normalizeForMatch(c.optString("singer"))
            val durSec = (c.optLong("duration", -1L) / 1000L)
            val score = matchScore(wantTitle, wantArtist, wantSec, tName, aName, durSec) ?: continue
            if (score > bestScore) {
                bestScore = score
                chosen = c
            }
        }
        val item = chosen ?: return ProviderResult(null)
        val id = item.optString("id").takeIf { it.isNotBlank() && it != "null" } ?: return ProviderResult(null)
        val accesskey = item.optString("accesskey").takeIf { it.isNotBlank() && it != "null" } ?: return ProviderResult(null)

        val dlUrl = "https://lyrics.kugou.com/download?ver=1&client=pc&id=${enc(id)}&accesskey=${enc(accesskey)}&fmt=lrc&charset=utf8"
        val dlResp = httpGet(dlUrl)
        if (dlResp is HttpResult.NetworkError) return ProviderResult(null, networkError = true)
        val contentB64 = (dlResp as? HttpResult.Ok)?.body
            ?.let { runCatching { JSONObject(it).optString("content") }.getOrNull() }
            ?.takeIf { it.isNotBlank() && it != "null" }
            ?: return ProviderResult(null)
        val decoded = runCatching {
            String(Base64.getDecoder().decode(contentB64.replace("\n", "").replace("\r", "")), Charsets.UTF_8)
        }.getOrNull() ?: return ProviderResult(null)
        val doc = LyricsParser.parseLrc(decoded, sourceName = "KuGou") ?: return ProviderResult(null)
        return ProviderResult(OnlineHit(LyricsSource.KUGOU.name, "KuGou", "lrc", decoded) to doc)
    }

    private suspend fun fetchFromNetease(artist: String, title: String, durationMs: Long): ProviderResult<Pair<OnlineHit, LyricsDoc>> {
        val searchUrl = "https://music.163.com/api/search/get?s=${enc("$artist $title")}&type=1&limit=5"
        val searchResp = httpGet(searchUrl)
        if (searchResp is HttpResult.NetworkError) return ProviderResult(null, networkError = true)
        val songs = (searchResp as? HttpResult.Ok)?.body
            ?.let { runCatching { JSONObject(it).optJSONObject("result")?.optJSONArray("songs") }.getOrNull() }
            ?: return ProviderResult(null)

        val wantTitle = normalizeForMatch(title)
        val wantArtist = normalizeForMatch(artist)
        val wantSec = (durationMs / 1000L).coerceAtLeast(0L)

        var chosenId = -1L
        var bestScore = Int.MIN_VALUE
        for (i in 0 until songs.length()) {
            val s = songs.optJSONObject(i) ?: continue
            val tName = normalizeForMatch(s.optString("name"))
            val artistsArr = s.optJSONArray("artists")
            val aName = normalizeForMatch(artistsArr?.optJSONObject(0)?.optString("name").orEmpty())
            val durSec = s.optLong("duration", -1L) / 1000L
            val score = matchScore(wantTitle, wantArtist, wantSec, tName, aName, durSec) ?: continue
            if (score > bestScore) {
                bestScore = score
                chosenId = s.optLong("id", -1L)
            }
        }
        if (chosenId <= 0L) return ProviderResult(null)

        val lyricUrl = "https://music.163.com/api/song/lyric?id=$chosenId&lv=1&kv=1&tv=-1"
        val lrcResp = httpGet(lyricUrl)
        if (lrcResp is HttpResult.NetworkError) return ProviderResult(null, networkError = true)
        val lrcText = (lrcResp as? HttpResult.Ok)?.body
            ?.let { runCatching { JSONObject(it).optJSONObject("lrc")?.optString("lyric") }.getOrNull() }
            ?.takeIf { it.isNotBlank() && it != "null" }
            ?: return ProviderResult(null)
        val doc = LyricsParser.parseLrc(lrcText, sourceName = "NetEase") ?: return ProviderResult(null)
        return ProviderResult(OnlineHit(LyricsSource.NETEASE.name, "NetEase", "lrc", lrcText) to doc)
    }

    private suspend fun fetchFromLyricsOvh(artist: String, title: String): ProviderResult<Pair<OnlineHit, LyricsDoc>> {
        val url = "https://api.lyrics.ovh/v1/${encPath(artist)}/${encPath(title)}"
        val resp = httpGet(url)
        if (resp is HttpResult.NetworkError) return ProviderResult(null, networkError = true)
        val plain = (resp as? HttpResult.Ok)?.body
            ?.let { runCatching { JSONObject(it).optString("lyrics") }.getOrNull() }
            ?.takeIf { it.isNotBlank() && it != "null" }
            ?: return ProviderResult(null)
        val doc = LyricsParser.parsePlain(plain, sourceName = "lyrics.ovh") ?: return ProviderResult(null)
        return ProviderResult(OnlineHit(LyricsSource.LYRICS_OVH.name, "lyrics.ovh", "plain", plain) to doc)
    }

    private fun matchScore(
        wantTitle: String,
        wantArtist: String,
        wantSec: Long,
        gotTitle: String,
        gotArtist: String,
        gotSec: Long,
    ): Int? {
        if (wantTitle.isEmpty() || wantArtist.isEmpty() || gotTitle.isEmpty() || gotArtist.isEmpty()) return null
        val titleExact = gotTitle == wantTitle
        val titleLoose = !titleExact && minOf(wantTitle.length, gotTitle.length) >= 4 &&
            (gotTitle.contains(wantTitle) || wantTitle.contains(gotTitle))
        if (!titleExact && !titleLoose) return null

        val artistMatch = gotArtist == wantArtist ||
            gotArtist.contains(wantArtist) ||
            wantArtist.contains(gotArtist)
        if (!artistMatch) return null

        if (gotSec > 0L && wantSec > 0L) {
            val diff = abs(gotSec - wantSec)
            if (diff > 10L) return null
            var score = (if (titleExact) 100 else 50) + (if (gotArtist == wantArtist) 40 else 20)
            score -= (diff * 4).toInt()
            return score
        }
        return (if (titleExact) 100 else 50) + (if (gotArtist == wantArtist) 40 else 20)
    }

    private fun normalizeForMatch(raw: String): String =
        raw.lowercase(Locale.ROOT)
            .replace(NOISE_PAREN_REGEX, "")
            .replace(NON_WORD_REGEX, " ")
            .trim()

    private fun LyricsDoc.hasWordSync(): Boolean =
        lines.any { it.words.isNotEmpty() }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun encPath(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun isSafeHttpsUrl(raw: String): Boolean =
        runCatching { URL(raw).protocol.equals("https", ignoreCase = true) }.getOrDefault(false)

    private sealed interface HttpResult {
        data class Ok(val body: String) : HttpResult
        data object NotFound : HttpResult
        data object NetworkError : HttpResult
    }

    private data class ProviderResult<T>(
        val value: T?,
        val networkError: Boolean = false,
    )

    private suspend fun httpGet(
        urlStr: String,
        accept: String = "application/json, text/plain, */*",
    ): HttpResult {
        currentCoroutineContext().ensureActive()
        val connRef = java.util.concurrent.atomic.AtomicReference<HttpURLConnection?>(null)
        val job = currentCoroutineContext()[kotlinx.coroutines.Job]
        val cancelHandle = job?.invokeOnCompletion { cause ->
            if (cause != null) {
                val active = connRef.getAndSet(null)
                if (active != null) {
                    Thread({ runCatching { active.disconnect() } }, "ClearMusic-HttpCancel").apply {
                        isDaemon = true
                        start()
                    }
                }
            }
        }
        return try {
            val conn = (URL(urlStr).openConnection() as? HttpURLConnection) ?: return HttpResult.NotFound
            connRef.set(conn)
            currentCoroutineContext().ensureActive()
            conn.requestMethod = "GET"
            conn.instanceFollowRedirects = true
            conn.connectTimeout = 5_000
            conn.readTimeout = 6_000
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Accept", accept)
            val code = conn.responseCode
            currentCoroutineContext().ensureActive()
            when (code) {
                204, 404, 400, 422 -> HttpResult.NotFound
                in 200..299 -> {
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8 * 1024)
                    var total = 0
                    conn.inputStream.use { stream ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = stream.read(buf)
                            if (read < 0) break
                            total += read
                            if (total > MAX_RESPONSE_BYTES) return HttpResult.NotFound
                            out.write(buf, 0, read)
                        }
                    }
                    HttpResult.Ok(String(out.toByteArray(), Charsets.UTF_8))
                }
                else -> HttpResult.NetworkError
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            HttpResult.NetworkError
        } finally {
            cancelHandle?.dispose()
            connRef.getAndSet(null)?.disconnect()
        }
    }

    private fun readSidecarLyricsCandidates(filePath: String): List<String> {
        if (filePath.isBlank()) return emptyList()
        val dot = filePath.lastIndexOf('.')
        val slash = filePath.lastIndexOf('/')
        val base = if (dot > slash && dot > 0) filePath.substring(0, dot) else filePath
        val candidates = listOf(File("$base.ttml"), File("$base.lrc"), File("$base.LRC"))
        val out = ArrayList<String>(candidates.size)
        for (file in candidates) {
            if (file.exists() && file.canRead() && file.length() in 1..512_000) {
                runCatching { file.readText(Charsets.UTF_8) }.getOrNull()?.let { out.add(it) }
            }
        }
        return out
    }

    private fun readEmbeddedLyrics(track: Track): String? {
        if (track.contentUri.isNotBlank()) {
            runCatching {
                appContext.contentResolver.openInputStream(track.contentUri.toUri())?.use { stream ->
                    EmbeddedLyricsReader.extract(stream)
                }
            }.getOrNull()?.let { return it }
        }
        if (track.filePath.isNotBlank()) {
            val f = File(track.filePath)
            if (f.exists() && f.canRead()) {
                runCatching {
                    f.inputStream().use { EmbeddedLyricsReader.extract(it) }
                }.getOrNull()?.let { return it }
            }
        }
        return null
    }

    private data class OnlineHit(
        val sourceId: String,
        val sourceName: String,
        val format: String,
        val raw: String,
    )

    private data class CachedEntry(
        val doc: LyricsDoc? = null,
        val sourceName: String = "",
        val sourceId: String = "",
        val instrumental: Boolean = false,
        val notFound: Boolean = false,
        val orderKey: String = "",
    )

    private fun readCachedEntry(file: File): CachedEntry? {
        val rawJson = AtomicJsonFile.readTextOrNull(file) ?: return null
        val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        // Ignore older v1 LRCLIB-only negative cache entries so new providers get queried
        if (obj.optInt("v", 1) < CACHE_SCHEMA_VERSION) {
            if (obj.optBoolean("notFound", false)) return null
            val synced = obj.optString("syncedLyrics", "").takeIf { it != "null" }.orEmpty().trim()
            val plain = obj.optString("plainLyrics", "").takeIf { it != "null" }.orEmpty().trim()
            if (synced.isEmpty() && plain.isEmpty()) return null
            val doc = if (synced.isNotEmpty()) {
                LyricsParser.parseLrc(synced, sourceName = "LRCLIB")
            } else {
                LyricsParser.parsePlain(plain, sourceName = "LRCLIB")
            }
            return doc?.let {
                CachedEntry(doc = it, sourceName = "LRCLIB", sourceId = LyricsSource.LRCLIB.name, orderKey = DEFAULT_ORDER_KEY)
            }
        }
        val source = obj.optString("sourceName", "")
        val sourceId = obj.optString("sourceId", "")
        val orderKey = obj.optString("orderKey", DEFAULT_ORDER_KEY)
        if (obj.optBoolean("notFound", false)) {
            val savedAt = obj.optLong("savedAt", 0L)
            if (System.currentTimeMillis() - savedAt > NEGATIVE_CACHE_TTL_MS) return null
            return CachedEntry(notFound = true, orderKey = orderKey)
        }
        if (obj.optBoolean("instrumental", false)) {
            return CachedEntry(instrumental = true, sourceName = source, sourceId = sourceId, orderKey = orderKey)
        }
        val format = obj.optString("format", "")
        val raw = obj.optString("raw", "")
        if (raw.isBlank()) return null
        val doc = when (format) {
            "ttml" -> LyricsParser.parseTtml(raw, sourceName = source)
            "lrc" -> LyricsParser.parseLrc(raw, sourceName = source)
            "plain" -> LyricsParser.parsePlain(raw, sourceName = source)
            else -> LyricsParser.parseAuto(raw, sourceName = source)
        }
        return doc?.let { CachedEntry(doc = it, sourceName = source, sourceId = sourceId, orderKey = orderKey) }
    }

    private fun writeCache(
        cacheFile: File,
        sourceName: String,
        format: String,
        raw: String,
        instrumental: Boolean,
        notFound: Boolean,
        orderKey: String,
        sourceId: String,
    ) {
        val cachedObj = JSONObject()
            .put("v", CACHE_SCHEMA_VERSION)
            .put("sourceName", sourceName)
            .put("sourceId", sourceId)
            .put("format", format)
            .put("raw", raw)
            .put("instrumental", instrumental)
            .put("notFound", notFound)
            .put("orderKey", orderKey)
            .put("savedAt", System.currentTimeMillis())
        runCatching { AtomicJsonFile.write(cacheFile, cachedObj.toString()) }
    }

    private fun cacheFileFor(track: Track): File {
        val rawKey = "${track.artist}|${track.title}|${track.album}|${track.durationMs / 1000L}".lowercase(Locale.ROOT)
        val digest = MessageDigest.getInstance("SHA-256").digest(rawKey.toByteArray(Charsets.UTF_8))
        val hex = digest.take(16).joinToString("") { String.format(Locale.ROOT, "%02x", it) }
        return File(cacheDir, "$hex.json")
    }

    companion object {
        private const val CACHE_SCHEMA_VERSION = 2
        private val DEFAULT_ORDER_KEY = LyricsSource.DEFAULT_ORDER.joinToString(",") { it.name }
        private const val NEGATIVE_CACHE_TTL_MS = 2L * 24L * 60L * 60L * 1000L
        private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024
        private val NOISE_PAREN_REGEX = Regex("[\\(\\[][^)\\]]*\\b(feat(uring)?|ft|with|explicit|clean|remaster(ed)?|bonus)\\b[^)\\]]*[\\)\\]]")
        private val NON_WORD_REGEX = Regex("[^a-z0-9\\p{L}]+")
        private const val USER_AGENT = "ClearMusic/${BuildConfig.VERSION_NAME} (https://github.com/clear-music)"
    }
}
