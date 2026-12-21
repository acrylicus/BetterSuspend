package io.github.acrylicus.bettersuspend.sleep

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeptAwakeWatchTest {
    private val min = 60_000L
    private val game = KeptAwake.Culprit("Azahar", "org.azahar", sound = true)
    private val other = KeptAwake.Culprit("Downloader", "com.example.dl")
    private val never: (String) -> Int? = { null }

    @Test fun warnsOnceAfterFiveMinutes() {
        val w = KeptAwakeWatch()
        // first seen: nothing yet, look again in five minutes
        assertEquals(KeptAwakeWatch.Verdict(emptyList(), emptyList(), 300), w.look(listOf(game), 0, true, never))
        assertFalse(w.anyWarned)
        val v = w.look(listOf(game), 5 * min, true, never)
        assertEquals(listOf(game to null), v.warn)
        assertNull(v.nextS)  // warned and never closed: nothing left to wait for
        assertTrue(w.anyWarned)
        assertTrue(w.look(listOf(game), 25 * min, true, never).warn.isEmpty())
    }

    @Test fun closesAfterTheLimitAndSaysSoInTheWarning() {
        val w = KeptAwakeWatch()
        val after30: (String) -> Int? = { 30 }
        w.look(listOf(game), 0, true, after30)
        val warned = w.look(listOf(game), 5 * min, true, after30)
        assertEquals(listOf(game to 30), warned.warn)
        assertEquals(300L, warned.nextS)
        assertTrue(w.look(listOf(game), 29 * min, true, after30).close.isEmpty())
        assertEquals(60L, w.look(listOf(game), 29 * min, true, after30).nextS)  // one minute to go
        assertEquals(listOf(game to 30), w.look(listOf(game), 30 * min, true, after30).close)
    }

    @Test fun closesWithTheWarningSwitchedOff() {
        val w = KeptAwakeWatch()
        val after30: (String) -> Int? = { 30 }
        assertEquals(300L, w.look(listOf(game), 0, false, after30).nextS)
        val v = w.look(listOf(game), 31 * min, false, after30)
        assertTrue(v.warn.isEmpty())
        assertEquals(listOf(game to 31), v.close)
    }

    @Test fun onlyTheAppsThatMayBeClosedAre() {
        val w = KeptAwakeWatch()
        val onlyGame: (String) -> Int? = { if (it == "org.azahar") 30 else null }
        w.look(listOf(game, other), 0, true, onlyGame)
        val v = w.look(listOf(game, other), 40 * min, true, onlyGame)
        assertEquals(listOf(game to 40), v.close)
        assertEquals(listOf(other to null), v.warn)  // still told about
    }

    @Test fun anAppThatLetGoIsTimedFromNothing() {
        val w = KeptAwakeWatch()
        w.look(listOf(game), 0, true, never)
        w.look(emptyList(), 3 * min, true, never)      // it stopped
        w.look(listOf(game), 4 * min, true, never)     // and started again
        assertTrue(w.look(listOf(game), 8 * min, true, never).warn.isEmpty())
        assertEquals(listOf(game to null), w.look(listOf(game), 9 * min, true, never).warn)
    }

    @Test fun nothingToDoWithBothSwitchedOff() {
        val w = KeptAwakeWatch()
        assertEquals(KeptAwakeWatch.Verdict(emptyList(), emptyList(), null), w.look(listOf(game), 0, false, never))
        assertEquals(KeptAwakeWatch.Verdict(emptyList(), emptyList(), null), w.look(listOf(game), 90 * min, false, never))
    }

    @Test fun aNewSleepWarnsAgain() {
        val w = KeptAwakeWatch()
        w.look(listOf(game), 0, true, never)
        w.look(listOf(game), 5 * min, true, never)
        w.reset()
        w.look(listOf(game), 100 * min, true, never)
        assertEquals(listOf(game to null), w.look(listOf(game), 105 * min, true, never).warn)
    }
}
