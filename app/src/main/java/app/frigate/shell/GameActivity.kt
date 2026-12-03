package app.frigate.shell

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.view.isVisible
import org.json.JSONObject
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * "Who is this?": a calm labelling game, opened from Frigate's menu when the server offers one.
 * One big photo of a person the cameras saw; tap a choice or swipe the photo that way, "Not
 * sure" skips, "Undo" brings the last photo back.
 *
 * Everything household-specific (the names, their colours, which way to swipe) comes from the
 * server's /game/config, so the public app contains no names. Photos and answers go through
 * [Relay] with the user's Frigate login.
 */
class GameActivity : ComponentActivity() {

    /** [doubt]: the answer the server's model is very sure of (or null); answering something
     *  else asks "are you sure?" first. */
    private class Card(val id: String, val image: Bitmap, val doubt: String? = null)

    /** One answer: [dx]/[dy] is the swipe direction (and where the photo flies). */
    private class Choice(val label: String, val text: String, val color: Int, val dx: Int, val dy: Int)

    private lateinit var photo: ImageView
    private lateinit var overlay: TextView
    private lateinit var message: LinearLayout
    private lateinit var messageText: TextView
    private lateinit var messageButton: Button
    private lateinit var progress: ProgressBar
    private lateinit var doneText: TextView
    private lateinit var dirButtons: Map<String, Button>
    private lateinit var notSure: Button
    private lateinit var undoButton: Button

