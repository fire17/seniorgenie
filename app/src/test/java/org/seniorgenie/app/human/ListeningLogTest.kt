package org.seniorgenie.app.human

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ListeningLogTest {

    @Test
    fun keepsOnlyTheLastLines() {
        val log = ListeningLog(capacity = 3)
        (1..5).forEach { log.add("line $it") }
        assertEquals(listOf("line 3", "line 4", "line 5"), log.lines())
        assertEquals("line 3\nline 4\nline 5", log.text())
    }

    @Test
    fun clearEmptiesTheLog() {
        val log = ListeningLog()
        log.add("x")
        log.clear()
        assertTrue(log.isEmpty())
        assertEquals("", log.text())
    }
}
