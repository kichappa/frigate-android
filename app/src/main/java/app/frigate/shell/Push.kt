package app.frigate.shell

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.webkit.CookieManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.tasks.Tasks
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import org.json.JSONObject
import java.net.URL
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Alert notifications pushed by the server.
 *
 * blink-relay (on the same host as Frigate) watches Frigate's alerts and sends each one
 * through Firebase Cloud Messaging, e.g. "Person at Porch" (the text is written by the server).
 * Android delivers it over its own always-open Google connection, so this app keeps no
 * connection or timer of its own (no battery cost while idle).
 *
 * The phone signs up with the relay over HTTPS on port 8091, using Frigate's own
 * certificate (the one pinned for Frigate) and the Frigate login cookie, so only signed-in
 * Frigate users receive alerts. Builds without app/google-services.json skip all of this.
 */
object Push {
    private const val TAG = "FrigatePush"
    /** An unrecognised person (the first channel; its id is kept so earlier settings stay). */
    const val CHANNEL = "alerts"
    /** Pushes the server marks level=urgent (e.g. an unrecognised person inside at night):
     *  their own channel with the alarm sound and a long vibration, so they stand out. */
    const val CHANNEL_URGENT = "urgent"
    const val CHANNEL_FAMILY = "family"
    const val CHANNEL_WALL = "wall"
    const val CHANNEL_VEHICLE = "vehicle"
    const val CHANNEL_OTHER = "other"
    /** "A new version of this app is out": pushed by the relay when a new GitHub release appears. */
    const val CHANNEL_APP_UPDATES = "app_updates"
    private const val UPDATE_NOTIFICATION_ID = 0x0fa5e
    private val URGENT_VIBRATION = longArrayOf(0, 600, 250, 600, 250, 900)
    private const val RELAY_PORT = 8091

    /** Ordinary channels, one per kind of alert the server sends ("kind"), so each can have its
     *  own sound in Android's notification settings for this app. */
    private val CHANNELS = listOf(
        Triple(CHANNEL_FAMILY, R.string.push_channel_family, R.string.push_channel_family_desc),
        Triple(CHANNEL, R.string.push_channel, R.string.push_channel_desc),
        Triple(CHANNEL_WALL, R.string.push_channel_wall, R.string.push_channel_wall_desc),
        Triple(CHANNEL_VEHICLE, R.string.push_channel_vehicle, R.string.push_channel_vehicle_desc),
        Triple(CHANNEL_OTHER, R.string.push_channel_other, R.string.push_channel_other_desc),
    )

    fun available(context: Context): Boolean = FirebaseApp.getApps(context).isNotEmpty()

    /** The channel for one push: the server's "kind", or (older servers) its level. */
    fun channelFor(data: Map<String, String>): String = when (data["kind"]) {
        "alarm" -> CHANNEL_URGENT
        "family" -> CHANNEL_FAMILY
        "wall" -> CHANNEL_WALL
        "vehicle" -> CHANNEL_VEHICLE
        "other" -> CHANNEL_OTHER
        "person" -> CHANNEL
        else -> if (data["level"] == "urgent") CHANNEL_URGENT else CHANNEL
    }