    private val choices = mutableMapOf<String, Choice>() // direction -> choice
    private val notSureChoice = Choice("skip", "", Color.GRAY, 0, 0)
    private val queue = ArrayDeque<Card>()
    private val seen = mutableSetOf<String>()
    private var current: Card? = null
    private var last: Card? = null
    private var loading = false
    private var flying = false
    private val unsaved = mutableListOf<Triple<String, String, Boolean>>() // (photo id, label, doubted) to retry
    private var doubts = listOf<String>() // "are you sure?" lines, from the server
    private var doubtYes = ""
    private var doubtNo = ""
    private var conn: Relay.Conn? = null
    private var demo = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_game)
        photo = findViewById(R.id.game_photo)
        overlay = findViewById(R.id.game_overlay)
        message = findViewById(R.id.game_message)
        messageText = findViewById(R.id.game_message_text)
        messageButton = findViewById(R.id.game_message_button)
        progress = findViewById(R.id.game_progress)
        doneText = findViewById(R.id.game_done)
        photo.clipToOutline = true
        dirButtons = mapOf(
            "left" to findViewById(R.id.game_left), "right" to findViewById(R.id.game_right),
            "up" to findViewById(R.id.game_up), "down" to findViewById(R.id.game_down),
        )
        notSure = findViewById(R.id.game_not_sure)
        undoButton = findViewById(R.id.game_undo)
        findViewById<View>(R.id.game_close).setOnClickListener { finish() }
        notSure.setOnClickListener { choose(notSureChoice) }
        undoButton.setOnClickListener { undo() }
        dirButtons.forEach { (dir, b) -> b.setOnClickListener { choices[dir]?.let(::choose) } }
        setUpSwipe()

        if (BuildConfig.DEBUG && intent.getBooleanExtra("demo", false)) return startDemo()
        conn = Relay.connect(this)
        if (conn == null) return askToLogIn()
        val given = intent.getStringExtra(EXTRA_CONFIG)
        if (given != null) {
            applyConfig(JSONObject(given))
            loadMore()
        } else {
            showMessage(getString(R.string.game_loading), null, spinner = true)
            thread(name = "game-config") {
                val cfg = runCatching { JSONObject(String(Relay.call(conn!!, "/game/config"))) }
                runOnUiThread {
                    cfg.onSuccess { applyConfig(it); loadMore() }.onFailure(::showLoadError)
                }
            }
        }
    }

    private fun applyConfig(cfg: JSONObject) {
        cfg.optString("title").takeIf { it.isNotBlank() }?.let { findViewById<TextView>(R.id.game_title).text = it }
        val lines = cfg.optJSONArray("doubts")
        doubts = (0 until (lines?.length() ?: 0)).map { lines!!.getString(it) }.filter { it.isNotBlank() }
        doubtYes = cfg.optString("doubt_yes").ifBlank { getString(R.string.game_doubt_yes) }
        doubtNo = cfg.optString("doubt_no").ifBlank { getString(R.string.game_doubt_no) }
        val list = cfg.optJSONArray("choices")
        choices.clear()
        for (i in 0 until (list?.length() ?: 0)) {
            val c = list!!.getJSONObject(i)
            val dir = c.optString("dir")
            val (dx, dy) = when (dir) {
                "left" -> -1 to 0
                "right" -> 1 to 0
                "up" -> 0 to -1
                "down" -> 0 to 1
                else -> continue
            }
            val color = runCatching { Color.parseColor(c.optString("color")) }.getOrDefault(Color.DKGRAY)
            choices[dir] = Choice(c.optString("label"), c.optString("text", c.optString("label")), color, dx, dy)
        }
        dirButtons.forEach { (dir, b) ->
            val c = choices[dir]
            b.isVisible = c != null
            if (c != null) {
                b.text = when (dir) {
                    "left" -> "← ${c.text}"
                    "right" -> "${c.text} →"
                    "up" -> "↑ ${c.text}"
                    else -> "↓ ${c.text}"
                }
                b.backgroundTintList = ColorStateList.valueOf(c.color)
            }
        }
    }

    private fun askToLogIn() {
        showMessage(getString(R.string.game_login), getString(R.string.game_open_frigate)) {
            startActivity(Intent(this, MainActivity::class.java))
            finish()
        }
    }

    private fun showLoadError(err: Throwable) {
        if (err is Relay.NotSignedIn) askToLogIn()
        else showMessage(getString(R.string.game_offline), getString(R.string.game_retry)) { loadMore() }
    }

    // ---- network (background threads) ----------------------------------------------
    private fun loadMore() {
        val c = conn ?: return
        if (loading) return
        loading = true
        if (current == null && queue.isEmpty()) showMessage(getString(R.string.game_loading), null, spinner = true)
        thread(name = "game-load") {
            val result = runCatching {
                retryUnsaved(c)
                val json = JSONObject(String(Relay.call(c, "/game/cards?n=12")))
                val list = json.getJSONArray("cards")
                val cards = (0 until list.length()).map { list.getJSONObject(it) }
                    .filter { it.getString("id") !in seen }
                    .mapNotNull { o ->
                        val id = o.getString("id")
                        val doubt = if (o.isNull("doubt")) null else o.optString("doubt").ifBlank { null }
                        val bytes = runCatching { Relay.call(c, "/game/image/" + Uri.encode(id)) }.getOrNull()
                            ?: return@mapNotNull null
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { Card(id, it, doubt) }
                    }
                cards to json.optInt("done", -1)
            }
            runOnUiThread {
                loading = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onSuccess { (cards, done) ->
                    cards.forEach { seen += it.id; queue.addLast(it) }
                    showDone(done)
                    if (current == null) showNext()
                }.onFailure { if (current == null) showLoadError(it) }
            }
        }
    }

    private fun labelBody(id: String, label: String, doubted: Boolean) =
        JSONObject().put("id", id).put("label", label).put("doubted", doubted)

    private fun retryUnsaved(c: Relay.Conn) {
        val pending = synchronized(unsaved) { unsaved.toList().also { unsaved.clear() } }
        for ((id, label, doubted) in pending) {
            runCatching { Relay.call(c, "/game/label", labelBody(id, label, doubted)) }
                .onFailure { synchronized(unsaved) { unsaved += Triple(id, label, doubted) } }
        }
    }

    private fun save(id: String, label: String, doubted: Boolean) {
        val c = conn ?: return // demo mode: nothing is sent anywhere
        thread(name = "game-save") {
            val reply = runCatching { JSONObject(String(Relay.call(c, "/game/label", labelBody(id, label, doubted)))) }
            runOnUiThread {
                reply.onSuccess { showDone(it.optInt("done", -1)) }.onFailure {
                    synchronized(unsaved) { unsaved += Triple(id, label, doubted) }
                    if (!isFinishing) Toast.makeText(this, R.string.game_not_saved, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    /** Debug builds only: pictures copied into the app's files/demo by adb, placeholder choices. */
    private fun startDemo() {
        demo = true
        applyConfig(JSONObject("""{"choices":[
            {"label":"a","text":"Person 1","dir":"left","color":"#C2185B"},
            {"label":"b","text":"Person 2","dir":"right","color":"#1565C0"},
            {"label":"c","text":"Object (no person)","dir":"up","color":"#D84315"},
            {"label":"d","text":"Someone else","dir":"down","color":"#455A64"}],
            "doubts":["Hmm… the camera brain thinks otherwise. Are you sure?"]}"""))
        java.io.File(filesDir, "demo").listFiles().orEmpty().sortedBy { it.name }.forEach { f ->
            BitmapFactory.decodeFile(f.path)?.let { queue.addLast(Card(f.name, it, doubt = "a")) }
        }
        showDone(7)
        showNext()
    }

    // ---- screen ---------------------------------------------------------------------
    private fun showDone(done: Int) {
        if (done > 0) doneText.text = getString(R.string.game_done_fmt, done)
    }

    private fun showMessage(text: String, button: String?, spinner: Boolean = false, onClick: (() -> Unit)? = null) {
        photo.isVisible = false
        overlay.isVisible = false
        message.isVisible = true
        progress.isVisible = spinner
        messageText.text = text
        messageButton.isVisible = button != null
        messageButton.text = button
        messageButton.setOnClickListener { onClick?.invoke() }
        setButtonsEnabled(false)
    }

    private fun setButtonsEnabled(on: Boolean) {
        (dirButtons.values + notSure).forEach { it.isEnabled = on; it.alpha = if (on) 1f else 0.4f }
        undoButton.isEnabled = last != null // only when there is a previous photo to bring back
        undoButton.alpha = if (undoButton.isEnabled) 1f else 0.4f
    }

    private fun showNext() {
        current = queue.removeFirstOrNull()
        val card = current
        if (card == null) {
            if (loading && !demo) showMessage(getString(R.string.game_loading), null, spinner = true)
            else showMessage(getString(R.string.game_all_done), if (demo) null else getString(R.string.game_check_later)) { loadMore() }
            return
        }
        message.isVisible = false
        overlay.isVisible = false
        photo.isVisible = true
        photo.setImageBitmap(card.image)
        photo.translationX = 0f
        photo.translationY = 0f
        photo.rotation = 0f
        photo.alpha = 0f
        photo.scaleX = 0.94f
        photo.scaleY = 0.94f
        photo.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180).start()
        setButtonsEnabled(true)
        if (queue.size < 4 && !demo) loadMore()
    }

    private fun showOverlay(choice: Choice?, strength: Float) {
        if (choice == null || choice === notSureChoice) {
            overlay.isVisible = false
            return
        }
        overlay.isVisible = true
        overlay.text = choice.text
        overlay.backgroundTintList = ColorStateList.valueOf(choice.color)
        overlay.alpha = strength.coerceIn(0.35f, 1f)
    }

    /** Answer for the current photo. If it goes against what the model is very sure of, ask
     *  "are you sure?" first (a playful line from the server, big buttons). */
    private fun choose(choice: Choice) {
        val card = current ?: return
        if (flying) return
        val doubt = card.doubt
        if (choice !== notSureChoice && doubt != null && choice.label != doubt && doubts.isNotEmpty()) {
            confirm(card, choice)
            return
        }
        send(card, choice, doubted = false)
    }

    private fun confirm(card: Card, choice: Choice) {
        flying = true // no other answer while the question is up
        val text = TextView(this).apply {
            text = doubts.random()
            textSize = 24f
            setTextColor(Color.WHITE)
            val pad = (24 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad / 2)
        }
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setView(text)
            .setCancelable(false)
            .setPositiveButton(doubtYes) { _, _ -> flying = false; send(card, choice, doubted = true) }
            .setNegativeButton(doubtNo) { _, _ -> flying = false; settleBack() }
            .show()
        listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE).forEach { which ->
            dialog.getButton(which)?.apply { textSize = 20f; isAllCaps = false }
        }
    }

    /** "Let me look again": the photo returns to the middle, nothing is saved. */
    private fun settleBack() {
        overlay.isVisible = false
        photo.animate().translationX(0f).translationY(0f).rotation(0f).alpha(1f).setDuration(160).start()
    }

    private fun send(card: Card, choice: Choice, doubted: Boolean) {
        if (flying) return
        flying = true
        showOverlay(choice, 1f)
        photo.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        photo.animate()
            .translationX(choice.dx * photo.width * 1.3f)
            .translationY(choice.dy * photo.height * 1.3f)
            .rotation(choice.dx * 18f)
            .alpha(0f)
            .setDuration(if (choice === notSureChoice) 200 else 260)
            .withEndAction {
                flying = false
                if (!demo) save(card.id, choice.label, doubted)
                last = card
                showNext()
            }
            .start()
    }

    private fun undo() {
        val prev = last ?: return
        if (flying) return
        current?.let { queue.addFirst(it) }
        current = null
        last = null
        queue.addFirst(prev)
        showNext() // shows it again; the next answer for it replaces the old one
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setUpSwipe() {
        var downX = 0f
        var downY = 0f
        fun dominant(dx: Float, dy: Float): Pair<Choice?, Float> {
            val fx = abs(dx) / (photo.width.coerceAtLeast(1) * 0.25f)
            val fy = abs(dy) / (photo.height.coerceAtLeast(1) * 0.18f)
            return when {
                fx >= fy && fx > 0.25f -> choices[if (dx < 0) "left" else "right"] to fx
                fy > fx && fy > 0.25f -> choices[if (dy < 0) "up" else "down"] to fy
                else -> null to 0f
            }
        }
        photo.setOnTouchListener { v, e ->
            if (current == null || flying) return@setOnTouchListener false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    v.translationX = dx
                    v.translationY = dy
                    v.rotation = dx / v.width.coerceAtLeast(1) * 14f
                    val (choice, strength) = dominant(dx, dy)
                    showOverlay(choice, strength)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val (choice, strength) = dominant(e.rawX - downX, e.rawY - downY)
                    if (choice != null && strength >= 1f && e.actionMasked == MotionEvent.ACTION_UP) {
                        choose(choice)
                    } else {
                        overlay.isVisible = false
                        v.animate().translationX(0f).translationY(0f).rotation(0f).setDuration(160).start()
                        if (abs(e.rawX - downX) < 10 && abs(e.rawY - downY) < 10) v.performClick()
                    }
                    true
                }
                else -> false
            }
        }
    }

    companion object {
        const val EXTRA_CONFIG = "config"
    }
}
