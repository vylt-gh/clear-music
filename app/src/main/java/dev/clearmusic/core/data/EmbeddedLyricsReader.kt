package dev.clearmusic.core.data

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/**
 * Pure Kotlin embedded-lyrics reader for formats where Android's `MediaMetadataRetriever`
 * commonly returns null:
 * - **FLAC** `METADATA_BLOCK_VORBIS_COMMENT` (`LYRICS`, `UNSYNCEDLYRICS`, `SYNCEDLYRICS`)
 * - **Ogg Opus / Ogg Vorbis** (`OpusTags` / Vorbis comment packet)
 * - **ID3v2** (`USLT` unsynced & `SYLT` synced lyrics frames in MP3 / WAV / FLAC-with-ID3)
 */
object EmbeddedLyricsReader {

    private val LYRIC_KEYS = setOf("LYRICS", "UNSYNCEDLYRICS", "SYNCEDLYRICS", "LYRIC")

    fun extract(stream: InputStream): String? {
        val buffered = if (stream is BufferedInputStream) stream else BufferedInputStream(stream, 16 * 1024)
        buffered.mark(16)
        val sig = ByteArray(4)
        val sigRead = readFullyOrLess(buffered, sig, 0, 4)
        if (sigRead < 4) return null

        // Native FLAC stream ("fLaC"): stream-skip large PICTURE blocks so Vorbis LYRICS tags
        // located after multi-megabyte embedded covers are still found.
        if (sig[0] == 'f'.code.toByte() &&
            sig[1] == 'L'.code.toByte() &&
            sig[2] == 'a'.code.toByte() &&
            sig[3] == 'C'.code.toByte()
        ) {
            return parseFlacVorbisCommentsStream(buffered)
        }

        // ID3v2 stream ("ID3"): stream-skip multi-megabyte APIC covers so USLT/SYLT lyrics
        // (or a following fLaC header) are still found without buffering the entire file.
        if (sig[0] == 'I'.code.toByte() &&
            sig[1] == 'D'.code.toByte() &&
            sig[2] == '3'.code.toByte()
        ) {
            return parseId3v2LyricsStream(buffered, sig)
        }

        buffered.reset()
        val headerBytes = readAtMost(buffered, MAX_HEADER_BYTES)
        if (headerBytes.size < 12) return null
        return extractFromBytes(headerBytes)
    }

    fun extractFromBytes(bytes: ByteArray): String? {
        if (bytes.size < 12) return null

        // Check ID3v2 header (can also prepend FLAC/MP3 files)
        if (bytes[0] == 'I'.code.toByte() && bytes[1] == 'D'.code.toByte() && bytes[2] == '3'.code.toByte()) {
            parseId3v2Lyrics(bytes)?.let { return it }
            val flags = bytes[5].toInt() and 0xFF
            val footerSize = if ((bytes[3].toInt() and 0xFF) == 4 && (flags and 0x10) != 0) 10 else 0
            val id3Size = 10 + readSyncsafeInt(bytes, 6) + footerSize
            if (id3Size in 10 until bytes.size - 12 &&
                bytes[id3Size] == 'f'.code.toByte() &&
                bytes[id3Size + 1] == 'L'.code.toByte() &&
                bytes[id3Size + 2] == 'a'.code.toByte() &&
                bytes[id3Size + 3] == 'C'.code.toByte()
            ) {
                parseFlacVorbisComments(bytes, id3Size)?.let { return it }
            }
        }

        // Native FLAC stream ("fLaC")
        if (bytes[0] == 'f'.code.toByte() &&
            bytes[1] == 'L'.code.toByte() &&
            bytes[2] == 'a'.code.toByte() &&
            bytes[3] == 'C'.code.toByte()
        ) {
            return parseFlacVorbisComments(bytes, 0)
        }

        // Ogg container ("OggS") -> OpusTags or Vorbis comment header
        if (bytes[0] == 'O'.code.toByte() &&
            bytes[1] == 'g'.code.toByte() &&
            bytes[2] == 'g'.code.toByte() &&
            bytes[3] == 'S'.code.toByte()
        ) {
            return parseOggVorbisOrOpusComments(bytes)
        }

        return null
    }

