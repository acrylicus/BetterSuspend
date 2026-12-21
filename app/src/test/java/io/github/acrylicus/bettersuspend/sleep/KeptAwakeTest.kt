package io.github.acrylicus.bettersuspend.sleep

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeptAwakeTest {
    // Android 13's PowerManagerService.WakeLock.toString(), as in `dumpsys power`
    private val power = """
Wake Locks: size=5
  PARTIAL_WAKE_LOCK              'AudioMix' ACQ=-33h43m59s120ms LONG (uid=1041 pid=1234 ws=WorkSource{10123})
  PARTIAL_WAKE_LOCK              'BetterSuspend:grace' ACQ=-4s3ms (uid=10156 pid=4321)
  PARTIAL_WAKE_LOCK              '*job*/com.example/.Sync' DISABLED ACQ=-5m0s (uid=10200 pid=999)
  PARTIAL_WAKE_LOCK              'ConnectivityService' ACQ=-12s (uid=1000 pid=2211)
  PARTIAL_WAKE_LOCK              'GameLoop' ACQ=-2m5s (uid=10300 pid=777)

""".trimIndent()

    @Test fun parsesLocks() {
        val l = KeptAwake.parse(power)
        assertEquals(4, l.size)  // the DISABLED one is left out
        assertEquals(KeptAwake.Holder("AudioMix", listOf(10123), true), l[0])
        assertFalse(l[1].long)
        assertFalse(l[2].long)
        assertEquals(KeptAwake.Holder("GameLoop", listOf(10300), true), l[3])
    }

    @Test fun namesLongHolders() {
        val names = KeptAwake.names(KeptAwake.parse(power), self = 10156) { uid ->
            mapOf(10123 to "Azahar", 10300 to "Some Game")[uid] ?: "app $uid"
        }
        assertEquals(listOf("Azahar (sound)", "Some Game"), names)
    }

    @Test fun leavesOutItself() {
        val own = "  PARTIAL_WAKE_LOCK              'BetterSuspend:sync' ACQ=-3m (uid=10156 pid=4321)"
        assertTrue(KeptAwake.names(KeptAwake.parse(own), self = 10156) { "x" }.isEmpty())
    }

    @Test fun systemLocksNamedByTag() {
        val sys = "  PARTIAL_WAKE_LOCK              'NetworkStats' ACQ=-10m LONG (uid=1000 pid=2211)"
        assertEquals(listOf("Android system: NetworkStats"), KeptAwake.names(KeptAwake.parse(sys), self = 10156) { "x" })
    }

    @Test fun workSourceWithNamesAndSeveralUids() {
        val l = KeptAwake.parse("  PARTIAL_WAKE_LOCK              'AudioMix' ACQ=-2m LONG (uid=1041 ws=WorkSource{10123 org.azahar, 10300})")
        assertEquals(listOf(10123, 10300), l.single().uids)
    }

    @Test fun activeSources() {
        val table = """
 | PowerManagerService.Display    |   2211 | Native | Active   |           11 |     648663ms |
 | [timerfd]                      |      0 | Kernel | Active   |          900 |      12000ms |
 | wlan_rx_wake                   |      0 | Kernel | Active   |            3 |        100ms |
""".trimIndent()
        assertEquals(listOf("kernel: timers", "kernel: Wi-Fi"), KeptAwake.sources(table))
    }

    @Test fun durations() {
        assertEquals(33 * 3_600_000L + 43 * 60_000L + 59_120L, KeptAwake.durationMs("33h43m59s120ms"))
        assertEquals(4_003L, KeptAwake.durationMs("4s3ms"))
        assertEquals(86_400_000L + 60_000L, KeptAwake.durationMs("1d0h1m"))
    }
}
