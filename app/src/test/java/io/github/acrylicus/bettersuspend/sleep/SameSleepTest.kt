package io.github.acrylicus.bettersuspend.sleep

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SameSleepTest {
    @Test fun readsWhenTheScreenLastWentOff() {
        assertEquals(5127744L, SameSleep.lastSleepUptime("  mLastGlobalWakeTime=4000000 (1128949 ms ago)\n  mLastGlobalSleepTime=5127744 (1205 ms ago)"))
        assertEquals(77L, SameSleep.lastSleepUptime("  mLastSleepTime=77 (9 ms ago)"))
        assertNull(SameSleep.lastSleepUptime(""))
    }

    @Test fun sameSleepUnlessTheScreenWentOffSince() {
        assertTrue(SameSleep.same(lastSleepUptime = 1_000, seenUptime = 5_000))
        assertFalse(SameSleep.same(lastSleepUptime = 9_000, seenUptime = 5_000))
        assertTrue(SameSleep.same(lastSleepUptime = null, seenUptime = 5_000))
    }
}