    /** Android's notification settings for this app: every alert type, each with its own sound. */
    fun openSoundSettings(context: Context) {
        ensureChannel(context)
        context.startActivity(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        // Creating an existing channel only refreshes its name and description; the user's own
        // sound, vibration and importance choices are kept.
        for ((id, name, desc) in CHANNELS) {
            nm.createNotificationChannel(
                NotificationChannel(id, context.getString(name), NotificationManager.IMPORTANCE_HIGH)
                    .apply { description = context.getString(desc) },
            )
        }
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_APP_UPDATES, context.getString(R.string.push_channel_updates), NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = context.getString(R.string.push_channel_updates_desc) },
        )
        if (nm.getNotificationChannel(CHANNEL_URGENT) == null) {
            val alarm = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_URGENT, context.getString(R.string.push_channel_urgent), NotificationManager.IMPORTANCE_HIGH)
                    .apply {
                        description = context.getString(R.string.push_channel_urgent_desc)
                        setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM), alarm)
                        enableVibration(true)
                        vibrationPattern = URGENT_VIBRATION
                        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    },
            )
        }
    }

    /** Frigate's login cookie for [server], as the WebView stored it; null if signed out. */
    internal fun frigateToken(server: String): String? =
        CookieManager.getInstance().getCookie(server)
            ?.split(";")?.map { it.trim() }
            ?.firstOrNull { it.startsWith("frigate_token=") }
            ?.substringAfter("=")?.takeIf { it.isNotBlank() }

    private fun relayUrl(server: Uri, path: String) = URL("https://${server.host}:$RELAY_PORT$path")

    /** Signs this phone up for alerts (or, with [remove], off). Runs on a background thread. */
    fun register(context: Context, fcmToken: String? = null, remove: Boolean = false) {
        if (!available(context)) return
        val prefs = Prefs(context.applicationContext)
        val server = prefs.serverUrl ?: return
        // Read the login now: on sign-out the cookies are cleared right after this call.
        val jwt = frigateToken(server) ?: return // not signed in yet
        thread(name = "push-register") {
            try {
                val token = fcmToken ?: Tasks.await(FirebaseMessaging.getInstance().token, 30, TimeUnit.SECONDS)
                val uri = Uri.parse(server)
                val conn = Tls.open(relayUrl(uri, "/push/register"), prefs.pinFor(Prefs.hostPort(uri)))
                conn.connectTimeout = 10_000
                conn.readTimeout = 15_000
                conn.requestMethod = if (remove) "DELETE" else "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("Authorization", "Bearer $jwt")
                val body = JSONObject().put("token", token).put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
                Log.i(TAG, "${if (remove) "unregister" else "register"}: HTTP ${conn.responseCode}")
                conn.disconnect()
            } catch (e: Exception) {
                Log.w(TAG, "alert sign-up failed (off the home network?): ${e.message}")
            }
        }
    }

    /** Shows (or quietly updates) the notification for one alert. Called off the main thread. */
    fun show(context: Context, data: Map<String, String>) {
        ensureChannel(context)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        if (data["type"] == "app_update") return showAppUpdate(context, data)
        val reviewId = data["review_id"] ?: return
        // A later push for the same alert (e.g. a name found afterwards) only refreshes a
        // notification that is still showing; one the user already dismissed stays dismissed.
        if (data["update"] == "1") {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm != null && nm.activeNotifications.none { it.id == reviewId.hashCode() }) return
        }
        val prefs = Prefs(context)
        val server = prefs.serverUrl
        val open = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            if (server != null && reviewId != "test") setData(Uri.parse("$server/review?id=${Uri.encode(reviewId)}"))
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val tap = PendingIntent.getActivity(
            context, reviewId.hashCode(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val channel = channelFor(data)
        val urgent = channel == CHANNEL_URGENT
        val builder = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(data["title"] ?: context.getString(R.string.push_channel))
            .setContentText(data["body"])
            .setWhen(data["time"]?.toLongOrNull() ?: System.currentTimeMillis())
            .setShowWhen(true)
            .setCategory(if (urgent) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_EVENT)
            .setPriority(if (urgent) NotificationCompat.PRIORITY_MAX else NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(tap)
            .setOnlyAlertOnce(data["update"] == "1") // a name found later doesn't buzz again
        thumbnail(prefs, server, data["thumb"])?.let { bmp ->
            builder.setLargeIcon(bmp)
                .setStyle(NotificationCompat.BigPictureStyle().bigPicture(bmp).bigLargeIcon(null as Bitmap?))
        }
        NotificationManagerCompat.from(context).notify(reviewId.hashCode(), builder.build())
    }

    /**
     * "Version X is ready": only when X is newer than this build, so a phone that already
     * updated (or a push that arrives twice) shows nothing. Tapping opens the app's own update
     * prompt, which downloads and verifies the release as usual.
     */
    private fun showAppUpdate(context: Context, data: Map<String, String>) {
        val version = data["version"]?.removePrefix("v") ?: return
        if (!Updater.isNewer(version, BuildConfig.VERSION_NAME)) return
        val open = Intent(context, MainActivity::class.java).apply {
            action = MainActivity.ACTION_CHECK_UPDATE
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val tap = PendingIntent.getActivity(
            context, UPDATE_NOTIFICATION_ID, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_APP_UPDATES)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.update_title))
            .setContentText(context.getString(R.string.update_push_body, version))
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(tap)
            .build()
        NotificationManagerCompat.from(context).notify(UPDATE_NOTIFICATION_ID, notification)
    }

    /** The alert's thumbnail from Frigate, when the phone can reach it (home network). */
    private fun thumbnail(prefs: Prefs, server: String?, path: String?): Bitmap? {
        if (server == null || path.isNullOrBlank() || !path.startsWith("/")) return null
        return try {
            val uri = Uri.parse(server)
            val conn = Tls.open(URL(Prefs.origin(uri) + path), prefs.pinFor(Prefs.hostPort(uri)))
            conn.connectTimeout = 4_000
            conn.readTimeout = 4_000
            frigateToken(server)?.let { conn.setRequestProperty("Cookie", "frigate_token=$it") }
            val bmp = if (conn.responseCode == 200) conn.inputStream.use { BitmapFactory.decodeStream(it) } else null
            conn.disconnect()
            bmp
        } catch (e: Exception) {
            Log.i(TAG, "no thumbnail: ${e.message}")
            null
        }
    }
}

/** Receives the pushes. Android starts it only when a message arrives. */
class AlertService : FirebaseMessagingService() {
    override fun onNewToken(token: String) = Push.register(applicationContext, token)

    override fun onMessageReceived(message: RemoteMessage) = Push.show(applicationContext, message.data)
}
