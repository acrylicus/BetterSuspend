package io.github.acrylicus.bettersuspend.doze

/**
 * How hard to push back when something (movement, mostly) takes the Thor out of forced deep
 * sleep. A few times in a row it goes straight back. After that it is left alone for a while, so
 * constant movement in a bag can't keep waking it, but never for the rest of the sleep: another
 * try comes after a wait that doubles each time, and a deep sleep that then holds for a while
 * starts the count afresh. Times are elapsed milliseconds (they keep counting in suspend).
 */
class Reforce(
    private val max: Int = 5,
    private val minGapMs: Long = 10_000,
    private val firstWaitMs: Long = 5 * 60_000,
    private val maxWaitMs: Long = 30 * 60_000,
    private val stableMs: Long = 10 * 60_000,
) {
    sealed interface Decision {
        /** Go straight back to deep sleep. */
        data object Now : Decision
        /** Leave it for [ms], then try once more ([retried]). */
        data class Wait(val ms: Long) : Decision
    }

    private var count = 0
    private var last: Long? = null
    private var wait = firstWaitMs

    fun reset() { count = 0; last = null; wait = firstWaitMs }

    /** Deep sleep was left at [now]. */
    fun left(now: Long): Decision {
        val since = last?.let { now - it }
        if (since == null || since >= stableMs) { count = 0; wait = firstWaitMs }  // the last one held
        if (count >= max) return Decision.Wait(wait).also { wait = minOf(wait * 2, maxWaitMs) }
        if (since != null && since < minGapMs) return Decision.Wait(minGapMs - since)  // twice in a moment: just not this second
        count++
        last = now
        return Decision.Now
    }

    /** The wait is over and deep sleep was forced again at [now]. It counts like any other try. */
    fun retried(now: Long) { count++; last = now }
}