    private fun parseFlacVorbisComments(bytes: ByteArray, startOffset: Int): String? {
        var pos = startOffset + 4
        while (pos + 4 <= bytes.size) {
            val header = bytes[pos].toInt() and 0xFF
            val isLast = (header and 0x80) != 0
            val blockType = header and 0x7F
            val length = ((bytes[pos + 1].toInt() and 0xFF) shl 16) or
                ((bytes[pos + 2].toInt() and 0xFF) shl 8) or
                (bytes[pos + 3].toInt() and 0xFF)
            pos += 4
            if (length < 0 || pos + length > bytes.size) break
            if (blockType == 4) { // VORBIS_COMMENT
                parseVorbisCommentPayload(bytes, pos, pos + length)?.let { return it }
            }
            pos += length
            if (isLast) break
        }
        return null
    }

    private fun parseFlacVorbisCommentsStream(stream: InputStream): String? {
        val blockHeader = ByteArray(4)
        var skippedTotal = 0L
        while (skippedTotal < MAX_STREAM_SCAN_BYTES) {
            if (readFullyOrLess(stream, blockHeader, 0, 4) < 4) break
            val header = blockHeader[0].toInt() and 0xFF
            val isLast = (header and 0x80) != 0
            val blockType = header and 0x7F
            val length = ((blockHeader[1].toInt() and 0xFF) shl 16) or
                ((blockHeader[2].toInt() and 0xFF) shl 8) or
                (blockHeader[3].toInt() and 0xFF)
            if (length < 0) break
            if (blockType == 4 && length <= MAX_COMMENT_BLOCK_BYTES) {
                val payload = ByteArray(length)
                if (readFullyOrLess(stream, payload, 0, length) < length) break
                parseVorbisCommentPayload(payload, 0, length)?.let { return it }
            } else {
                if (skippedTotal + length + 4L > MAX_STREAM_SCAN_BYTES) break
                if (!skipExact(stream, length.toLong())) break
            }
            skippedTotal += length + 4L
            if (isLast) break
        }
        return null
    }

    private fun parseOggVorbisOrOpusComments(bytes: ByteArray): String? {
        // Reassemble the first Ogg packets (ID header + Comment header) across Ogg pages
        val packet = ByteArrayOutputStream(1024)
        var pos = 0
        var pageCount = 0
        while (pos + 27 <= bytes.size && pageCount < 32) {
            if (bytes[pos] != 'O'.code.toByte() ||
                bytes[pos + 1] != 'g'.code.toByte() ||
                bytes[pos + 2] != 'g'.code.toByte() ||
                bytes[pos + 3] != 'S'.code.toByte()
            ) {
                break
            }
            val pageSegments = bytes[pos + 26].toInt() and 0xFF
            val segTableStart = pos + 27
            val bodyStart = segTableStart + pageSegments
            if (bodyStart > bytes.size) break

            var segBodyOffset = bodyStart
            for (i in 0 until pageSegments) {
                val segLen = bytes[segTableStart + i].toInt() and 0xFF
                if (segBodyOffset + segLen > bytes.size) return null
                packet.write(bytes, segBodyOffset, segLen)
                segBodyOffset += segLen
                if (segLen < 255) {
                    val pktBytes = packet.toByteArray()
                    packet.reset()
                    // OpusTags
                    if (pktBytes.size > 16 &&
                        pktBytes[0] == 'O'.code.toByte() &&
                        pktBytes[1] == 'p'.code.toByte() &&
                        pktBytes[2] == 'u'.code.toByte() &&
                        pktBytes[3] == 's'.code.toByte() &&
                        pktBytes[4] == 'T'.code.toByte() &&
                        pktBytes[5] == 'a'.code.toByte() &&
                        pktBytes[6] == 'g'.code.toByte() &&
                        pktBytes[7] == 's'.code.toByte()
                    ) {
                        parseVorbisCommentPayload(pktBytes, 8, pktBytes.size)?.let { return it }
                    }
                    // Vorbis comment header: 0x03 + "vorbis"
                    if (pktBytes.size > 15 &&
                        pktBytes[0] == 0x03.toByte() &&
                        pktBytes[1] == 'v'.code.toByte() &&
                        pktBytes[2] == 'o'.code.toByte() &&
                        pktBytes[3] == 'r'.code.toByte() &&
                        pktBytes[4] == 'b'.code.toByte() &&
                        pktBytes[5] == 'i'.code.toByte() &&
                        pktBytes[6] == 's'.code.toByte()
                    ) {
                        parseVorbisCommentPayload(pktBytes, 7, pktBytes.size)?.let { return it }
                    }
                }
            }
            pos = segBodyOffset
            pageCount++
        }
        return null
    }

