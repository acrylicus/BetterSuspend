package io.github.acrylicus.bettersuspend.doze

import io.github.acrylicus.bettersuspend.doze.Reforce.Decision
import org.junit.Assert.assertEquals
import org.junit.Test

class ReforceTest {
    private val min = 60_000L

    /** Leaves deep sleep every 20 s from [from]; returns the decisions. */
    private fun bumps(r: Reforce, from: Long, times: Int) = List(times) { r.left(from + it * 20_000L) }

    @Test fun goesStraightBackAFewTimes() {
        val r = Reforce()
        assertEquals(List(5) { Decision.Now }, bumps(r, 0, 5))
    }

    @Test fun thenWaitsInsteadOfGivingUp() {
        val r = Reforce()
        bumps(r, 0, 5)
        assertEquals(Decision.Wait(5 * min), r.left(100_000))
    }

    @Test fun theWaitDoublesUpToHalfAnHour() {
        val r = Reforce()
        bumps(r, 0, 5)
        var t = 100_000L
        val waits = List(5) {
            val w = (r.left(t) as Decision.Wait).ms
            t += w
            r.retried(t)  // the try after the wait
            t += 20_000   // and it is shaken out again
            w / min
        }
        assertEquals(listOf(5L, 10L, 20L, 30L, 30L), waits)
    }

    @Test fun aDeepSleepThatHeldStartsAfresh() {
        val r = Reforce()
        bumps(r, 0, 5)
        val w = (r.left(100_000) as Decision.Wait).ms
        r.retried(100_000 + w)
        // held for 10 minutes, then one bump: straight back, and the first wait is short again
        val later = 100_000 + w + 10 * min
        assertEquals(List(5) { Decision.Now }, bumps(r, later, 5))
        assertEquals(Decision.Wait(5 * min), r.left(later + 100_000))
    }

    @Test fun twiceInAMomentWaitsOutTheGap() {
        val r = Reforce()
        assertEquals(Decision.Now, r.left(0))
        assertEquals(Decision.Wait(6_000), r.left(4_000))
    }

    @Test fun aNewSleepStartsAfresh() {
        val r = Reforce()
        bumps(r, 0, 6)
        r.reset()
        assertEquals(Decision.Now, r.left(130_000))
    }
}
