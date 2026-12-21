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

    @Test fun soundCountsAfterSeconds() {
        // sound still running a few seconds on is already the answer; other locks need a minute
        val l = KeptAwake.parse("  PARTIAL_WAKE_LOCK              'AudioMix' ACQ=-8s (uid=1041 ws=WorkSource{10123})\n" +
            "  PARTIAL_WAKE_LOCK              'GameLoop' ACQ=-8s (uid=10300 pid=777)")
        assertEquals(listOf(true, false), l.map { it.long })
    }

    @Test fun culpritsCarryWhatCanBeClosed() {
        val found = KeptAwake.culprits(KeptAwake.parse(power), self = 10156) { uid ->
            mapOf(10123 to ("org.azahar" to "Azahar"))[uid]
        }
        assertEquals(listOf(
            KeptAwake.Found(10123, KeptAwake.Culprit("Azahar", "org.azahar", sound = true)),
            KeptAwake.Found(10300, KeptAwake.Culprit("app 10300")),  // unknown: nothing to close
        ), found)
    }

    @Test fun systemSoundHasNoApp() {
        val sys = "  PARTIAL_WAKE_LOCK              'AudioMix' ACQ=-10m LONG (uid=1041 pid=1234)"
        val c = KeptAwake.culprits(KeptAwake.parse(sys), self = 10156) { null }.single().culprit
        assertEquals(KeptAwake.Culprit("Android system", null, sound = true), c)
    }

    // dumpsys media_session on Android 13
    @Test fun playingMediaSessions() {
        val text = """
  Sessions Stack - have 2 sessions:
    Spotify com.spotify.music/spotify-media-session (userId=0)
      ownerPid=4242, ownerUid=10140, userId=0
      package=com.spotify.music
      active=true
      state=PlaybackState {state=3, position=1234, buffered position=0, speed=1.0, updated=5127744, actions=823, custom actions=[], active item id=-1, error=null}
      audioAttrs=AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MUSIC
    YouTube com.google.android.youtube/YouTube playerlib (userId=0)
      ownerPid=5151, ownerUid=10155, userId=0
      package=com.google.android.youtube
      active=true
      state=PlaybackState {state=2, position=0, buffered position=0, speed=0.0, updated=5000000, actions=2, custom actions=[], active item id=-1, error=null}
    Other com.example/session (userId=0)
      ownerPid=6, ownerUid=10160, userId=0
      state=null
""".trimIndent()
        assertEquals(setOf(10140), KeptAwake.playingUids(text))
        assertEquals(setOf(10140), KeptAwake.playingUids("ownerPid=1, ownerUid=10140, userId=0\n  state=PlaybackState {state=PLAYING(3), position=0}"))
        assertTrue(KeptAwake.playingUids("ownerUid=10140\n state=PlaybackState {state=33, position=0}").isEmpty())
    }

    @Test fun durations() {
        assertEquals(33 * 3_600_000L + 43 * 60_000L + 59_120L, KeptAwake.durationMs("33h43m59s120ms"))
        assertEquals(4_003L, KeptAwake.durationMs("4s3ms"))
        assertEquals(86_400_000L + 60_000L, KeptAwake.durationMs("1d0h1m"))
    }
}
