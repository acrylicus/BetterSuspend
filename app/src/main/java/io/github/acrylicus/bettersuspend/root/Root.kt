package io.github.acrylicus.bettersuspend.root

import android.content.pm.PackageManager
import android.os.IBinder
import android.os.Parcel
import rikka.shizuku.Shizuku

data class Out(val code: Int, val text: String) {
    val ok get() = code == 0
}

/** A way to run a shell command with root or adb rights. */
interface Backend {
    val label: String
    fun ready(): Boolean
    fun run(cmd: String): Out
}

/**
 * AYN's own root service, the one behind Thor Settings > Run script as Root. Nothing to install
 * and it is there straight after boot. Call format taken from AYN's settings app:
 * transaction 0, [command, wait] in, the command's output as a byte array out.
 */
object PService : Backend {
    override val label = "AYN root service"
    private var works = false

    private fun binder(): IBinder? = try {
        Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java).invoke(null, "PServerBinder") as? IBinder
    } catch (e: Throwable) { null }

    // Only a success is remembered: early in boot the service may not be up yet.
    override fun ready(): Boolean {
        if (!works) works = run("id -u").let { it.ok && it.text.trim() == "0" }
        return works
    }

    /**
     * Why the service can't be used, in plain words, or null if it works. The service only works
     * while SELinux is permissive: AYN gave it no SELinux rules, so with SELinux enforcing apps can
     * neither see it nor call it, and it can't even start a shell. Apps aren't allowed to list
     * services under enforcing either, which is how the two cases are told apart.
     */
    fun problem(): String? {
        if (ready()) return null
        val services = services()
        return when {
            binder() != null -> "The AYN root service is there but didn't run a test command (${run("id -u").text.take(80)})."
            services.isNullOrEmpty() -> "SELinux is enforcing on this Thor, which blocks apps from the AYN root service. " +
                "That's what Force SELinux does; if it's off, try switching it on and off again and restarting."
            "PServerBinder" in services -> "The AYN root service is listed but apps can't open it (SELinux)."
            else -> "This firmware has no AYN root service (PServerBinder). Use Shizuku instead."
        }
    }

    private fun services(): List<String>? = try {
        @Suppress("UNCHECKED_CAST")
        (Class.forName("android.os.ServiceManager").getMethod("listServices").invoke(null) as? Array<String>)?.toList()
    } catch (e: Throwable) { null }

    /** For diagnostics: how many services an app may list (none under enforcing SELinux). */
    fun visibleServices(): String = services()?.let { "${it.size}, PServerBinder ${if ("PServerBinder" in it) "listed" else "not listed"}" } ?: "none"

    override fun run(cmd: String): Out {
        val b = binder() ?: return Out(-1, "AYN root service not found")
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            // The service returns output only, so the exit status rides along on the last line. The
    // newline (not "; }") lets a command end in "&".
            data.writeStringArray(arrayOf("{ $cmd\n} 2>&1; echo __rc=\$?", "true"))
            b.transact(0, data, reply, 0)
            val text = reply.createByteArray()?.let { String(it) } ?: return Out(-1, "no reply")
            val rc = text.substringAfterLast("__rc=", "").trim().toIntOrNull() ?: return Out(-1, text.trim())
            Out(rc, text.substringBeforeLast("__rc=").trim())
        } catch (e: Throwable) {
            Out(-1, e.toString())
        } finally {
            data.recycle()
            reply.recycle()
        }
    }
}

/** Shizuku, running as root or with adb rights. Has to be started again after every reboot. */
object ShizukuBackend : Backend {
    override val label get() = if (uid() == 0) "Shizuku (root)" else "Shizuku (adb)"

    // Shizuku keeps newProcess non-public; it is still the simplest way to run one command.
    private val newProcess by lazy {
        Shizuku::class.java.getDeclaredMethod(
            "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java
        ).apply { isAccessible = true }
    }

    fun running(): Boolean = try { Shizuku.pingBinder() } catch (e: Throwable) { false }
    fun granted(): Boolean = try {
        running() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (e: Throwable) { false }
    private fun uid(): Int = try { Shizuku.getUid() } catch (e: Throwable) { -1 }

    override fun ready(): Boolean = granted()

    override fun run(cmd: String): Out {
        if (!ready()) return Out(-1, "Shizuku not available")
        return try {
            val p = newProcess.invoke(null, arrayOf("sh", "-c", "{ $cmd\n} 2>&1"), null, null) as Process
            val text = p.inputStream.bufferedReader().readText()
            Out(p.waitFor(), text.trim())
        } catch (e: Throwable) {
            Out(-1, e.cause?.toString() ?: e.toString())
        }
    }
}

object Root {
    /** "auto" tries AYN's service first (no setup, up at boot), then Shizuku. */
    fun pick(choice: String): Backend? = when (choice) {
        "pservice" -> PService.takeIf { it.ready() }
        "shizuku" -> ShizukuBackend.takeIf { it.ready() }
        else -> listOf(PService, ShizukuBackend).firstOrNull { it.ready() }
    }
}

/** Shell quoting for one argument. */
fun shq(s: String) = "'" + s.replace("'", "'\\''") + "'"
