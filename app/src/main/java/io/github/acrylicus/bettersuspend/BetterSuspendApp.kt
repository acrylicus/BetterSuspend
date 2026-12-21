package io.github.acrylicus.bettersuspend

import android.app.Application
import io.github.acrylicus.bettersuspend.data.Log
import io.github.acrylicus.bettersuspend.data.Store
import io.github.acrylicus.bettersuspend.root.PService
import java.io.File

/**
 * Gives the AYN root service backend a private folder for its command scripts and output, and
 * leaves a line in the activity log when the app crashes: Android restarts the service by itself,
 * so without it nobody would know.
 */
class BetterSuspendApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching {
                val at = e.stackTrace.firstOrNull { it.className.startsWith(packageName) } ?: e.stackTrace.firstOrNull()
                val store = Store.of(this)
                Log.add(store, "BetterSuspend crashed: ${e.javaClass.simpleName}: ${e.message.orEmpty().take(120)} (${at?.fileName}:${at?.lineNumber})")
                store.prefs.edit().commit()  // written before the process goes
            }
            before?.uncaughtException(thread, e)
        }
        PService.workDir = File(cacheDir, "root").apply {
            mkdirs()
            listFiles()?.forEach { it.delete() }  // left over from a process that died mid-command
        }
    }
}
