package app.frigate.shell

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.io.IOException
import java.net.URL

/**
 * Optional companion service on the Frigate host (blink-relay), HTTPS on port 8091 with
 * Frigate's own certificate (checked against the pin trusted for Frigate) and the user's
 * Frigate login. It offers alert push sign-up and the "Who is this?" labelling game. Nothing
 * about a particular household is built into the app: names and choices come from the server.
 */
object Relay {
    const val PORT = 8091

    class NotSignedIn : IOException()

    class Conn(val base: String, val pin: String?, val login: String)

    /** Null when no server is set or the user isn't logged in to Frigate. */
    fun connect(context: Context): Conn? {
        val prefs = Prefs(context.applicationContext)
        val url = prefs.serverUrl ?: return null
        val server = Uri.parse(url)
        val login = Push.frigateToken(url) ?: return null
        return Conn("https://${server.host}:$PORT", prefs.pinFor(Prefs.hostPort(server)), login)
    }

    /** GET [path], or POST [body] as JSON. Blocking: call it off the main thread. */
    fun call(conn: Conn, path: String, body: JSONObject? = null, timeoutMs: Int = 15_000): ByteArray {
        val c = Tls.open(URL(conn.base + path), conn.pin)
        c.connectTimeout = 8_000
        c.readTimeout = timeoutMs
        c.setRequestProperty("Authorization", "Bearer ${conn.login}")
        if (body != null) {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        try {
            val code = c.responseCode
            if (code == 401) throw NotSignedIn()
            if (code !in 200..299) throw IOException("HTTP $code")
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }
}
