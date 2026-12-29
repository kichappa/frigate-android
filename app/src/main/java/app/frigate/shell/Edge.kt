package app.frigate.shell

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import org.json.JSONObject
import java.io.BufferedInputStream
import java.net.URL
import kotlin.concurrent.thread

/**
 * Optional caching edge for recorded video. The Frigate host's companion service (Relay, port 8091)
 * may announce an edge: a second server near the viewer that holds copies of recent footage, plus a
 * short-lived signed token for it. Nothing about it is built into the app: address, certificate pin and
 * token all come from the server after the user's Frigate login.
 *
 * Recorded-video requests (`/vod/…`) are served from the edge only when it answers faster than the Frigate
 * server itself; any edge miss or error falls back to the normal request, so playback never depends on it.
 */
object Edge {
    private class Info(val base: String, val pin: String?, val token: String, val exp: Long, val fetchedAt: Long)

    @Volatile private var info: Info? = null
    @Volatile private var none = 0L          // when the server last said "no edge" (don't ask every request)
    @Volatile private var preferUntil = 0L   // edge judged faster until this time
    @Volatile private var avoidUntil = 0L    // edge judged slower/unreachable until this time

    private fun now() = SystemClock.elapsedRealtime()

    private fun current(context: Context): Info? {
        val i = info
        val wall = System.currentTimeMillis() / 1000
        if (i != null && i.exp - wall > 120) return i
        if (now() - none < 10 * 60_000) return null
        val conn = Relay.connect(context) ?: return null
        return try {
            val o = JSONObject(String(Relay.call(conn, "/edge", timeoutMs = 8_000)))
            if (!o.optBoolean("enabled")) { none = now(); info = null; return null }
            Info(o.getString("edge").trimEnd('/'), o.optString("pin").ifBlank { null },
                o.getString("token"), o.getLong("exp"), now()).also { info = it }
        } catch (e: Exception) {
            Log.w("FrigateEdge", "/edge failed: $e"); none = now(); null
        }
    }

    /** Edge faster than the Frigate server? Measured at most every 5 minutes. */
    private fun worthIt(context: Context, i: Info, server: Uri): Boolean {
        val t = now()
        if (t < preferUntil) return true
        if (t < avoidUntil) return false
        val prefs = Prefs(context.applicationContext)
        var serverMs: Long? = null
        val serverCheck = thread(name = "edge-time-server") {   // both timings at once: the server's takes ~1 s
            serverMs = timeGet(URL("${server.scheme}://${server.encodedAuthority}/api/version"),
                prefs.pinFor(Prefs.hostPort(server)))
        }
        val edgeMs = timeGet(URL("${i.base}/health"), i.pin)
        serverCheck.join(4_500)
        val serverTook = serverMs
        val better = edgeMs != null && (serverTook == null || edgeMs + 40 < serverTook)
        Log.i("FrigateEdge", "edge ${edgeMs}ms vs server ${serverTook}ms -> ${if (better) "edge" else "server"}")
        if (better) preferUntil = t + 5 * 60_000 else avoidUntil = t + 5 * 60_000
        return better
    }

    private fun timeGet(url: URL, pin: String?): Long? = try {
        val start = now()
        val c = Tls.open(url, pin)
        c.connectTimeout = 2_000; c.readTimeout = 2_000
        // Read and close (not disconnect) so the kept-alive connection goes back to the pool.
        try { c.responseCode; (if (c.responseCode < 400) c.inputStream else c.errorStream)?.use { it.readBytes() }; now() - start }
        catch (e: Exception) { c.disconnect(); throw e }
    } catch (e: Exception) { Log.w("FrigateEdge", "timeGet $url: $e"); null }

    @Volatile private var warming = false

    /**
     * Fetch the edge link and measure it in the background as soon as a signed-in page loads, so the
     * first recorded-video request doesn't wait ~3 s for that.
     */
    fun warm(context: Context, server: Uri?) {
        if (server == null || warming) return
        warming = true
        thread(name = "edge-warm") {
            try { current(context)?.let { worthIt(context, it, server) } } catch (e: Exception) {
                Log.w("FrigateEdge", "warm: $e")
            } finally { warming = false }
        }
    }

    /** WebView hook: a response from the edge, or null to let the WebView load from the Frigate server. */
    fun intercept(context: Context, request: WebResourceRequest, server: Uri?): WebResourceResponse? {
        if (server == null || request.method != "GET") return null
        val url = request.url
        if (url.host != server.host || url.port != server.port || !url.path.orEmpty().startsWith("/vod/")) return null
        val i = current(context) ?: return null
        if (!worthIt(context, i, server)) return null
        val query = url.encodedQuery.orEmpty()
        val withToken = if (query.split("&").any { it.startsWith("t=") }) query
            else listOf(query, "t=" + Uri.encode(i.token)).filter { it.isNotEmpty() }.joinToString("&")
        return try {
            val c = Tls.open(URL("${i.base}${url.encodedPath}?$withToken"), i.pin)
            c.connectTimeout = 3_000; c.readTimeout = 20_000
            if (c.responseCode != 200) {
                Log.i("FrigateEdge", "miss ${c.responseCode} ${url.encodedPath}")
                runCatching { c.errorStream?.use { it.readBytes() } }
                return null
            }
            if (BuildConfig.DEBUG) Log.d("FrigateEdge", "hit ${url.encodedPath}")
            val type = (c.contentType ?: "application/octet-stream").substringBefore(";").trim()
            WebResourceResponse(type, null, 200, "OK",
                mapOf("Cache-Control" to "no-store", "Access-Control-Allow-Origin" to "*"),
                BufferedInputStream(c.inputStream, 256 * 1024))
        } catch (e: Exception) {
            Log.w("FrigateEdge", "edge error ${url.encodedPath}: $e")
            avoidUntil = now() + 60_000   // edge trouble: use the Frigate server for a minute
            null
        }
    }
}
