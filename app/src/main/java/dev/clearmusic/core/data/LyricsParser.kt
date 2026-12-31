package dev.clearmusic.core.data

import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.StringReader
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.roundToLong

data class LyricWord(
    val startMs: Long,
    val endMs: Long,
    val charStart: Int,
    val charEnd: Int,
)

data class LyricLine(
    val startMs: Long,
    val text: String,
    val words: List<LyricWord> = emptyList(),
    val endMs: Long = 0L,
)

data class LyricsDoc(
    val lines: List<LyricLine> = emptyList(),
    val synced: Boolean = false,
    val instrumental: Boolean = false,
    val sourceName: String = "",
    val version: Long = nextVersion(),
) {
    fun findLine(posMs: Long): Int {
        if (lines.isEmpty() || !synced) return -1
        var lo = 0
        var hi = lines.lastIndex
        var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].startMs <= posMs) {
                ans = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return ans
    }

    companion object {
        private val verGen = AtomicLong(1L)
        fun nextVersion(): Long = verGen.getAndIncrement()
    }
}

/**
 * Pure Kotlin lyrics parser adapted from Wave Mobile (`dev.wave.mobile.lyrics.LyricsParser`),
 * supporting LRC (line & enhanced word-level `<mm:ss.xx>` timestamps, `[offset:]`, multi-timestamps),
 * plain unsynced lyrics fallback, and caption noise filtering.
 */
object LyricsParser {

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val TTML_OPEN_REGEX = Regex("<(?:\\w+:)?tt[\\s>]", RegexOption.IGNORE_CASE)

    private fun stripBom(s: String): String =
        if (s.startsWith('\uFEFF')) s.substring(1) else s

    fun looksLikeTtml(raw: String): Boolean {
        val t = stripBom(raw).trimStart()
        return t.startsWith("<?xml", ignoreCase = true) && TTML_OPEN_REGEX.containsMatchIn(t) ||
            TTML_OPEN_REGEX.containsMatchIn(t.take(512))
    }

    private fun parseLrcStamp(s: String, startIdx: Int): Pair<Long, Int>? {
        if (startIdx >= s.length) return null
        val open = s[startIdx]
        if (open != '[' && open != '<') return null
        val close = if (open == '[') ']' else '>'
        var i = startIdx + 1
        if (i >= s.length || !s[i].isDigit()) return null

        val minStart = i
        while (i < s.length && s[i].isDigit()) i++
        if (i == minStart || i >= s.length || s[i] != ':') return null
        val mins = s.substring(minStart, i).toLongOrNull() ?: return null
        if (mins < 0 || mins > 1_000_000L) return null
        i++

        val secStart = i
        while (i < s.length && s[i].isDigit()) i++
        if (i == secStart) return null
        val secs = s.substring(secStart, i).toLongOrNull() ?: return null
        if (secs < 0 || secs > 1_000_000L) return null

        var ms = 0L
        if (i < s.length && (s[i] == '.' || s[i] == ':')) {
            i++
            var digits = 0
            while (i < s.length && s[i].isDigit() && digits < 3) {
                ms = ms * 10L + (s[i] - '0')
                digits++
                i++
            }
            while (i < s.length && s[i].isDigit()) i++
            if (digits == 1) ms *= 100L
            else if (digits == 2) ms *= 10L
        }

        if (i >= s.length || s[i] != close) return null
        val totalMs = mins * 60_000L + secs * 1_000L + ms
        return totalMs to (i + 1)
    }

