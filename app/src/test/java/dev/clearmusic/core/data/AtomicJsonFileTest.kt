package dev.clearmusic.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AtomicJsonFileTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun writesReadsOverwritesAndDeletesAtomically() {
        val target = File(tempFolder.root, "nested/state.json")
        AtomicJsonFile.write(target, """{"v":1}""")
        assertEquals("""{"v":1}""", AtomicJsonFile.readTextOrNull(target))

        AtomicJsonFile.write(target, """{"v":2}""")
        assertEquals("""{"v":2}""", AtomicJsonFile.readTextOrNull(target))

        AtomicJsonFile.delete(target)
        assertNull(AtomicJsonFile.readTextOrNull(target))
    }
}
