package app.frigate.shell

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.content.IntentCompat
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import android.util.Base64
import java.util.concurrent.Executors

/**
 * Self-update from GitHub Releases: at launch, compare the latest release tag (vX.Y.Z)
 * with this build's version and, if newer, download its .apk asset and hand it to
 * Android's PackageInstaller, which asks the user to confirm the update.
 *
 * Before installing, the downloaded APK must be this same app, a newer version, and signed
 * with exactly the certificate(s) the installed copy is signed with (see [verify]). So a
 * tampered release, or a release asset swapped for someone else's build, is refused here
 * instead of relying on Android's own check alone. The check only compares against the
 * installed app, so it works for anyone's build of this app and any Frigate server.
 * It must also carry a release approval: a fingerprint signature from a pinned approver phone
 * over the APK's hash ([releaseApproved]); the signing key itself never leaves the signing
 * server, so a stolen build machine can't produce an update phones accept.
 */
class Updater(private val context: Context) {

    data class Release(val version: String, val apkUrl: String, val notes: String, val approvalUrl: String?)

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /**
     * Calls [onNewer] on the main thread if the latest release is newer than this build. For a
     * check the user asked for, [onLatest] (already up to date) and [onFailed] report the rest.
     */
    fun check(onNewer: (Release) -> Unit, onLatest: (() -> Unit)? = null, onFailed: (() -> Unit)? = null) {
        val repo = BuildConfig.UPDATE_REPO
        if (repo.isBlank()) {
            onFailed?.let { main.post(it) }
            return
        }
        io.execute {
            try {
                val conn = URL("https://api.github.com/repos/$repo/releases/latest")
                    .openConnection() as HttpURLConnection
                conn.connectTimeout = 10_000
                conn.readTimeout = 10_000
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                conn.setRequestProperty("User-Agent", "FrigateAndroid/${BuildConfig.VERSION_NAME}")
                if (conn.responseCode != 200) {
                    onFailed?.let { main.post(it) }
                    return@execute
                }
                val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                conn.disconnect()

                val version = json.optString("tag_name").removePrefix("v")
                val assets = json.optJSONArray("assets")
                val apk = (0 until (assets?.length() ?: 0)).map { assets!!.getJSONObject(it) }
                    .firstOrNull { it.optString("name").endsWith(".apk") }
                if (apk == null) {
                    onFailed?.let { main.post(it) }
                    return@execute
                }
                val approval = (0 until (assets?.length() ?: 0)).map { assets!!.getJSONObject(it) }
                    .firstOrNull { it.optString("name").endsWith(".approval.json") }
                val release = Release(
                    version = version,
                    apkUrl = apk.getString("browser_download_url"),
                    notes = json.optString("body").trim(),
                    approvalUrl = approval?.optString("browser_download_url"),
                )
                if (isNewer(version, BuildConfig.VERSION_NAME)) main.post { onNewer(release) }
                else onLatest?.let { main.post(it) }
            } catch (_: Exception) {
                // Offline, rate-limited or no releases yet: try again next launch.
                onFailed?.let { main.post(it) }
            }
        }
    }