    fun parseLrc(lrcText: String, sourceName: String = ""): LyricsDoc? {
        val cleanInput = stripBom(lrcText)
        if (cleanInput.isBlank()) return null
        // Pre-scan [offset:] so offsets placed anywhere in the file apply consistently
        var offsetMs = 0L
        for (rawLine in cleanInput.lineSequence()) {
            val line = rawLine.trimStart().trimEnd('\r')
            if (line.startsWith("[offset:", ignoreCase = true)) {
                val endBracket = line.indexOf(']')
                val numStr = if (endBracket > 8) line.substring(8, endBracket).trim() else line.substring(8).trim()
                numStr.toLongOrNull()?.let { parsed ->
                    offsetMs = parsed.coerceIn(-3_600_000L, 3_600_000L)
                }
            }
        }
        val outLines = ArrayList<LyricLine>()

        for (rawLine in cleanInput.lineSequence()) {
            val line = rawLine.trimStart().trimEnd('\r')
            if (line.startsWith("[offset:", ignoreCase = true)) continue

            val stamps = ArrayList<Long>(4)
            var curIdx = 0
            while (curIdx < line.length && line[curIdx] == '[' && stamps.size < 16) {
                val parsed = parseLrcStamp(line, curIdx) ?: break
                stamps.add(parsed.first)
                curIdx = parsed.second
            }

            if (stamps.isEmpty()) continue
            while (curIdx < line.length && line[curIdx].isWhitespace()) curIdx++

            val clean = StringBuilder()
            val words = ArrayList<LyricWord>()
            var wStart = stamps[0]
            var hasW = false
            var explicitLastWordEndMs: Long? = null

            while (curIdx < line.length) {
                if (line[curIdx] == '<') {
                    val parsedWord = parseLrcStamp(line, curIdx)
                    if (parsedWord != null) {
                        val rawWts = parsedWord.first
                        // Ignore backward timestamps from malformed enhanced LRC tags (e.g. <01:05.964><01:05.955>)
                        val wts = if (hasW) maxOf(rawWts, wStart) else rawWts
                        if (!hasW && clean.isNotEmpty()) {
                            words.add(
                                LyricWord(
                                    startMs = stamps[0],
                                    endMs = wts,
                                    charStart = 0,
                                    charEnd = clean.length,
                                ),
                            )
                        } else if (hasW && words.isNotEmpty()) {
                            val last = words.last()
                            words[words.lastIndex] = last.copy(endMs = maxOf(wts, last.startMs))
                            if (isTrailingWhitespaceOnly(line, parsedWord.second)) {
                                explicitLastWordEndMs = maxOf(wts, last.startMs)
                            }
                        }
                        wStart = wts
                        hasW = true
                        curIdx = parsedWord.second
                        continue
                    }
                }

                val segStart = clean.length
                do {
                    clean.append(line[curIdx])
                    curIdx++
                } while (curIdx < line.length && line[curIdx] != '<')

                if (hasW && clean.length > segStart) {
                    if ((segStart until clean.length).any { !clean[it].isWhitespace() }) {
                        explicitLastWordEndMs = null
                    }
                    words.add(
                        LyricWord(
                            startMs = wStart,
                            endMs = wStart + 400L,
                            charStart = segStart,
                            charEnd = clean.length,
                        ),
                    )
                }
            }

            val (cleanStr, trimmedWords) = trimTextAndWords(clean, words)
            if (cleanStr.isEmpty()) continue

            val baseStamp = stamps[0]
            for (stamp in stamps) {
                val delta = stamp - baseStamp
                val t = (stamp - offsetMs).coerceAtLeast(0L)
                val adjustedWords = if (trimmedWords.isEmpty()) {
                    emptyList()
                } else {
                    trimmedWords.map { w ->
                        val ws = (w.startMs + delta - offsetMs).coerceAtLeast(0L)
                        val we = (w.endMs + delta - offsetMs).coerceAtLeast(ws + 60L)
                        w.copy(startMs = ws, endMs = we)
                    }
                }
                val explicitEnd = explicitLastWordEndMs?.let { (it + delta - offsetMs).coerceAtLeast(t + 60L) } ?: 0L
                outLines.add(LyricLine(startMs = t, text = cleanStr, words = adjustedWords, endMs = explicitEnd))
            }
        }

        if (outLines.isEmpty()) return null
        outLines.sortBy { it.startMs }

        // Finalize line endMs and trailing syllable endMs using the next line's start timestamp
        val finalized = outLines.mapIndexed { idx, line ->
            val nextStart = outLines.getOrNull(idx + 1)?.startMs
            val lineEnd = if (nextStart != null && nextStart > line.startMs) {
                nextStart
            } else {
                (line.words.lastOrNull()?.endMs ?: (line.startMs + 3000L)).coerceAtLeast(line.startMs + 500L)
            }
            val fixedWords = if (line.words.isEmpty()) {
                emptyList()
            } else {
                var prevStart = line.startMs
                val monotonicStarts = line.words.map { w ->
                    val s = maxOf(w.startMs, prevStart)
                    prevStart = s
                    s
                }
                line.words.mapIndexed { wIdx, w ->
                    val s = monotonicStarts[wIdx]
                    val resolvedEnd = if (wIdx == line.words.lastIndex) {
                        if (line.endMs > s) {
                            minOf(line.endMs, lineEnd.coerceAtLeast(s + 180L))
                        } else {
                            val candidate = (lineEnd - 80L).coerceAtLeast(s + 180L)
                            candidate.coerceAtMost(s + 2200L)
                        }
                    } else {
                        val nextW = monotonicStarts[wIdx + 1]
                        if (nextW > s) nextW else (s + 50L)
                    }
                    w.copy(startMs = s, endMs = resolvedEnd.coerceAtLeast(s + 50L))
                }
            }
            line.copy(words = fixedWords, endMs = lineEnd)
        }

        return LyricsDoc(
            lines = finalized,
            synced = true,
            instrumental = false,
            sourceName = sourceName,
        )
    }

