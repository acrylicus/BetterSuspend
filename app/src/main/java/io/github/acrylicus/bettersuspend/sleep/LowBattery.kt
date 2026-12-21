package io.github.acrylicus.bettersuspend.sleep

/** When the low-battery power-off may act. Kept apart from the engine so it can be tested. */
object LowBattery {
    const val BOOT_GRACE_MS = 5 * 60_000L

    /**
     * True if the Thor should power off: asleep on battery, at or under the [limit], and it got
     * there during this sleep ([levelAtSleep] was higher). A Thor switched on, or put to sleep,
     * already that low is left alone (its owner knows), and so is one that booted minutes ago.
     */
    fun due(limit: Int, level: Int, levelAtSleep: Int, plugged: Boolean, sinceBootMs: Long): Boolean =
        limit > 0 && !plugged && sinceBootMs >= BOOT_GRACE_MS && level in 0..limit && level < levelAtSleep
}
