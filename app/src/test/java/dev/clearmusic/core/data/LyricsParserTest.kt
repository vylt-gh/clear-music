package dev.clearmusic.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsParserTest {

    @Test
    fun parsesSyncedLrcWithOffsetAndMultiTimestamps() {
        val lrc = """
            [offset:500]
            [00:10.00][00:30.50]Hold the quiet while the tide rolls in
            [00:20.25]Silver water pulls the sky apart
        """.trimIndent()

        val doc = LyricsParser.parseLrc(lrc, sourceName = "test")
        assertNotNull(doc)
        doc!!
        assertTrue(doc.synced)
        assertEquals(3, doc.lines.size)
        assertEquals(9_500L, doc.lines[0].startMs)
        assertEquals(19_750L, doc.lines[1].startMs)
        assertEquals(30_000L, doc.lines[2].startMs)
        assertEquals(1, doc.findLine(22_000L))
    }

    @Test
    fun parsesEnhancedWordLevelTimestamps() {
        val lrc = "[00:05.00]<00:05.00>Hello <00:05.50>world\n[00:07.00]<00:07.00>Next"
        val doc = LyricsParser.parseLrc(lrc)!!
        assertEquals(2, doc.lines.size)
        assertEquals("Hello world", doc.lines[0].text)
        assertEquals(2, doc.lines[0].words.size)
        assertEquals(5_000L, doc.lines[0].words[0].startMs)
        assertEquals(5_500L, doc.lines[0].words[0].endMs)
        assertEquals(5_500L, doc.lines[0].words[1].startMs)
        assertEquals(6_920L, doc.lines[0].words[1].endMs)
    }

    @Test
    fun fallsBackToPlainLyricsWhenNoTimestamps() {
        val doc = LyricsParser.parseAuto("Line one\n\nLine two")!!
        assertFalse(doc.synced)
        assertEquals(2, doc.lines.size)
        assertEquals("Line one", doc.lines[0].text)
        assertEquals("Line two", doc.lines[1].text)
    }

    @Test
    fun timelineInsertsIntroAndInterludeTripleDots() {
        val lrc = """
            [00:10.00]<00:10.00>First <00:10.50>line
            [00:25.00]<00:25.00>After <00:25.50>interlude
        """.trimIndent()
        val doc = LyricsParser.parseLrc(lrc)!!
        val timeline = dev.clearmusic.feature.lyrics.buildLyricDisplayTimeline(doc)
        assertEquals(4, timeline.size)
        assertTrue(timeline[0] is dev.clearmusic.feature.lyrics.LyricDisplayItem.InstrumentalBreak)
        assertTrue(timeline[1] is dev.clearmusic.feature.lyrics.LyricDisplayItem.SungLine)
        assertTrue(timeline[2] is dev.clearmusic.feature.lyrics.LyricDisplayItem.InstrumentalBreak)
        assertTrue(timeline[3] is dev.clearmusic.feature.lyrics.LyricDisplayItem.SungLine)
        assertEquals(0, dev.clearmusic.feature.lyrics.findActiveTimelineIndex(timeline, 3_000L))
        assertEquals(2, dev.clearmusic.feature.lyrics.findActiveTimelineIndex(timeline, 18_000L))
    }

    @Test
    fun clampsBackwardDuplicateWordTimestampsMonotonically() {
        val lrc = "[01:05.595]<01:05.595>And <01:05.775>the <01:05.954>wa<01:05.964><01:05.955>ter <01:06.269>dried <01:06.635>up"
        val doc = LyricsParser.parseLrc(lrc)!!
        val words = doc.lines.single().words
        for (i in 1 until words.size) {
            assertTrue(
                "Word $i (${words[i].startMs}) must not start before word ${i - 1} (${words[i - 1].startMs})",
                words[i].startMs >= words[i - 1].startMs,
            )
            assertTrue(words[i].endMs > words[i].startMs)
        }
    }

    @Test
    fun parsesLrcRedWordSyncedTtmlWithSyllablesAndSpaces() {
        val ttml = """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:lrc="http://lrc.red/lyric-ttml-internal" xmlns:ttm="http://www.w3.org/ns/ttml#metadata" lrc:timing="Word">
              <head><metadata><ttm:agent type="person" xml:id="v1"/></metadata></head>
              <body dur="4:54.857">
                <div begin="0.060" end="0.813">
                  <p begin="0.060" end="0.813"><span begin="0.060" end="0.502">It&apos;s</span> <span begin="0.502" end="0.813">you</span></p>
                </div>
                <div begin="16.599" end="19.235">
                  <p begin="16.599" end="19.235"><span begin="16.599" end="16.967">Cul</span><span begin="16.967" end="17.193">ture</span> <span begin="17.193" end="17.613">shock</span></p>
                </div>
              </body>
            </tt>
        """.trimIndent()
        val doc = LyricsParser.parseAuto(ttml, sourceName = "lrc.red")!!
        assertTrue(doc.synced)
        assertEquals("lrc.red", doc.sourceName)
        assertEquals(2, doc.lines.size)
        assertEquals("It's you", doc.lines[0].text)
        assertEquals("Culture shock", doc.lines[1].text)
        assertEquals(3, doc.lines[1].words.size)
        assertEquals("Cul", doc.lines[1].text.substring(doc.lines[1].words[0].charStart, doc.lines[1].words[0].charEnd))
        assertEquals("ture", doc.lines[1].text.substring(doc.lines[1].words[1].charStart, doc.lines[1].words[1].charEnd))
        assertEquals("shock", doc.lines[1].text.substring(doc.lines[1].words[2].charStart, doc.lines[1].words[2].charEnd))
        assertEquals(16_599L, doc.lines[1].words[0].startMs)
        assertEquals(17_613L, doc.lines[1].words[2].endMs)
    }

    @Test
    fun parsesTtmlColonTimestampsAndSkipsTranslations() {
        val ttml = """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
              <body>
                <div>
                  <p begin="01:02.500" end="01:05.000"><span begin="01:02.500" end="01:03.200">Hello</span> <span begin="01:03.200" end="01:05.000">world</span><span ttm:role="x-translation">Hola mundo</span></p>
                </div>
              </body>
            </tt>
        """.trimIndent()
        val doc = LyricsParser.parseTtml(ttml, sourceName = "Unison")!!
        assertEquals(1, doc.lines.size)
        assertEquals("Hello world", doc.lines[0].text)
        assertEquals(62_500L, doc.lines[0].startMs)
        assertEquals(65_000L, doc.lines[0].endMs)
    }
}