    private fun parseVorbisCommentPayload(bytes: ByteArray, start: Int, end: Int): String? {
        if (end - start < 8) return null
        val buf = ByteBuffer.wrap(bytes, start, end - start).order(ByteOrder.LITTLE_ENDIAN)
        val vendorLen = buf.int
        if (vendorLen < 0 || vendorLen > buf.remaining() - 4) return null
        buf.position(buf.position() + vendorLen)
        val commentCount = buf.int
        if (commentCount <= 0 || commentCount > 2048) return null

        var fallback: String? = null
        for (i in 0 until commentCount) {
            if (buf.remaining() < 4) break
            val len = buf.int
            if (len < 0 || len > buf.remaining()) break
            val raw = ByteArray(len)
            buf.get(raw)
            val comment = String(raw, Charsets.UTF_8)
            val eq = comment.indexOf('=')
            if (eq <= 0) continue
            val key = comment.substring(0, eq).uppercase(Locale.ROOT)
            if (key in LYRIC_KEYS) {
                val value = comment.substring(eq + 1).trim()
                if (value.isNotEmpty()) {
                    // Prefer synced LRC content over plain if multiple lyric tags exist
                    if (LyricsParser.parseLrc(value) != null) return value
                    if (fallback == null) fallback = value
                }
            }
        }
        return fallback
    }

    private fun parseId3v2Lyrics(bytes: ByteArray): String? {
        if (bytes.size < 10) return null
        val majorVersion = bytes[3].toInt() and 0xFF
        if (majorVersion !in 3..4) return null
        val flags = bytes[5].toInt() and 0xFF
        val tagSize = readSyncsafeInt(bytes, 6)
        val tagEnd = (10 + tagSize).coerceAtMost(bytes.size)
        // ID3v2.3 header flag 0x80 unsynchronises the entire tag body (extended header + frame headers + payloads)
        val bodyBytes: ByteArray
        val bodyEnd: Int
        var pos: Int
        if (majorVersion == 3 && (flags and 0x80) != 0) {
            bodyBytes = deUnsync(bytes, 10, tagEnd)
            bodyEnd = bodyBytes.size
            pos = 0
        } else {
            bodyBytes = bytes
            bodyEnd = tagEnd
            pos = 10
        }

        // Skip extended header if present (guard against integer overflow)
        if ((flags and 0x40) != 0 && pos + 4 <= bodyEnd) {
            val rawExtSize = if (majorVersion == 4) {
                readSyncsafeInt(bodyBytes, pos).toLong()
            } else {
                (readBigEndianInt(bodyBytes, pos).toLong() and 0xFFFFFFFFL) + 4L
            }
            if (majorVersion == 4 && rawExtSize < 4L) return null
            if (rawExtSize < 0L || pos + rawExtSize > bodyEnd) return null
            pos += rawExtSize.toInt()
        }

        var unsyncedFallback: String? = null
        while (pos + 10 <= bodyEnd) {
            if (bodyBytes[pos] == 0.toByte()) break
            val frameId = String(bodyBytes, pos, 4, Charsets.ISO_8859_1)
            val frameSize = if (majorVersion == 4) {
                readSyncsafeInt(bodyBytes, pos + 4)
            } else {
                readBigEndianInt(bodyBytes, pos + 4)
            }
            val frameFlags2 = bodyBytes[pos + 9].toInt() and 0xFF
            pos += 10
            if (frameSize <= 0 || frameSize > bodyEnd - pos) break

            val frameEnd = pos + frameSize
            if (frameId == "SYLT" || frameId == "USLT") {
                val skipCompressedOrEncrypted = if (majorVersion == 4) {
                    (frameFlags2 and 0x0C) != 0
                } else {
                    (frameFlags2 and 0xC0) != 0
                }
                if (!skipCompressedOrEncrypted) {
                    val needsUnsync = majorVersion == 4 && ((flags and 0x80) != 0 || (frameFlags2 and 0x02) != 0)
                    val hasGroupId = if (majorVersion == 4) (frameFlags2 and 0x40) != 0 else (frameFlags2 and 0x20) != 0
                    val hasDataLen = majorVersion == 4 && (frameFlags2 and 0x01) != 0
                    val payloadBytes = if (needsUnsync) deUnsync(bodyBytes, pos, frameEnd) else bodyBytes
                    val pStart = if (needsUnsync) 0 else pos
                    val pEnd = if (needsUnsync) payloadBytes.size else frameEnd
                    val dataStart = pStart + (if (hasGroupId) 1 else 0) + (if (hasDataLen) 4 else 0)
                    if (dataStart < pEnd) {
                        when (frameId) {
                            "SYLT" -> parseSyltFrame(payloadBytes, dataStart, pEnd)?.let { return it }
                            "USLT" -> parseUsltFrame(payloadBytes, dataStart, pEnd)?.let { text ->
                                if (LyricsParser.parseLrc(text) != null) return text
                                if (unsyncedFallback == null) unsyncedFallback = text
                            }
                        }
                    }
                }
            }
            pos = frameEnd
        }
        return unsyncedFallback
    }

