package io.github.acrylicus.bettersuspend

import android.app.Application
import io.github.acrylicus.bettersuspend.root.PService
import java.io.File

/** Gives the AYN root service backend a private folder for its command scripts and output. */
class BetterSuspendApp : Application() {
    override fun onCreate() {
        super.onCreate()
        PService.workDir = File(cacheDir, "root").apply {
            mkdirs()
            listFiles()?.forEach { it.delete() }  // left over from a process that died mid-command
        }
    }
}
