package io.github.acrylicus.bettersuspend.sleep

/**
 * Whether a sleep on record is the one the Thor is in now. BetterSuspend can be restarted while
 * the screen is off, and the screen being off then doesn't prove it is the same sleep: the Thor
 * may have been used in between. Android's power manager knows when the screen last went off
 * (dumpsys power, on the clock that doesn't count time asleep):
 *   mLastGlobalSleepTime=5127744 (1205 ms ago)      Android 13
 *   mLastSleepTime=5127744 (1205 ms ago)            older
 */
object SameSleep {
    fun lastSleepUptime(dumpsysPower: String): Long? =
        Regex("""mLast(?:Global)?SleepTime=(\d+)""").find(dumpsysPower)?.groupValues?.get(1)?.toLongOrNull()

    /** [seenUptime]: when the earlier process last looked. Unknown counts as the same sleep. */
    fun same(lastSleepUptime: Long?, seenUptime: Long): Boolean = lastSleepUptime == null || lastSleepUptime <= seenUptime
}