    private fun deUnsync(bytes: ByteArray, start: Int, end: Int): ByteArray {
        val out = ByteArrayOutputStream((end - start).coerceAtLeast(0))
        var i = start
        while (i < end) {
            val b = bytes[i]
            out.write(b.toInt() and 0xFF)
            if (b == 0xFF.toByte() && i + 1 < end && bytes[i + 1] == 0x00.toByte()) {
                i += 2
            } else {
                i++
            }
        }
        return out.toByteArray()
    }

    private fun detectUtf16Charset(bytes: ByteArray, start: Int, end: Int): java.nio.charset.Charset? {
        if (start + 1 >= end) return null
        val b0 = bytes[start]
        val b1 = bytes[start + 1]
        return when {
            b0 == 0xFF.toByte() && b1 == 0xFE.toByte() -> Charsets.UTF_16LE
            b0 == 0xFE.toByte() && b1 == 0xFF.toByte() -> Charsets.UTF_16BE
            else -> null
        }
    }

    private fun parseUsltFrame(bytes: ByteArray, start: Int, end: Int): String? {
        if (end - start < 5) return null
        val encoding = bytes[start].toInt() and 0xFF
        val descStart = start + 4 // encoding(1) + language(3)
        val textStart = findNullTerminatorAfter(bytes, descStart, end, encoding) ?: return null
        if (textStart >= end) return null
        val str = if (encoding == 1) {
            val cs = detectUtf16Charset(bytes, textStart, end)
                ?: detectUtf16Charset(bytes, descStart, textStart)
                ?: Charsets.UTF_16BE
            String(bytes, textStart, end - textStart, cs).removePrefix("\uFEFF")
        } else {
            decodeId3String(bytes, textStart, end, encoding)
        }
        return str.trim().ifEmpty { null }
    }

    private fun parseSyltFrame(bytes: ByteArray, start: Int, end: Int): String? {
        if (end - start < 7) return null
        val encoding = bytes[start].toInt() and 0xFF
        val timestampFormat = bytes[start + 4].toInt() and 0xFF
        if (timestampFormat != 2) return null // 2 = milliseconds
        val contentType = bytes[start + 5].toInt() and 0xFF
        if (contentType != 1 && contentType != 2) return null // 1 = lyrics, 2 = text transcription
        val descStart = start + 6 // encoding(1) + lang(3) + tsFormat(1) + contentType(1)
        var pos = findNullTerminatorAfter(bytes, descStart, end, encoding) ?: return null
        val sb = StringBuilder()
        var lineText = StringBuilder()
        var lineStartMs = -1L
        // Detect UTF-16 byte order from description or first chunk so subsequent BOM-less chunks decode properly
        val utf16Charset = if (encoding == 1) {
            detectUtf16Charset(bytes, pos, end)
                ?: detectUtf16Charset(bytes, descStart, pos)
                ?: Charsets.UTF_16BE
        } else {
            null
        }
        fun flushLine() {
            val text = lineText.toString().trim()
            if (text.isNotEmpty() && lineStartMs >= 0L) {
                val mins = lineStartMs / 60_000L
                val secs = (lineStartMs % 60_000L) / 1000L
                val cs = (lineStartMs % 1000L) / 10L
                sb.append(String.format(Locale.ROOT, "[%02d:%02d.%02d]%s\n", mins, secs, cs, text))
            }
            lineText = StringBuilder()
            lineStartMs = -1L
        }
        while (pos < end) {
            val termEnd = findNullTerminatorAfter(bytes, pos, end, encoding) ?: break
            val termLen = if (encoding == 1 || encoding == 2) 2 else 1
            val textEnd = (termEnd - termLen).coerceAtLeast(pos)
            if (termEnd + 4 > end) break
            val tsMs = readBigEndianInt(bytes, termEnd).toLong() and 0xFFFFFFFFL
            val chunk = if (encoding == 1 && utf16Charset != null) {
                val chunkCs = detectUtf16Charset(bytes, pos, textEnd) ?: utf16Charset
                String(bytes, pos, (textEnd - pos).coerceAtLeast(0), chunkCs).removePrefix("\uFEFF")
            } else {
                decodeId3String(bytes, pos, textEnd, encoding)
            }.replace("\r", "")
            val parts = chunk.split('\n')
            for (pIdx in parts.indices) {
                val part = parts[pIdx]
                if (part.isNotEmpty()) {
                    if (lineStartMs < 0L) lineStartMs = tsMs
                    lineText.append(part)
                }
                if (pIdx < parts.lastIndex) flushLine()
            }
            pos = termEnd + 4
        }
        flushLine()
        return sb.toString().trim().ifEmpty { null }
    }

