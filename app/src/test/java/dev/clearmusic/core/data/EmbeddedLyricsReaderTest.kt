package dev.clearmusic.core.data

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

class EmbeddedLyricsReaderTest {

    @Test
    fun readsLyricsFromFlacVorbisCommentBlock() {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.ISO_8859_1))

        val commentPayload = ByteArrayOutputStream()
        fun writeLeInt(v: Int) {
            val b = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
            commentPayload.write(b)
        }
        val vendor = "ClearTest".toByteArray(Charsets.UTF_8)
        writeLeInt(vendor.size)
        commentPayload.write(vendor)
        writeLeInt(1)
        val tag = "LYRICS=[00:01.00]Wave on the shore".toByteArray(Charsets.UTF_8)
        writeLeInt(tag.size)
        commentPayload.write(tag)

        val payloadBytes = commentPayload.toByteArray()
        // Last metadata block (0x80) | VORBIS_COMMENT (4)
        out.write(0x84)
        out.write((payloadBytes.size ushr 16) and 0xFF)
        out.write((payloadBytes.size ushr 8) and 0xFF)
        out.write(payloadBytes.size and 0xFF)
        out.write(payloadBytes)

        val extracted = EmbeddedLyricsReader.extractFromBytes(out.toByteArray())
        assertEquals("[00:01.00]Wave on the shore", extracted)
    }

    @Test
    fun readsLyricsFromId3v2UsltFrame() {
        val lyricText = "Midnight tide"
        val frameBody = ByteArrayOutputStream().apply {
            write(3) // UTF-8
            write("eng".toByteArray(Charsets.ISO_8859_1))
            write(0) // empty description terminator
            write(lyricText.toByteArray(Charsets.UTF_8))
        }.toByteArray()

        val tagBody = ByteArrayOutputStream().apply {
            write("USLT".toByteArray(Charsets.ISO_8859_1))
            write(ByteBuffer.allocate(4).putInt(frameBody.size).array())
            write(byteArrayOf(0, 0)) // flags
            write(frameBody)
        }.toByteArray()

        val header = ByteArrayOutputStream().apply {
            write("ID3".toByteArray(Charsets.ISO_8859_1))
            write(byteArrayOf(3, 0, 0)) // v2.3.0
            val sz = tagBody.size
            write(
                byteArrayOf(
                    ((sz ushr 21) and 0x7F).toByte(),
                    ((sz ushr 14) and 0x7F).toByte(),
                    ((sz ushr 7) and 0x7F).toByte(),
                    (sz and 0x7F).toByte(),
                ),
            )
            write(tagBody)
        }.toByteArray()

        val extracted = EmbeddedLyricsReader.extractFromBytes(header)
        assertEquals(lyricText, extracted)
    }

    @Test
    fun readsFlacLyricsAfterLargePictureBlockAndInTurkishLocale() {
        val prevLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            val out = ByteArrayOutputStream()
            out.write("fLaC".toByteArray(Charsets.ISO_8859_1))

            // Large 700 KB PICTURE block (type 6, not last)
            val picLen = 700 * 1024
            out.write(0x06)
            out.write((picLen ushr 16) and 0xFF)
            out.write((picLen ushr 8) and 0xFF)
            out.write(picLen and 0xFF)
            out.write(ByteArray(picLen))

            val commentPayload = ByteArrayOutputStream()
            fun writeLeInt(v: Int) {
                commentPayload.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
            }
            val vendor = "ClearTest".toByteArray(Charsets.UTF_8)
            writeLeInt(vendor.size)
            commentPayload.write(vendor)
            writeLeInt(1)
            // Lowercase "lyric" triggers Turkish dotted-I bug if uppercase() lacks Locale.ROOT
            val tag = "lyric=[00:02.00]Turkish safe".toByteArray(Charsets.UTF_8)
            writeLeInt(tag.size)
            commentPayload.write(tag)

            val payloadBytes = commentPayload.toByteArray()
            out.write(0x84)
            out.write((payloadBytes.size ushr 16) and 0xFF)
            out.write((payloadBytes.size ushr 8) and 0xFF)
            out.write(payloadBytes.size and 0xFF)
            out.write(payloadBytes)

            val extracted = EmbeddedLyricsReader.extract(ByteArrayInputStream(out.toByteArray()))
            assertEquals("[00:02.00]Turkish safe", extracted)
        } finally {
            Locale.setDefault(prevLocale)
        }
    }
}
