package io.github.acrylicus.bettersuspend.sleep

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LowBatteryTest {
    private val hour = 3_600_000L

    @Test fun powersOffWhenItDropsToTheLimitAsleep() {
        assertTrue(LowBattery.due(limit = 5, level = 5, levelAtSleep = 40, plugged = false, sinceBootMs = hour))
        assertTrue(LowBattery.due(limit = 5, level = 3, levelAtSleep = 6, plugged = false, sinceBootMs = hour))
    }

    @Test fun notAboveTheLimitOrWhenSwitchedOff() {
        assertFalse(LowBattery.due(limit = 5, level = 6, levelAtSleep = 40, plugged = false, sinceBootMs = hour))
        assertFalse(LowBattery.due(limit = 0, level = 1, levelAtSleep = 40, plugged = false, sinceBootMs = hour))
    }

    @Test fun notOnACharger() {
        assertFalse(LowBattery.due(limit = 5, level = 2, levelAtSleep = 40, plugged = true, sinceBootMs = hour))
    }

    // 20 Dec 2026: switched on at 3% and plugged in, it powered itself off again within a minute
    @Test fun notRightAfterBoot() {
        assertFalse(LowBattery.due(limit = 5, level = 3, levelAtSleep = 4, plugged = false, sinceBootMs = 60_000))
    }

    @Test fun notWhenPutToSleepAlreadyThatLow() {
        assertFalse(LowBattery.due(limit = 5, level = 4, levelAtSleep = 4, plugged = false, sinceBootMs = hour))
        assertTrue(LowBattery.due(limit = 5, level = 3, levelAtSleep = 4, plugged = false, sinceBootMs = hour))
    }

    @Test fun noReadingIsNotLow() {
        assertFalse(LowBattery.due(limit = 5, level = -1, levelAtSleep = 40, plugged = false, sinceBootMs = hour))
    }
}