    private fun findNullTerminatorAfter(bytes: ByteArray, start: Int, end: Int, encoding: Int): Int? {
        if (encoding == 1 || encoding == 2) {
            var i = start
            while (i + 1 < end) {
                if (bytes[i] == 0.toByte() && bytes[i + 1] == 0.toByte()) return i + 2
                i += 2
            }
            return null
        }
        for (i in start until end) {
            if (bytes[i] == 0.toByte()) return i + 1
        }
        return null
    }

    private fun decodeId3String(bytes: ByteArray, start: Int, end: Int, encoding: Int): String {
        val len = (end - start).coerceAtLeast(0)
        if (len == 0) return ""
        return when (encoding) {
            0 -> String(bytes, start, len, Charsets.ISO_8859_1)
            1 -> String(bytes, start, len, Charsets.UTF_16)
            2 -> String(bytes, start, len, Charsets.UTF_16BE)
            3 -> String(bytes, start, len, Charsets.UTF_8)
            else -> String(bytes, start, len, Charsets.UTF_8)
        }
    }

    private fun parseId3v2LyricsStream(stream: InputStream, first4: ByteArray): String? {
        val rest6 = ByteArray(6)
        if (readFullyOrLess(stream, rest6, 0, 6) < 6) return null
        val header = ByteArray(10)
        System.arraycopy(first4, 0, header, 0, 4)
        System.arraycopy(rest6, 0, header, 4, 6)
        val majorVersion = header[3].toInt() and 0xFF
        if (majorVersion !in 3..4) return null
        val flags = header[5].toInt() and 0xFF
        val tagBodySize = readSyncsafeInt(header, 6).toLong()
        if (tagBodySize <= 0L || tagBodySize > MAX_STREAM_SCAN_BYTES) return null

        // Whole-tag unsync in ID3v2.3 is rare and small; fall back to bounded byte buffer
        if (majorVersion == 3 && (flags and 0x80) != 0) {
            if (tagBodySize > MAX_COMMENT_BLOCK_BYTES) return null
            val body = ByteArray(tagBodySize.toInt())
            val got = readFullyOrLess(stream, body, 0, body.size)
            val combined = ByteArray(10 + got)
            System.arraycopy(header, 0, combined, 0, 10)
            System.arraycopy(body, 0, combined, 10, got)
            return parseId3v2Lyrics(combined)
        }

        var remaining = tagBodySize
        // Skip extended header if present
        if ((flags and 0x40) != 0 && remaining >= 4L) {
            val extBuf = ByteArray(4)
            if (readFullyOrLess(stream, extBuf, 0, 4) < 4) return null
            remaining -= 4L
            val extSkip = if (majorVersion == 4) {
                readSyncsafeInt(extBuf, 0).toLong() - 4L
            } else {
                readBigEndianInt(extBuf, 0).toLong() and 0xFFFFFFFFL
            }
            if (extSkip < 0L || extSkip > remaining || !skipExact(stream, extSkip)) return null
            remaining -= extSkip
        }

        val frameHdr = ByteArray(10)
        var unsyncedFallback: String? = null
        while (remaining >= 10L) {
            if (readFullyOrLess(stream, frameHdr, 0, 10) < 10) return null
            remaining -= 10L
            if (frameHdr[0] == 0.toByte()) {
                if (remaining > 0L && !skipExact(stream, remaining)) return unsyncedFallback
                remaining = 0L
                break
            }
            val frameId = String(frameHdr, 0, 4, Charsets.ISO_8859_1)
            val frameSize = if (majorVersion == 4) {
                readSyncsafeInt(frameHdr, 4).toLong()
            } else {
                readBigEndianInt(frameHdr, 4).toLong() and 0xFFFFFFFFL
            }
            if (frameSize <= 0L || frameSize > remaining) return unsyncedFallback
            remaining -= frameSize

            if ((frameId == "SYLT" || frameId == "USLT") && frameSize <= MAX_COMMENT_BLOCK_BYTES) {
                val frameFlags2 = frameHdr[9].toInt() and 0xFF
                val skipCompressedOrEncrypted = if (majorVersion == 4) {
                    (frameFlags2 and 0x0C) != 0
                } else {
                    (frameFlags2 and 0xC0) != 0
                }
                if (skipCompressedOrEncrypted) {
                    if (!skipExact(stream, frameSize)) return unsyncedFallback
                    continue
                }
                val payload = ByteArray(frameSize.toInt())
                if (readFullyOrLess(stream, payload, 0, payload.size) < payload.size) return unsyncedFallback
                val needsUnsync = majorVersion == 4 && ((flags and 0x80) != 0 || (frameFlags2 and 0x02) != 0)
                val hasGroupId = if (majorVersion == 4) (frameFlags2 and 0x40) != 0 else (frameFlags2 and 0x20) != 0
                val hasDataLen = majorVersion == 4 && (frameFlags2 and 0x01) != 0
                val decoded = if (needsUnsync) deUnsync(payload, 0, payload.size) else payload
                var pStart = 0
                if (hasDataLen) pStart += 4
                if (hasGroupId) pStart += 1
                if (pStart < decoded.size) {
                    if (frameId == "SYLT") {
                        parseSyltFrame(decoded, pStart, decoded.size)?.let { return it }
                    } else {
                        parseUsltFrame(decoded, pStart, decoded.size)?.let { text ->
                            if (LyricsParser.parseLrc(text) != null) return text
                            if (unsyncedFallback == null) unsyncedFallback = text
                        }
                    }
                }
            } else {
                if (!skipExact(stream, frameSize)) return unsyncedFallback
            }
        }
        if (unsyncedFallback != null) return unsyncedFallback

        // If an ID3v2 footer exists (v2.4 flag 0x10), skip it before checking for trailing fLaC
        if (majorVersion == 4 && (flags and 0x10) != 0 && !skipExact(stream, 10L)) return null
        val next4 = ByteArray(4)
        if (readFullyOrLess(stream, next4, 0, 4) == 4 &&
            next4[0] == 'f'.code.toByte() &&
            next4[1] == 'L'.code.toByte() &&
            next4[2] == 'a'.code.toByte() &&
            next4[3] == 'C'.code.toByte()
        ) {
            return parseFlacVorbisCommentsStream(stream)
        }
        return null
    }

