package dev.clearmusic.core.data

import kotlin.random.Random

/**
 * Pure Kotlin immutable queue state machine with Fisher-Yates shuffle (preserving active track),
 * repeat modes, reordering, play-next, and persistence snapshots.
 */
data class QueueState(
    val originalIds: List<Long> = emptyList(),
    val activeIds: List<Long> = emptyList(),
    val currentIndex: Int = -1,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
) {
    val currentTrackId: Long?
        get() = activeIds.getOrNull(currentIndex)

    val isEmpty: Boolean
        get() = activeIds.isEmpty()

    fun setQueue(
        trackIds: List<Long>,
        startIndex: Int,
        shuffle: Boolean = shuffleEnabled,
        random: Random = Random.Default,
    ): QueueState {
        if (trackIds.isEmpty()) {
            return copy(originalIds = emptyList(), activeIds = emptyList(), currentIndex = -1, shuffleEnabled = shuffle)
        }
        val idsCopy = trackIds.toList()
        val safeStart = startIndex.coerceIn(0, idsCopy.lastIndex)
        if (!shuffle) {
            return copy(
                originalIds = idsCopy,
                activeIds = idsCopy,
                currentIndex = safeStart,
                shuffleEnabled = false,
            )
        }
        val startId = idsCopy[safeStart]
        val rest = idsCopy.filterIndexed { i, _ -> i != safeStart }.toMutableList()
        fisherYatesShuffle(rest, random)
        val shuffled = buildList(idsCopy.size) {
            add(startId)
            addAll(rest)
        }
        return copy(
            originalIds = idsCopy,
            activeIds = shuffled,
            currentIndex = 0,
            shuffleEnabled = true,
        )
    }

    fun toggleShuffle(random: Random = Random.Default): QueueState {
        if (activeIds.isEmpty()) return copy(shuffleEnabled = !shuffleEnabled)
        val curId = currentTrackId
        return if (!shuffleEnabled) {
            val rest = originalIds.toMutableList()
            val curPos = if (curId != null) rest.indexOf(curId) else -1
            if (curPos >= 0) rest.removeAt(curPos)
            fisherYatesShuffle(rest, random)
            val shuffled = buildList(originalIds.size) {
                if (curId != null && curPos >= 0) add(curId)
                addAll(rest)
            }
            if (shuffled.isEmpty()) return copy(shuffleEnabled = true)
            copy(
                activeIds = shuffled,
                currentIndex = if (curId != null && curPos >= 0) 0 else currentIndex.coerceIn(0, shuffled.lastIndex),
                shuffleEnabled = true,
            )
        } else {
            if (originalIds.isEmpty()) return copy(shuffleEnabled = false)
            val restoredIdx = if (curId != null) originalIds.indexOf(curId).coerceAtLeast(0) else 0
            copy(
                activeIds = originalIds,
                currentIndex = restoredIdx.coerceIn(0, originalIds.lastIndex),
                shuffleEnabled = false,
            )
        }
    }

    fun cycleRepeatMode(): QueueState {
        val next = when (repeatMode) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        return copy(repeatMode = next)
    }

    fun jumpTo(index: Int): QueueState {
        if (activeIds.isEmpty()) return this
        return copy(currentIndex = index.coerceIn(0, activeIds.lastIndex))
    }

    fun playNext(trackId: Long): QueueState {
        if (activeIds.isEmpty()) {
            return setQueue(listOf(trackId), 0, shuffle = shuffleEnabled)
        }
        val insertAt = (currentIndex + 1).coerceIn(0, activeIds.size)
        val nextActive = activeIds.toMutableList().apply { add(insertAt, trackId) }
        val nextOriginal = if (!shuffleEnabled) nextActive else originalIds.toMutableList().apply { add(trackId) }
        return copy(originalIds = nextOriginal, activeIds = nextActive)
    }

    fun addToQueue(trackId: Long): QueueState {
        if (activeIds.isEmpty()) {
            return setQueue(listOf(trackId), 0, shuffle = shuffleEnabled)
        }
        return copy(
            originalIds = originalIds + trackId,
            activeIds = activeIds + trackId,
        )
    }

    fun removeAt(index: Int): QueueState {
        if (index !in activeIds.indices) return this
        val removedId = activeIds[index]
        val nextActive = activeIds.toMutableList().apply { removeAt(index) }
        val nextOriginal = if (!shuffleEnabled) {
            nextActive
        } else {
            originalIds.toMutableList().apply {
                val origIdx = indexOf(removedId)
                if (origIdx >= 0) removeAt(origIdx)
            }
        }
        val nextIndex = when {
            nextActive.isEmpty() -> -1
            index < currentIndex -> currentIndex - 1
            index == currentIndex -> currentIndex.coerceAtMost(nextActive.lastIndex)
            else -> currentIndex
        }
        return copy(originalIds = nextOriginal, activeIds = nextActive, currentIndex = nextIndex)
    }

    fun move(fromIndex: Int, toIndex: Int): QueueState {
        if (fromIndex !in activeIds.indices || toIndex !in activeIds.indices || fromIndex == toIndex) {
            return this
        }
        val nextActive = activeIds.toMutableList()
        val item = nextActive.removeAt(fromIndex)
        nextActive.add(toIndex, item)
        val nextCurrent = when {
            currentIndex == fromIndex -> toIndex
            fromIndex < currentIndex && toIndex >= currentIndex -> currentIndex - 1
            fromIndex > currentIndex && toIndex <= currentIndex -> currentIndex + 1
            else -> currentIndex
        }
        val nextOriginal = if (!shuffleEnabled) nextActive else originalIds
        return copy(originalIds = nextOriginal, activeIds = nextActive, currentIndex = nextCurrent)
    }

    fun clearUpcoming(): QueueState {
        val cur = currentTrackId ?: return QueueState(shuffleEnabled = shuffleEnabled, repeatMode = repeatMode)
        return copy(
            originalIds = listOf(cur),
            activeIds = listOf(cur),
            currentIndex = 0,
        )
    }

    fun pruneMissing(validIds: Set<Long>): QueueState {
        if (activeIds.isEmpty()) return this
        val curId = currentTrackId
        val nextActive = activeIds.filter { it in validIds }
        val nextOriginal = originalIds.filter { it in validIds }
        if (nextActive.isEmpty()) {
            return copy(originalIds = emptyList(), activeIds = emptyList(), currentIndex = -1)
        }
        val nextIdx = if (curId != null) {
            val found = nextActive.indexOf(curId)
            if (found >= 0) {
                found
            } else {
                val survivingBefore = activeIds.take(currentIndex.coerceIn(0, activeIds.size)).count { it in validIds }
                survivingBefore.coerceIn(0, nextActive.lastIndex)
            }
        } else {
            0
        }
        return copy(originalIds = nextOriginal, activeIds = nextActive, currentIndex = nextIdx)
    }

    companion object {
        private fun fisherYatesShuffle(list: MutableList<Long>, random: Random) {
            for (i in list.lastIndex downTo 1) {
                val j = random.nextInt(i + 1)
                val tmp = list[i]
                list[i] = list[j]
                list[j] = tmp
            }
        }
    }
}