    private fun trimTextAndWords(
        buf: StringBuilder,
        words: List<LyricWord>,
    ): Pair<String, List<LyricWord>> {
        var lead = 0
        while (lead < buf.length && buf[lead].isWhitespace()) lead++
        var endTrim = buf.length
        while (endTrim > lead && buf[endTrim - 1].isWhitespace()) endTrim--
        if (endTrim <= lead) return "" to emptyList()
        val trimmedText = buf.substring(lead, endTrim)
        val kept = ArrayList<LyricWord>(words.size)
        for (w in words) {
            var ws = w.charStart
            var we = w.charEnd
            if (we <= lead || ws >= endTrim) continue
            if (ws < lead) ws = lead
            if (we > endTrim) we = endTrim
            if (we > ws) {
                kept.add(w.copy(charStart = ws - lead, charEnd = we - lead))
            }
        }
        return trimmedText to kept
    }

    private fun isTrailingWhitespaceOnly(s: String, fromIdx: Int): Boolean {
        for (i in fromIdx until s.length) {
            if (!s[i].isWhitespace()) return false
        }
        return true
    }

    fun parsePlain(plainText: String, sourceName: String = ""): LyricsDoc? {
        val cleanInput = stripBom(plainText)
        if (cleanInput.isBlank()) return null
        val lines = cleanInput
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { LyricLine(startMs = 0L, text = it) }
        if (lines.isEmpty()) return null
        return LyricsDoc(
            lines = lines,
            synced = false,
            instrumental = false,
            sourceName = sourceName,
        )
    }

    /**
     * Parses Apple Music / lrc.red / Unison TTML (`<tt>...<body><div><p><span>...</span></p></div></body></tt>`)
     * into a [LyricsDoc] with exact word/syllable-level [LyricWord] ranges.
     */
    fun parseTtml(ttmlText: String, sourceName: String = ""): LyricsDoc? {
        val cleanInput = stripBom(ttmlText).trim()
        if (cleanInput.isBlank() || !TTML_OPEN_REGEX.containsMatchIn(cleanInput)) return null
        val doc = runCatching {
            val dbf = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
                isExpandEntityReferences = false
            }
            dbf.newDocumentBuilder().parse(InputSource(StringReader(cleanInput)))
        }.getOrNull() ?: return null

        val pNodes = doc.getElementsByTagNameNS("*", "p")
        val nodes = if (pNodes.length > 0) pNodes else doc.getElementsByTagName("p")
        val outLines = ArrayList<LyricLine>(nodes.length)

        for (i in 0 until nodes.length) {
            val pElem = nodes.item(i) as? Element ?: continue
            val pBegin = parseTtmlTimestampMs(pElem.getAttribute("begin"))
            val pEnd = parseTtmlTimestampMs(pElem.getAttribute("end"))

            val textBuf = StringBuilder()
            val words = ArrayList<LyricWord>()
            collectTtmlInline(pElem, textBuf, words)

            val (cleanStr, trimmedWords) = trimTextAndWords(textBuf, words)
            if (cleanStr.isEmpty()) continue

            val startMs = (pBegin ?: trimmedWords.firstOrNull()?.startMs ?: continue).coerceAtLeast(0L)
            val endMs = (pEnd ?: trimmedWords.lastOrNull()?.endMs ?: (startMs + 3000L)).coerceAtLeast(startMs)

            val finalizedWords = if (trimmedWords.isEmpty()) {
                emptyList()
            } else {
                var prevStart = startMs
                val sorted = trimmedWords.sortedBy { it.charStart }
                sorted.map { w ->
                    val ws = maxOf(w.startMs, prevStart)
                    val we = maxOf(w.endMs, ws + 40L)
                    prevStart = ws
                    w.copy(startMs = ws, endMs = we)
                }
            }

            outLines.add(
                LyricLine(
                    startMs = startMs.coerceAtLeast(0L),
                    text = cleanStr,
                    words = finalizedWords,
                    endMs = maxOf(endMs, startMs + 200L),
                ),
            )
        }