    /** Downloads the APK to the cache, reporting 0..100 (or -1 if size unknown). */
    fun download(release: Release, onProgress: (Int) -> Unit, onDone: (File) -> Unit, onError: (String) -> Unit) {
        io.execute {
            try {
                val dir = File(context.cacheDir, "updates").apply { mkdirs() }
                dir.listFiles()?.forEach { it.delete() }
                val file = File(dir, "frigate-${release.version}.apk")
                val conn = URL(release.apkUrl).openConnection() as HttpURLConnection
                conn.connectTimeout = 15_000
                conn.readTimeout = 30_000
                conn.instanceFollowRedirects = true
                conn.setRequestProperty("User-Agent", "FrigateAndroid/${BuildConfig.VERSION_NAME}")
                if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
                val total = conn.contentLengthLong
                var done = 0L
                var lastPct = -2
                conn.inputStream.use { input ->
                    file.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            val pct = if (total > 0) (done * 100 / total).toInt() else -1
                            if (pct != lastPct) {
                                lastPct = pct
                                main.post { onProgress(pct) }
                            }
                        }
                    }
                }
                conn.disconnect()
                // The release approval (a phone fingerprint signature over the APK's hash) travels
                // next to the APK; install() refuses the update without a valid one.
                release.approvalUrl?.let { url ->
                    val a = URL(url).openConnection() as HttpURLConnection
                    a.connectTimeout = 15_000
                    a.readTimeout = 15_000
                    a.instanceFollowRedirects = true
                    a.setRequestProperty("User-Agent", "FrigateAndroid/${BuildConfig.VERSION_NAME}")
                    if (a.responseCode in 200..299) {
                        File(dir, file.name + ".approval.json").writeBytes(a.inputStream.use { it.readBytes() })
                    }
                    a.disconnect()
                }
                main.post { onDone(file) }
            } catch (e: Exception) {
                main.post { onError(e.message ?: e.javaClass.simpleName) }
            }
        }
    }

    /**
     * Throws [SecurityException] unless [apk] is this app (same package), a higher versionCode,
     * and signed by the same set of certificates as the installed copy.
     */
    fun verify(apk: File) {
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val update = pm.getPackageArchiveInfo(apk.path, flags)
            ?: throw SecurityException("the download is not a valid app")
        if (update.packageName != context.packageName) throw SecurityException("the download is a different app")
        val installed = pm.getPackageInfo(context.packageName, flags)
        if (update.longVersionCode <= installed.longVersionCode) throw SecurityException("the download is not newer")
        val want = signers(installed)
        if (want.isEmpty() || signers(update) != want) throw SecurityException("the download's signature doesn't match")
        val approval = File(apk.path + ".approval.json")
        if (!approval.exists()) throw SecurityException("the release has no approval")
        if (!releaseApproved(JSONObject(approval.readText()), apk, context.packageName,
                update.longVersionCode, update.versionName ?: "")) {
            throw SecurityException("the release approval doesn't check out")
        }
    }

    private fun signers(info: PackageInfo): Set<String> {
        val si = info.signingInfo ?: return emptySet()
        val certs = if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory?.takeLast(1)?.toTypedArray()
        val sha = MessageDigest.getInstance("SHA-256")
        return certs.orEmpty().map { sha.digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) } }.toSet()
    }

    /** Verifies, then streams the APK into a PackageInstaller session; Android shows the confirm screen. */
    fun install(apk: File) {
        try {
            verify(apk)
        } catch (e: SecurityException) {
            apk.delete()
            throw e
        }
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            session.openWrite("base.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val intent = Intent(context, InstallResultReceiver::class.java)
            val pending = PendingIntent.getBroadcast(
                context,
                sessionId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            session.commit(pending.intentSender)
        }
    }

    companion object {
        /**
         * Public keys (EC P-256, X.509 SubjectPublicKeyInfo) whose fingerprint approval a release
         * needs. Public keys only; a new approving phone is added by a release that an already
         * pinned phone approved.
         */
        val APPROVERS = setOf(
            "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEycjCiScExsDz8EUn2PR7viXL0UY9pHsCSqv3nus2ZavawYbZ+VRKjh6sDGW1ca84k24pMZoKG4oPLnPiOC/Ikg==",
            "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEOnvHMSxykp9VmUSypw9JnHcS1xkmn8HMrgMWLscbdPtomOUm4U/oLpNM0yrVbMfBxh0rMjMD+GaCSUOtWkrvpA==",
            "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEUaU8pcG5FCK01L1y1e3CIhfTJt0b/KsGe+GitpuHHiVKV8RpkQA1obUTDTr0PfnnSvebVzlt3ngrbsCNWkKVVQ==",
            "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEXrlE+fPMHRAIj6RxQXMEPcOIUL50R5Tp35084oKXNtrACI3Ve6BESDHxA6U1pAckOaDXHK3vfbq+8VshOsQsMw==",
        )

        /**
         * The release approval next to an update (`<apk>.approval.json`): a signature by a pinned
         * approver over "kichapps-release-v1|package|code|version|sha256|size|id|created" that
         * names exactly this APK.
         */
        fun releaseApproved(a: JSONObject, apk: File, pkg: String, code: Long, version: String): Boolean = try {
            val msg = a.getString("msg")
            val parts = msg.split("|")
            val sha = sha256(apk)
            parts.size == 8 && parts[0] == "kichapps-release-v1" &&
                parts[1] == pkg && parts[2] == code.toString() && parts[3] == version &&
                parts[4].equals(sha, ignoreCase = true) && parts[5] == apk.length().toString() &&
                a.optString("package") == pkg && a.optLong("code") == code &&
                a.optString("sha256").equals(sha, ignoreCase = true) &&
                a.getString("key") in APPROVERS &&
                Signature.getInstance("SHA256withECDSA").run {
                    initVerify(KeyFactory.getInstance("EC").generatePublic(
                        X509EncodedKeySpec(Base64.decode(a.getString("key"), Base64.DEFAULT))))
                    update(msg.toByteArray(Charsets.UTF_8))
                    verify(Base64.decode(a.getString("sig"), Base64.DEFAULT))
                }
        } catch (_: Exception) {
            false
        }

        private fun sha256(f: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        /** True if dotted version [a] is greater than [b] ("1.10.0" > "1.9.3"). */
        fun isNewer(a: String, b: String): Boolean {
            val x = a.split('.', '-').map { it.toIntOrNull() ?: 0 }
            val y = b.split('.', '-').map { it.toIntOrNull() ?: 0 }
            for (i in 0 until maxOf(x.size, y.size)) {
                val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
                if (d != 0) return d > 0
            }
            return false
        }
    }
}

/** Receives PackageInstaller results; opens Android's confirm screen when it asks. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                    ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> Unit // Android restarts nothing; the user reopens the app.
            PackageInstaller.STATUS_FAILURE_ABORTED -> Unit // user tapped Cancel
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "unknown error"
                Toast.makeText(context, context.getString(R.string.update_failed, msg), Toast.LENGTH_LONG).show()
            }
        }
    }
}
