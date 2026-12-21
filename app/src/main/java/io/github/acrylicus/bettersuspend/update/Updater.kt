package io.github.acrylicus.bettersuspend.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.widget.Toast
import io.github.acrylicus.bettersuspend.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Updates from the GitHub releases: newest release, its APK, the APK's SHA-256 (GitHub's asset
 * digest, else the "SHA-256:" line in the release notes) and the same signing key as this app.
 * Installing goes through Android's own installer, which asks the user to confirm.
 */
object Updater {
    private const val LIST = "https://api.github.com/repos/acrylicus/BetterSuspend/releases?per_page=30"
    /** SHA-256 of the certificate the releases are signed with. */
    private const val RELEASE_CERT = "c539c4778339b3055a6092c2eebc579a398b730fb116495ce83c72079684df8f"

    /** One release; [apkUrl] is null when it has no APK named for it (notes only). */
    data class Release(val version: String, val notes: String, val apkUrl: String?, val apkName: String?, val sha256: String?, val date: String)

    private fun parse(o: JSONObject): Release? {
        if (o.optBoolean("draft") || o.optBoolean("prerelease")) return null
        val tag = o.getString("tag_name").removePrefix("v")
        val assets = o.optJSONArray("assets") ?: JSONArray()
        // only the APK named for this release (older ones carried the 0.3.0 APK too)
        val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
            .firstOrNull { it.getString("name").endsWith(".apk") && it.getString("name").contains(tag) }
        val notes = o.optString("body")
        val sha = apk?.optString("digest")?.removePrefix("sha256:")?.takeIf { it.length == 64 }
            ?: Regex("""SHA-256:\s*`?([0-9a-fA-F]{64})""").find(notes)?.groupValues?.get(1)
        return Release(tag, notes, apk?.getString("browser_download_url"), apk?.getString("name"), sha, o.optString("published_at").take(10))
    }

    /** Every release newer than [current], newest first: what an update would bring. */
    fun since(current: String = BuildConfig.VERSION_NAME): List<Release> {
        val a = JSONArray(get(LIST))
        return (0 until a.length()).mapNotNull { parse(a.getJSONObject(it)) }
            .filter { compare(it.version, current) > 0 }
            .sortedWith { x, y -> compare(y.version, x.version) }
    }

    /** The newest installable release, or null. */
    fun latest(): Release? = since("0").firstOrNull { it.apkUrl != null }

    /** Release notes without the download boilerplate at the end (which APK, checksums). */
    fun whatsNew(notes: String): String = notes.lines().takeWhile { l ->
        val t = l.trim()
        !(t.startsWith("**Which APK") || t.startsWith("SHA-256") || t.startsWith("Install over your current version"))
    }.joinToString("\n").trim()

    fun newer(r: Release) = compare(r.version, BuildConfig.VERSION_NAME) > 0

    fun compare(a: String, b: String): Int {
        val x = a.split('.', '-').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.', '-').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = (x.getOrElse(i) { 0 }).compareTo(y.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        return 0
    }

    /**
     * Whether this copy was built and signed as a release. A copy built from the source (a
     * development build) has another key, and Android won't install a release over it: no point
     * in offering one.
     */
    fun official(c: Context): Boolean = runCatching {
        val signers = c.packageManager.getPackageInfo(c.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners
        signers?.any { s -> MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) } == RELEASE_CERT } ?: true
    }.getOrDefault(true)

    /** Downloads and checks the APK; throws with a readable reason if anything doesn't match. */
    fun download(c: Context, r: Release, progress: (Float) -> Unit): File {
        if (!official(c)) error("This copy of BetterSuspend is a development build, so it can't install a published release over itself. " +
            "Uninstall it and install the release, or keep updating it the way it was installed.")
        val url = r.apkUrl ?: error("This release has no APK to install.")
        val sha = r.sha256 ?: error("The release has no checksum, so it can't be verified.")
        val f = File(c.cacheDir, "update.apk")
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true; connectTimeout = 15_000; readTimeout = 30_000
        }
        val total = conn.contentLengthLong
        val md = MessageDigest.getInstance("SHA-256")
        conn.inputStream.use { input ->
            f.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                var done = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    md.update(buf, 0, n)
                    done += n
                    if (total > 0) progress(done.toFloat() / total)
                }
            }
        }
        val got = md.digest().joinToString("") { "%02x".format(it) }
        if (!got.equals(sha, ignoreCase = true)) { f.delete(); error("The download doesn't match its checksum.") }
        val info = c.packageManager.getPackageArchiveInfo(f.path, 0)
        if (info == null || info.packageName != c.packageName) { f.delete(); error("The download isn't BetterSuspend.") }
        if (info.longVersionCode <= BuildConfig.VERSION_CODE) { f.delete(); error("The download isn't newer than this version.") }
        if (!sameSigner(c, f)) { f.delete(); error("The download isn't signed with the same key as this app.") }
        return f
    }

    private fun sameSigner(c: Context, apk: File): Boolean {
        val pm = c.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val mine = pm.getPackageInfo(c.packageName, flags).signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet()
        val theirs = pm.getPackageArchiveInfo(apk.path, flags)?.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet()
        return mine != null && mine == theirs
    }

    fun install(c: Context, apk: File) {
        val installer = c.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            s.openWrite("update.apk", 0, apk.length()).use { out -> apk.inputStream().use { it.copyTo(out) }; s.fsync(out) }
            val pi = PendingIntent.getBroadcast(
                c, id, Intent(c, InstallReceiver::class.java),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            s.commit(pi.intentSender)
        }
    }

    private fun get(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        conn.connectTimeout = 10_000
        conn.readTimeout = 10_000
        return conn.inputStream.bufferedReader().readText()
    }
}

/** Android asks the user to confirm the install; this opens that dialog, or says why it failed. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                (intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))?.let {
                    context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> {}  // done, or cancelled by the user
            else -> {
                val why = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "status $status"
                Toast.makeText(context, "Update not installed: $why", Toast.LENGTH_LONG).show()
            }
        }
    }
}
