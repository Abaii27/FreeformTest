package com.example.freeformtest

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.URLSpan
import android.text.util.Linkify
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Kotak chat AI melayang di sebelah slider volume. */
class AiChat(
    private val context: Context,
    private val openLink: (String) -> Unit,
    private val screenshot: ((String?) -> Unit) -> Unit
) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var root: View? = null
    private var menu: View? = null
    private var input: EditText? = null
    private var image: String? = null
    private var answer = "Halo! Mau tanya apa?"
    private var reply: TextView? = null

    val shown get() = root != null
    private val dark get() = !context.prefs().getBoolean("light", true)
    private val groq get() = context.prefs().getString("ai", "gemini") == "groq"
    private val ink get() = if (dark) -1 else 0xFF1B1F2A.toInt()
    private fun dp(v: Int) = context.dp(v)

    private fun glass(radius: Int) =
        GlassDrawable(dark, dp(radius).toFloat(), context.resources.displayMetrics.density, liquid = true)
            .also { it.opacity = 0.9f }

    private fun icon(text: String, description: String, action: () -> Unit) = TextView(context).apply {
        this.text = text
        textSize = 15f
        gravity = Gravity.CENTER
        setTextColor(ink)
        contentDescription = description
        setOnClickListener { action() }
    }

    private fun params(w: Int, h: Int, x: Int, y: Int, focusable: Boolean) = WindowManager.LayoutParams(
        w, h, x, y, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
            if (focusable) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
    }

    /** area: kotak yang boleh dipakai (sejajar maskot sampai tepi bawah tombol Rekam). */
    @SuppressLint("ClickableViewAccessibility")
    fun show(area: Rect) {
        close()
        val field = EditText(context).apply {
            setSingleLine(true) // teks panjang bergeser ke samping
            textSize = 12f
            hint = "Tanya AI…"
            background = null
            setTextColor(ink)
            setHintTextColor(ink and 0x80FFFFFF.toInt())
        }
        input = field
        val bar = LinearLayout(context).apply {
            background = glass(20)
            gravity = Gravity.CENTER_VERTICAL
            addView(if (groq) icon("文A", "Terjemah") { translate(area) } else icon("⌗", "Tangkap layar") { shoot() }, dp(30), dp(40))
            addView(field, LinearLayout.LayoutParams(0, dp(40), 1f))
            addView(icon("🎤", "Input suara") {
                VoiceActivity.onResult = { field.setText(it) }
                context.startActivity(android.content.Intent(context, VoiceActivity::class.java)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }, dp(28), dp(40))
            addView(icon("➤", "Kirim") { send(field.text.toString()) }.apply { background = glass(17) }, dp(34), dp(34))
        }
        val text = TextView(context).apply {
            textSize = 12f
            setTextColor(ink)
            setPadding(dp(10), dp(6), dp(10), dp(10))
        }
        reply = text
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = glass(18)
            // avatar maskot mini: seolah sedang bicara
            addView(TextView(context).apply {
                this.text = "(•ᴗ•)  " + if (groq) "Groq" else "Gemini"
                textSize = 10f
                setTextColor(ink)
                setPadding(dp(10), dp(7), dp(10), 0)
            })
            addView(ScrollView(context).apply { addView(text) }, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        val column = object : LinearLayout(context) {
            override fun dispatchTouchEvent(e: MotionEvent): Boolean {
                if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) animate().alpha(0.55f).start()
                else if (e.actionMasked == MotionEvent.ACTION_DOWN) animate().alpha(if (field.hasFocus()) 0.86f else 1f).start()
                return super.dispatchTouchEvent(e)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            addView(bar, LinearLayout.LayoutParams(-1, dp(42)))
            addView(box, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(6) })
        }
        // saat mengetik: tetap tampil, hanya semi-transparan
        field.setOnFocusChangeListener { _, focused -> column.animate().alpha(if (focused) 0.86f else 1f).start() }
        wm.addView(column, params(area.width(), area.height(), area.left, area.top, true))
        root = column
        render()
    }

    private fun render() {
        val view = reply ?: return
        val span = SpannableString(answer)
        Linkify.addLinks(span, Linkify.WEB_URLS)
        for (link in span.getSpans(0, span.length, URLSpan::class.java)) {
            val from = span.getSpanStart(link)
            val to = span.getSpanEnd(link)
            span.removeSpan(link)
            span.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) = openLink(link.url)
            }, from, to, 0)
        }
        view.text = span
        view.movementMethod = LinkMovementMethod.getInstance()
    }

    private fun send(prompt: String) {
        if (prompt.isBlank() && image == null) return
        val useGroq = groq
        val picture = image
        image = null
        input?.setText("")
        input?.hint = "Tanya AI…"
        answer = "Sedang berpikir…"
        render()
        Thread {
            val result = AiHelper.ask(context, useGroq, prompt.ifBlank { "Jelaskan gambar ini." }, picture)
            main.post { answer = result; render() }
        }.start()
    }

    private fun shoot() = screenshot { data ->
        image = data
        input?.hint = if (data != null) "Gambar terlampir…" else "Gagal menangkap"
    }

    private fun translate(area: Rect) {
        val pairs = listOf("Indonesia" to "Inggris", "Inggris" to "Indonesia", "Indonesia" to "Jepang", "Jepang" to "Indonesia")
        choose(area.left, area.top + dp(46), area.width(), pairs.map { "${it.first} → ${it.second}" }) { i ->
            val text = input?.text?.toString().orEmpty()
            if (text.isNotBlank()) send("Terjemahkan dari ${pairs[i].first} ke ${pairs[i].second}, jawab hanya hasilnya: $text")
        }
    }

    /** Popup pilihan kecil. */
    fun choose(x: Int, y: Int, width: Int, items: List<String>, onPick: (Int) -> Unit) {
        menu?.let { runCatching { wm.removeView(it) } }
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = glass(18)
        }
        fun dismiss() {
            runCatching { wm.removeView(list) }
            menu = null
        }
        items.forEachIndexed { i, label ->
            list.addView(icon(label, label) { dismiss(); onPick(i) }.apply {
                textSize = 11f
                setPadding(dp(10), dp(8), dp(10), dp(8))
            })
        }
        list.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) dismiss()
            false
        }
        wm.addView(list, params(width, -2, x, y, false))
        menu = list
    }

    fun setVisible(visible: Boolean) {
        root?.visibility = if (visible) View.VISIBLE else View.INVISIBLE
    }

    fun close() {
        menu?.let { runCatching { wm.removeView(it) } }
        root?.let { runCatching { wm.removeView(it) } }
        menu = null
        root = null
    }
}
