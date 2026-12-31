package dev.clearmusic.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class QueueStateTest {

    @Test
    fun setQueueShufflePreservesStartTrackAtZero() {
        val ids = (1L..10L).toList()
        val state = QueueState().setQueue(ids, startIndex = 4, shuffle = true, random = Random(42))
        assertEquals(5L, state.currentTrackId)
        assertEquals(0, state.currentIndex)
        assertEquals(ids.toSet(), state.activeIds.toSet())
        assertEquals(ids, state.originalIds)
        assertTrue(state.shuffleEnabled)
    }

    @Test
    fun toggleShuffleOffRestoresOriginalOrderAndIndex() {
        val ids = (1L..8L).toList()
        val shuffled = QueueState().setQueue(ids, startIndex = 3, shuffle = true, random = Random(7))
        val unshuffled = shuffled.toggleShuffle()
        assertEquals(ids, unshuffled.activeIds)
        assertEquals(3, unshuffled.currentIndex)
        assertEquals(4L, unshuffled.currentTrackId)
    }

    @Test
    fun playNextAndRemoveAndMoveMaintainCurrentTrack() {
        var state = QueueState().setQueue(listOf(10L, 20L, 30L), startIndex = 1, shuffle = false)
        assertEquals(20L, state.currentTrackId)

        state = state.playNext(99L)
        assertEquals(listOf(10L, 20L, 99L, 30L), state.activeIds)
        assertEquals(20L, state.currentTrackId)

        state = state.move(fromIndex = 3, toIndex = 0)
        assertEquals(listOf(30L, 10L, 20L, 99L), state.activeIds)
        assertEquals(2, state.currentIndex)
        assertEquals(20L, state.currentTrackId)

        state = state.removeAt(0)
        assertEquals(listOf(10L, 20L, 99L), state.activeIds)
        assertEquals(1, state.currentIndex)
        assertEquals(20L, state.currentTrackId)
    }

    @Test
    fun repeatModeCyclesCleanly() {
        var state = QueueState()
        assertEquals(RepeatMode.OFF, state.repeatMode)
        state = state.cycleRepeatMode()
        assertEquals(RepeatMode.ALL, state.repeatMode)
        state = state.cycleRepeatMode()
        assertEquals(RepeatMode.ONE, state.repeatMode)
        state = state.cycleRepeatMode()
        assertEquals(RepeatMode.OFF, state.repeatMode)
    }

    @Test
    fun toggleShuffleOffHandlesEmptyOriginalIdsSafely() {
        val state = QueueState(originalIds = emptyList(), activeIds = listOf(1L, 2L), currentIndex = 0, shuffleEnabled = true)
        val result = state.toggleShuffle()
        assertEquals(false, result.shuffleEnabled)
        assertEquals(listOf(1L, 2L), result.activeIds)
    }

    @Test
    fun queueStoreCodecRoundTrips() {
        val state = QueueState(
            originalIds = listOf(1L, 2L, 3L),
            activeIds = listOf(2L, 3L, 1L),
            currentIndex = 1,
            shuffleEnabled = true,
            repeatMode = RepeatMode.ALL,
        )
        val encoded = QueueStore.encode(state, positionMs = 42_500L)
        val decoded = QueueStore.decode(encoded)!!
        assertEquals(state, decoded.state)
        assertEquals(42_500L, decoded.positionMs)
        assertNotEquals(0, encoded.length)
    }
}
