package io.github.acrylicus.bettersuspend.sleep

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AynCleanTest {
    // Format of Android 13's ApplicationExitInfo dump (dumpsys activity exit-info <pkg>)
    private val exitInfo = """
ACTIVITY MANAGER PROCESS EXIT INFO (dumpsys activity exit-info)
  package: com.example.skate
    Historical Process Exit for uid=10200
        ApplicationExitInfo #0:
          timestamp=2026-12-06 20:16:31.204 pid=12345 realUid=10200 packageUid=10200 definingUid=10200 user=0
          process=com.example.skate reason=10 (USER REQUESTED) subreason=23 (FORCE STOP) status=0
          importance=325 pss=2.1GB rss=2.5GB description=stop com.example.skate due to from pid 2950 state=empty trace=null
        ApplicationExitInfo #1:
          timestamp=2026-12-05 18:02:10.001 pid=11111 realUid=10200 packageUid=10200 definingUid=10200 user=0
          process=com.example.skate reason=4 (APP CRASH(EXCEPTION)) subreason=0 (UNKNOWN) status=0
          importance=100 pss=1.0GB rss=1.2GB description=crash state=empty trace=null
""".trimIndent()

    @Test fun parsesExits() {
        val e = ExitReasons.parse(exitInfo)
        assertEquals(2, e.size)
        assertEquals("USER REQUESTED", e[0].reason)
        assertEquals("FORCE STOP", e[0].subreason)
        assertEquals("stop com.example.skate due to from pid 2950", e[0].description)
        assertEquals("APP CRASH(EXCEPTION)", e[1].reason)
        assertTrue(e[0].time > e[1].time)
    }

    @Test fun namesWhoStoppedIt() {
        val e = ExitReasons.parse(exitInfo)
        assertEquals("AYN's \"Clean process when standby\" force-stopped it",
            ExitReasons.describe(e[0]) { pid -> if (pid == "2950") "com.odin.settings" else null })
        assertEquals("it was force-stopped", ExitReasons.describe(e[0]) { null })
        assertEquals("it crashed", ExitReasons.describe(e[1]) { null })
    }

    @Test fun onScreenApps() {
        val t = """
    topResumedActivity=ActivityRecord{8e29ec3 u0 rip.moth.cocoonshell/.MainActivity} t100}
  ResumedActivity: ActivityRecord{5db202f u0 com.example.skate/org.libsdl.app.SDLActivity} t101}
  mFocusedApp=ActivityRecord{5db202f u0 com.example.skate/org.libsdl.app.SDLActivity} t101}
""".trimIndent()
        assertEquals(listOf("rip.moth.cocoonshell", "com.example.skate"), OnScreen.parse(t))
    }

    @Test fun ignoreList() {
        assertEquals(emptyList<String>(), AynClean.parseList("null"))
        assertEquals(listOf("a.b", "c.d"), AynClean.parseList(" a.b, c.d ,\n"))
    }

    // Captured on an AYN Thor (firmware 377): reasons spelled with underscores or spaces
    private val thor = """
ACTIVITY MANAGER PROCESS EXIT INFO (dumpsys activity exit-info)
Last Timestamp of Persistence Into Persistent Storage: 2026-12-06 19:28:29.326
  package: io.github.acrylicus.bettersuspend
    Historical Process Exit for uid=10156
        ApplicationExitInfo #0:
          timestamp=2026-12-05 22:47:27.723 pid=18897 realUid=10156 packageUid=10156 definingUid=10156 user=0
          process=io.github.acrylicus.bettersuspend reason=3 (LOW_MEMORY) subreason=0 (UNKNOWN) status=0
          importance=125 pss=84MB rss=149MB description=null state=empty trace=null
        ApplicationExitInfo #3:
          timestamp=2026-12-02 16:14:07.436 pid=12002 realUid=10156 packageUid=10156 definingUid=10156 user=0
          process=io.github.acrylicus.bettersuspend reason=10 (USER REQUESTED) subreason=21 (FORCE STOP) status=0
          importance=100 pss=0.00 rss=0.00 description=stop io.github.acrylicus.bettersuspend due to installPackageLI state=empty trace=null
        ApplicationExitInfo #4:
          timestamp=2026-12-02 16:13:58.118 pid=10611 realUid=10156 packageUid=10156 definingUid=10156 user=0
          process=io.github.acrylicus.bettersuspend reason=2 (SIGNALED) subreason=0 (UNKNOWN) status=9
          importance=100 pss=165MB rss=258MB description=null state=empty trace=null
""".trimIndent()

    @Test fun thorFormat() {
        val e = ExitReasons.parse(thor)
        assertEquals(3, e.size)
        assertEquals("", e[0].description)
        assertEquals("Android's low-memory killer closed it", ExitReasons.describe(e[0]) { null })
        assertEquals("it was updated", ExitReasons.describe(e[1]) { null })
        assertEquals("it was killed (signal 9)", ExitReasons.describe(e[2]) { null })
    }
}
