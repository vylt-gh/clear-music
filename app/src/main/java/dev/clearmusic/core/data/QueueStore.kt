package dev.clearmusic.core.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class PersistedQueue(
    val state: QueueState,
    val positionMs: Long,
)

/**
 * Atomic JSON queue + playback position persistence so cold boot restores the exact paused
 * track, position, queue order, and vibrant album-cover tint.
 */
class QueueStore(private val file: File) {

    fun load(): PersistedQueue? {
        val raw = AtomicJsonFile.readTextOrNull(file) ?: return null
        return runCatching { decode(raw) }.getOrNull()
    }

    fun save(state: QueueState, positionMs: Long) {
        if (state.isEmpty) {
            AtomicJsonFile.delete(file)
            return
        }
        runCatching { AtomicJsonFile.write(file, encode(state, positionMs)) }
    }

    companion object {
        fun encode(state: QueueState, positionMs: Long): String {
            val obj = JSONObject()
            obj.put("originalIds", JSONArray(state.originalIds))
            obj.put("activeIds", JSONArray(state.activeIds))
            obj.put("currentIndex", state.currentIndex)
            obj.put("shuffle", state.shuffleEnabled)
            obj.put("repeat", state.repeatMode.name)
            obj.put("positionMs", positionMs.coerceAtLeast(0L))
            return obj.toString()
        }

        fun decode(raw: String): PersistedQueue? {
            val obj = JSONObject(raw)
            val origArr = obj.optJSONArray("originalIds") ?: return null
            val activeArr = obj.optJSONArray("activeIds") ?: return null
            val orig = List(origArr.length()) { origArr.getLong(it) }
            val active = List(activeArr.length()) { activeArr.getLong(it) }
            if (active.isEmpty()) return null
            val currentIndex = obj.optInt("currentIndex", 0).coerceIn(0, active.lastIndex)
            val shuffle = obj.optBoolean("shuffle", false)
            val repeatName = obj.optString("repeat", RepeatMode.OFF.name)
            val repeat = RepeatMode.entries.firstOrNull { it.name == repeatName } ?: RepeatMode.OFF
            val pos = obj.optLong("positionMs", 0L).coerceAtLeast(0L)
            return PersistedQueue(
                state = QueueState(
                    originalIds = orig.ifEmpty { active },
                    activeIds = active,
                    currentIndex = currentIndex,
                    shuffleEnabled = shuffle,
                    repeatMode = repeat,
                ),
                positionMs = pos,
            )
        }
    }
}