    private fun readSyncsafeInt(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0x7F) shl 21) or
            ((bytes[offset + 1].toInt() and 0x7F) shl 14) or
            ((bytes[offset + 2].toInt() and 0x7F) shl 7) or
            (bytes[offset + 3].toInt() and 0x7F)

    private fun readBigEndianInt(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)

    private fun readAtMost(stream: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArray(maxBytes)
        var total = 0
        while (total < maxBytes) {
            val read = stream.read(out, total, maxBytes - total)
            if (read < 0) break
            total += read
        }
        return if (total == maxBytes) out else out.copyOf(total)
    }

    private fun readFullyOrLess(stream: InputStream, buf: ByteArray, offset: Int, len: Int): Int {
        var total = 0
        while (total < len) {
            val read = stream.read(buf, offset + total, len - total)
            if (read < 0) break
            total += read
        }
        return total
    }

    private fun skipExact(stream: InputStream, bytesToSkip: Long): Boolean {
        var remaining = bytesToSkip
        while (remaining > 0L) {
            val skipped = stream.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                // InputStream.skip may return 0 without hitting EOF; consume 1 byte to check
                if (stream.read() < 0) return false
                remaining -= 1L
            }
        }
        return true
    }

    private const val MAX_HEADER_BYTES = 512 * 1024
    private const val MAX_COMMENT_BLOCK_BYTES = 1024 * 1024
    private const val MAX_STREAM_SCAN_BYTES = 16L * 1024L * 1024L
}