        if (outLines.isEmpty()) return null
        outLines.sortBy { it.startMs }
        val finalized = outLines.mapIndexed { idx, line ->
            val nextStart = outLines.getOrNull(idx + 1)?.startMs
            val resolvedEnd = when {
                line.endMs > line.startMs -> {
                    if (nextStart != null && nextStart > line.startMs) minOf(line.endMs, nextStart) else line.endMs
                }
                nextStart != null && nextStart > line.startMs -> nextStart
                else -> line.startMs + 3000L
            }
            line.copy(endMs = maxOf(resolvedEnd, line.startMs + 200L))
        }

        return LyricsDoc(
            lines = finalized,
            synced = true,
            instrumental = false,
            sourceName = sourceName,
        )
    }

    private fun collectTtmlInline(
        parent: Element,
        buf: StringBuilder,
        words: MutableList<LyricWord>,
    ) {
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i)
            when (child.nodeType) {
                Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> {
                    val value = child.nodeValue.orEmpty()
                    if (value.isNotEmpty()) {
                        // Collapse XML indentation/newlines into a single space when separating words
                        val normalized = value.replace(WHITESPACE_REGEX, " ")
                        buf.append(normalized)
                    }
                }
                Node.ELEMENT_NODE -> {
                    val elem = child as Element
                    val localName = (elem.localName ?: elem.tagName).lowercase(Locale.ROOT)
                    if (localName == "br") {
                        if (buf.isNotEmpty() && !buf.last().isWhitespace()) buf.append(' ')
                        continue
                    }
                    // Skip inline translation/romanization spans so lead lyrics stay clean
                    val role = elem.getAttributeNS("http://www.w3.org/ns/ttml#metadata", "role")
                        .ifBlank { elem.getAttribute("ttm:role") }
                        .lowercase(Locale.ROOT)
                    if (role == "x-translation" || role == "x-roman") continue

                    val spanBegin = parseTtmlTimestampMs(elem.getAttribute("begin"))
                    val spanEnd = parseTtmlTimestampMs(elem.getAttribute("end"))
                    val charStart = buf.length
                    val wordsBefore = words.size
                    collectTtmlInline(elem, buf, words)
                    val charEnd = buf.length

                    if (words.size == wordsBefore && spanBegin != null && charEnd > charStart) {
                        words.add(
                            LyricWord(
                                startMs = spanBegin,
                                endMs = spanEnd ?: (spanBegin + 400L),
                                charStart = charStart,
                                charEnd = charEnd,
                            ),
                        )
                    }
                }
            }
        }
    }

    internal fun parseTtmlTimestampMs(raw: String?): Long? {
        val s = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        // Reject negative timestamps and Java float/double suffixes ('f', 'd')
        val last = s.last()
        if (last == 'f' || last == 'F' || last == 'd' || last == 'D') return null
        if (s.endsWith("ms", ignoreCase = true)) {
            return s.dropLast(2).toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }?.roundToLong()
        }
        if (s.endsWith("s", ignoreCase = true) && !s.contains(':')) {
            return s.dropLast(1).toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }?.let { (it * 1000.0).roundToLong() }
        }
        if (!s.contains(':')) {
            return s.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }?.let { (it * 1000.0).roundToLong() }
        }
        val parts = s.split(':')
        return when (parts.size) {
            2 -> {
                val mins = parts[0].toLongOrNull()?.takeIf { it >= 0L } ?: return null
                val secs = parts[1].toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: return null
                mins * 60_000L + (secs * 1000.0).roundToLong()
            }
            3 -> {
                val hrs = parts[0].toLongOrNull()?.takeIf { it >= 0L } ?: return null
                val mins = parts[1].toLongOrNull()?.takeIf { it >= 0L } ?: return null
                val secs = parts[2].toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: return null
                hrs * 3_600_000L + mins * 60_000L + (secs * 1000.0).roundToLong()
            }
            else -> null
        }
    }

    fun parseAuto(raw: String, sourceName: String = ""): LyricsDoc? {
        if (looksLikeTtml(raw)) {
            // Never leak raw TTML XML as plain text lyrics if parsing fails
            return parseTtml(raw, sourceName)
        }
        return parseLrc(raw, sourceName) ?: parsePlain(stripBom(raw), sourceName)
    }
}
