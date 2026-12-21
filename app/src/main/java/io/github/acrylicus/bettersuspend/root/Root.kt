package io.github.acrylicus.bettersuspend.root

import android.content.pm.PackageManager
import android.os.IBinder
import android.os.Parcel
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import rikka.shizuku.Shizuku

data class Out(val code: Int, val text: String) {
    val ok get() = code == 0
}

/** A way to run a shell command with root or adb rights. */
interface Backend {
    val label: String
    fun ready(): Boolean
    /** The call itself, which blocks for as long as the command (or a stuck service) takes. */
    fun exec(cmd: String): Out
    /** Runs [cmd], giving up after [timeoutS] seconds of the CPU being awake. */
    fun run(cmd: String, timeoutS: Long = Root.TIMEOUT_S): Out = Root.guarded(timeoutS) { exec(cmd) }
}

/**
 * AYN's own root service, the one behind Thor Settings > Run script as Root. Nothing to install
 * and it is there straight after boot. Call format taken from AYN's settings app:
 * transaction 0, [command, wait] in, the command's output (on some firmware only its first line)
 * as a byte array out.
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
        if (!works) works = run("id -u", 10).let { it.ok && it.text.trim() == "0" }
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
            binder() != null -> "The AYN root service is there but didn't run a test command (${run("id -u", 10).text.take(80)})."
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

    /** The app's private folder for command scripts and their output (set by the Application). */
    @Volatile var workDir: File? = null
    private val seq = AtomicLong()
    private val lock = Any()

    /**
     * On many Thors the service returns only the FIRST line of a command's output and silently
     * drops commands longer than about 300 characters (on others it returns everything). So the
     * command goes into a script file in the app's own folder, its output into a file next to it,
     * and the service only runs `sh <script>` and hands back one line: the exit status. One
     * command at a time: overlapping calls have been seen to come back empty.
     */
    override fun exec(cmd: String): Out = synchronized(lock) {
        // it waited behind a stuck command until its caller gave up: running it now, out of the
        // blue, could switch Wi-Fi off under an awake Thor
        if (Root.givenUp()) Out(-1, "given up on before it ran") else runLocked(cmd)
    }

    private fun runLocked(cmd: String): Out {
        val b = binder() ?: return Out(-1, "AYN root service not found")
        val dir = workDir ?: return Out(-1, "No folder for root commands")
        val n = seq.incrementAndGet()
        val script = File(dir, "c$n.sh")
        val out = File(dir, "c$n.out")
        return try {
            // the newline before "}" lets a command end in "&"
            script.writeText("{ $cmd\n} >${out.path} 2>&1\nr=\$?\nchmod 644 ${out.path}\necho __rc=\$r\n")
            script.setReadable(true, false)
            val reply = transact(b, "sh ${script.path}") ?: return Out(-1, "no reply")
            val rc = reply.substringAfter("__rc=", "").lineSequence().firstOrNull()?.trim()?.toIntOrNull()
                ?: return Out(-1, reply.trim().ifEmpty { "no output" })
            Out(rc, runCatching { out.readText() }.getOrDefault("").trim())
        } catch (e: Throwable) {
            Out(-1, e.toString())
        } finally {
            script.delete()
            out.delete()
        }
    }

    private fun transact(b: IBinder, command: String): String? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeStringArray(arrayOf(command, "true"))
            if (!b.transact(0, data, reply, 0)) return null
            reply.createByteArray()?.let { String(it) }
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

    override fun exec(cmd: String): Out {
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
    const val TIMEOUT_S = 60L
    private const val MAX_STUCK = 3
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "root-command").apply { isDaemon = true } }
    private val stuck = AtomicInteger()
    private val current = ThreadLocal<AtomicInteger>()  // the state of the command this side thread runs

    /** On a command's own thread: its caller has stopped waiting, so it must not start now. */
    fun givenUp(): Boolean = current.get()?.get() == 2

    /** Commands given up on that still haven't come back. */
    val stuckCommands: Int get() = stuck.get()

    /**
     * A root command must never hang the caller: the engine does everything on one thread, and a
     * hang there would leave Wi-Fi and the rest switched off after a wake. So the command runs on
     * a side thread and is given up on after [timeoutS] (counted while the CPU is awake; the clock
     * behind it stops in suspend). A command given up on may still finish later, so its result is
     * "unknown", not "failed": callers keep what they meant to put back. With several stuck at
     * once, new ones fail straight away instead of piling up behind them.
     */
    fun guarded(timeoutS: Long = TIMEOUT_S, block: () -> Out): Out {
        if (stuck.get() >= MAX_STUCK) return Out(-1, "root commands aren't answering")
        val state = AtomicInteger(0)  // 0 running, 1 finished, 2 given up on
        val f = pool.submit<Out> {
            current.set(state)
            try { block() } finally { current.remove(); if (!state.compareAndSet(0, 1)) stuck.decrementAndGet() }
        }
        return try {
            f.get(timeoutS, TimeUnit.SECONDS)
        } catch (e: TimeoutException) {
            if (state.compareAndSet(0, 2)) stuck.incrementAndGet()
            Out(-1, "no answer after $timeoutS s")
        } catch (e: Exception) {
            Out(-1, (e.cause ?: e).toString())
        }
    }

    /** "auto" tries AYN's service first (no setup, up at boot), then Shizuku. */
    fun pick(choice: String): Backend? = when (choice) {
        "pservice" -> PService.takeIf { it.ready() }
        "shizuku" -> ShizukuBackend.takeIf { it.ready() }
        else -> listOf(PService, ShizukuBackend).firstOrNull { it.ready() }
    }
}

/** Shell quoting for one argument. */
fun shq(s: String) = "'" + s.replace("'", "'\\''") + "'"
