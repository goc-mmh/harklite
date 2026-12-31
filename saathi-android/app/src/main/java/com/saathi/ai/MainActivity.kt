package com.saathi.ai

import android.Manifest
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity(), TextToSpeech.OnInitListener {

    private val BG = Color.parseColor("#0B0D13")
    private val PANEL = Color.parseColor("#141826")
    private val AI = Color.parseColor("#1C2233")
    private val FG = Color.parseColor("#EEF0F6")
    private val MUTED = Color.parseColor("#8B93A7")
    private val ACC = Color.parseColor("#7C5CFF")
    private val ACC2 = Color.parseColor("#B44CFD")
    private val PINK = Color.parseColor("#FF5C8A")
    private val GRAD = intArrayOf(Color.parseColor("#5B3CFF"), Color.parseColor("#9B4CFD"), Color.parseColor("#FF5C8A"))
    private val REQ_SPEECH = 11
    private val REQ_MIC = 7

    private lateinit var tools: Tools
    private var gemini: Gemini? = null
    private lateinit var chatBox: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var mic: TextView
    private lateinit var ring1: View
    private lateinit var ring2: View
    private lateinit var status: TextView
    private lateinit var pcChip: TextView
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val worker = Executors.newSingleThreadExecutor()
    private var busy = false
    private var listening = false
    private var recognizer: SpeechRecognizer? = null
    private var partialView: TextView? = null
    private var pulse: AnimatorSet? = null
    private var breathe: ObjectAnimator? = null
    private var utt = 0
    private var firstUtt = true
    private var speakBuf = StringBuilder()
    private val prefs by lazy { getSharedPreferences("saathi", Context.MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = GRAD[0]
        window.navigationBarColor = BG
        tools = Tools(this)
        tools.showImage = { bmp -> runOnUiThread { addImage(bmp) } }
        tts = TextToSpeech(this, this)
        setContentView(buildUi())
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CALL_PHONE,
            Manifest.permission.READ_CONTACTS), 5)
        sys("Namaste! Main Saathi hoon 🙂  ${tools.count} tools taiyaar hain.\nMic dabakar Hindi ya English mein boliye. " +
                "Jaise: 'Papa ko call karo', 'subah 6 baje ka alarm', 'torch jalao', 'Saharsa ka mausam', 'PC ki screen dikhao'.")
        if (prefs.getString("api_key", "").isNullOrBlank()) settings()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun dpf(v: Int) = v * resources.displayMetrics.density

    private fun round(color: Int, r: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dpf(r) }
    private fun circle(color: Int) = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }

    private fun iconBtn(text: String, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        textSize = 18f
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = circle(Color.argb(46, 255, 255, 255))
        setOnClickListener { onClick() }
    }

    // ------------------------------------------------------------------ UI
    private fun buildUi(): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG) }

        // gradient header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, GRAD).apply {
                cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, dpf(28), dpf(28), dpf(28), dpf(28))
            }
            setPadding(dp(18), dp(14), dp(14), dp(18))
            elevation = dpf(6)
        }
        header.addView(TextView(this).apply {
            text = "स"; textSize = 22f; gravity = Gravity.CENTER; setTextColor(GRAD[0]); typeface = Typeface.DEFAULT_BOLD
            background = circle(Color.WHITE)
        }, LinearLayout.LayoutParams(dp(46), dp(46)))
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0) }
        titles.addView(TextView(this).apply { text = "Saathi AI"; textSize = 21f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD })
        status = TextView(this).apply { text = "● Taiyaar"; textSize = 13f; setTextColor(Color.argb(220, 255, 255, 255)) }
        titles.addView(status)
        header.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(iconBtn("✨") { gemini?.reset(); chatBox.removeAllViews(); sys("— naya chat —") }, LinearLayout.LayoutParams(dp(42), dp(42)))
        header.addView(View(this), LinearLayout.LayoutParams(dp(8), 1))
        header.addView(iconBtn("⚙") { settings() }, LinearLayout.LayoutParams(dp(42), dp(42)))
        root.addView(header, LinearLayout.LayoutParams(-1, -2))

        // chat
        chatBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(12), dp(12), dp(12)) }
        scroll = ScrollView(this).apply { addView(chatBox); isFillViewport = true; isVerticalScrollBarEnabled = false }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        // input row
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(4))
        }
        input = EditText(this).apply {
            hint = "Yahan likhiye…"; setHintTextColor(MUTED); setTextColor(FG); textSize = 16f
            background = round(PANEL, 24)
            setPadding(dp(18), dp(12), dp(18), dp(12))
            imeOptions = EditorInfo.IME_ACTION_SEND
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_SEND) { sendTyped(); true } else false }
        }
        row.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(View(this), LinearLayout.LayoutParams(dp(8), 1))
        row.addView(TextView(this).apply {
            text = "➤"; textSize = 20f; gravity = Gravity.CENTER; setTextColor(Color.WHITE); background = circle(ACC)
            setOnClickListener { sendTyped() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        root.addView(row)

        // mic area
        val micRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(2), dp(20), dp(14))
        }
        val stop = TextView(this).apply {
            text = "⏹"; textSize = 18f; gravity = Gravity.CENTER; setTextColor(FG); background = circle(PANEL)
            setOnClickListener { stopSpeaking(); recognizer?.cancel(); if (listening) { listening = false; setState("idle") } }
        }
        micRow.addView(stop, LinearLayout.LayoutParams(dp(52), dp(52)))
        micRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        val frame = FrameLayout(this)
        ring1 = View(this).apply { background = circle(ACC); alpha = 0f }
        ring2 = View(this).apply { background = circle(ACC); alpha = 0f }
        mic = TextView(this).apply {
            text = "🎤"; textSize = 30f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(ACC, ACC2)).apply { shape = GradientDrawable.OVAL }
            elevation = dpf(8)
            setOnClickListener { listen() }
        }
        val c = FrameLayout.LayoutParams(dp(84), dp(84), Gravity.CENTER)
        frame.addView(ring1, FrameLayout.LayoutParams(dp(84), dp(84), Gravity.CENTER))
        frame.addView(ring2, FrameLayout.LayoutParams(dp(84), dp(84), Gravity.CENTER))
        frame.addView(mic, c)
        micRow.addView(frame, LinearLayout.LayoutParams(dp(130), dp(130)))
        micRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        pcChip = TextView(this).apply {
            textSize = 18f; gravity = Gravity.CENTER
            setOnClickListener {
                val on = !prefs.getBoolean("pc_mode", false)
                prefs.edit().putBoolean("pc_mode", on).apply(); paintPcChip()
                Toast.makeText(this@MainActivity, if (on) "PC mode ON: sab kuch PC ko jayega" else "PC mode OFF", Toast.LENGTH_SHORT).show()
            }
        }
        paintPcChip()
        micRow.addView(pcChip, LinearLayout.LayoutParams(dp(52), dp(52)))
        root.addView(micRow)
        return root
    }

    private fun paintPcChip() {
        val on = prefs.getBoolean("pc_mode", false)
        pcChip.text = "💻"
        pcChip.background = circle(if (on) ACC else PANEL)
        pcChip.alpha = if (on) 1f else 0.75f
    }

    private fun scrollEnd() = scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }

    private fun bubble(me: Boolean, text: String, title: String? = null): TextView {
        val maxW = (resources.displayMetrics.widthPixels * 0.80).toInt()
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = if (me) Gravity.END else Gravity.START }
        if (title != null) wrap.addView(TextView(this).apply {
            this.text = title; textSize = 11f; setTextColor(if (me) Color.parseColor("#B9A8FF") else ACC2)
            typeface = Typeface.DEFAULT_BOLD; setPadding(dp(6), 0, dp(6), dp(2))
        })
        val tv = TextView(this).apply {
            this.text = text; textSize = 16f; setTextColor(if (me) Color.WHITE else FG); setTextIsSelectable(true)
            maxWidth = maxW
            setLineSpacing(0f, 1.12f)
            setPadding(dp(16), dp(11), dp(16), dp(11))
            val r = dpf(20); val s = dpf(6)
            background = if (me) GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(ACC, ACC2)).apply {
                cornerRadii = floatArrayOf(r, r, r, r, s, s, r, r)
            } else GradientDrawable().apply { setColor(AI); cornerRadii = floatArrayOf(r, r, r, r, r, r, s, s) }
            setOnLongClickListener {
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Saathi", this.text))
                Toast.makeText(this@MainActivity, "Copy ho gaya", Toast.LENGTH_SHORT).show(); true
            }
        }
        wrap.addView(tv, LinearLayout.LayoutParams(-2, -2))
        chatBox.addView(wrap, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        if (chatBox.childCount > 150) chatBox.removeViewAt(0)
        scrollEnd()
        return tv
    }

    private fun sys(text: String) = runOnUiThread {
        chatBox.addView(TextView(this).apply {
            this.text = text; textSize = 13f; setTextColor(MUTED); gravity = Gravity.CENTER
            setPadding(dp(16), dp(10), dp(16), dp(4))
        }, LinearLayout.LayoutParams(-1, -2))
        scrollEnd()
    }

    private fun write(who: String, text: String, me: Boolean) = runOnUiThread { bubble(me, text, who) }

    private fun addImage(bmp: Bitmap) {
        val iv = ImageView(this).apply {
            setImageBitmap(bmp); adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER
            background = round(AI, 18); clipToOutline = true
        }
        chatBox.addView(TextView(this).apply { text = "💻 PC ki screen"; textSize = 11f; setTextColor(ACC2); setPadding(dp(6), dp(8), 0, dp(2)) })
        chatBox.addView(iv, LinearLayout.LayoutParams(-1, -2))
        scrollEnd()
    }

    // ------------------------------------------------------------ animation
    private fun setState(s: String) {
        runOnUiThread { applyState(s) }
    }

    private fun applyState(s: String) {
        pulse?.cancel(); breathe?.cancel()
        ring1.alpha = 0f; ring2.alpha = 0f; mic.alpha = 1f; mic.scaleX = 1f; mic.scaleY = 1f
        status.text = when (s) {
            "listening" -> "● Sun raha hoon…"; "thinking" -> "● Soch raha hoon…"; "speaking" -> "● Bol raha hoon…"
            else -> "● Taiyaar"
        }
        when (s) {
            "listening", "speaking" -> {
                val col = if (s == "listening") PINK else ACC
                ring1.background = circle(col); ring2.background = circle(col)
                val dur = if (s == "listening") 1100L else 1600L
                fun ringAnim(v: View, delay: Long) = ObjectAnimator.ofPropertyValuesHolder(v,
                    PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.55f),
                    PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.55f),
                    PropertyValuesHolder.ofFloat(View.ALPHA, 0.55f, 0f)).apply {
                    duration = dur; startDelay = delay; repeatCount = ValueAnimator.INFINITE
                }
                pulse = AnimatorSet().apply { playTogether(ringAnim(ring1, 0), ringAnim(ring2, dur / 2)); start() }
                mic.text = if (s == "listening") "⏺" else "🔊"
            }
            "thinking" -> {
                mic.text = "💭"
                breathe = ObjectAnimator.ofFloat(mic, View.ALPHA, 1f, 0.45f).apply {
                    duration = 700; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE; start()
                }
            }
            else -> mic.text = "🎤"
        }
    }

    // ------------------------------------------------------------------ voice out
    override fun onInit(st: Int) {
        if (st != TextToSpeech.SUCCESS) return
        ttsReady = true
        applyVoice()
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) { if (!busy && !listening) setState("speaking") }
            override fun onDone(id: String?) {
                runOnUiThread { if (tts?.isSpeaking != true && !busy && !listening) setState("idle") }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) { runOnUiThread { if (!busy && !listening) setState("idle") } }
        })
    }

    private fun hindiVoices(): List<Voice> = try {
        tts?.voices?.filter {
            it.locale.language == "hi" && !it.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
        }?.sortedWith(compareByDescending<Voice> { it.quality }.thenByDescending { it.isNetworkConnectionRequired }
            .thenBy { it.latency }) ?: emptyList()
    } catch (e: Exception) { emptyList() }

    private fun applyVoice() {
        val t = tts ?: return
        val pref = prefs.getString("tts_voice", "auto")
        val voices = hindiVoices()
        val chosen = voices.firstOrNull { it.name == pref } ?: voices.firstOrNull()
        if (chosen != null) t.voice = chosen
        else {
            val r = t.setLanguage(Locale("hi", "IN"))
            if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) t.language = Locale("en", "IN")
        }
        t.setPitch(prefs.getFloat("tts_pitch", 1.05f))
        t.setSpeechRate(prefs.getFloat("tts_rate", 1.0f))
    }

    private fun clean(t: String) = t.replace(Regex("https?://\\S+"), "").replace(Regex("[*#_`>\\[\\]|~]"), "").trim()

    private fun speakNow(text: String) {
        val s = clean(text)
        if (s.isEmpty() || !prefs.getBoolean("speak", true) || !ttsReady) return
        tts?.speak(s, if (firstUtt) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, "s${utt++}")
        firstUtt = false
    }

    /** Stream ke tukde: poora vaakya bante hi bolna shuru. */
    private fun feedSpeech(delta: String, final: Boolean = false) {
        speakBuf.append(delta)
        val rx = Regex("(.+?[.!?।॥\\n]+)(?=\\s|$)", RegexOption.DOT_MATCHES_ALL)
        var acc = ""
        var pos = 0
        val buf = speakBuf.toString()
        for (m in rx.findAll(buf)) {
            if (m.range.last + 1 == buf.length && !final) break
            acc += m.groupValues[1]; pos = m.range.last + 1
            if (acc.trim().length >= 18) { speakNow(acc); acc = "" }
        }
        var rest = acc + buf.substring(pos)
        if (final && rest.isNotBlank()) { speakNow(rest); rest = "" }
        speakBuf = StringBuilder(rest)
    }

    private fun stopSpeaking() {
        tts?.stop(); speakBuf = StringBuilder(); firstUtt = true
        if (!busy && !listening) setState("idle")
    }

    // ------------------------------------------------------------------ voice in
    private fun listen() {
        if (busy) return
        if (listening) { recognizer?.stopListening(); return }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC); return
        }
        stopSpeaking()
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { listenWithPopup(); return }
        if (recognizer == null) recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply { setRecognitionListener(recListener) }
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        listening = true
        setState("listening")
        try { recognizer?.startListening(i) } catch (e: Exception) { listening = false; setState("idle"); listenWithPopup() }
    }

    private val recListener = object : RecognitionListener {
        override fun onReadyForSpeech(p: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rms: Float) {
            val s = 1f + (rms.coerceIn(0f, 10f) / 10f) * 0.12f
            mic.scaleX = s; mic.scaleY = s
        }
        override fun onBufferReceived(b: ByteArray?) {}
        override fun onEndOfSpeech() { status.text = "● Samajh raha hoon…" }
        override fun onError(error: Int) {
            listening = false
            partialView?.let { (it.parent as? ViewGroup)?.let { p -> chatBox.removeView(p) } }; partialView = null
            setState("idle")
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> status.text = "● Kuch suna nahi, dobara boliye"
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS, SpeechRecognizer.ERROR_CLIENT -> listenWithPopup()
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> status.text = "● Internet nahi mila"
                else -> status.text = "● Mic error ($error)"
            }
        }
        override fun onResults(b: Bundle?) {
            listening = false
            val said = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            partialView?.let { (it.parent as? ViewGroup)?.let { p -> chatBox.removeView(p) } }; partialView = null
            setState("idle")
            if (!said.isNullOrBlank()) handle(said, "Aap 🎤")
        }
        override fun onPartialResults(b: Bundle?) {
            val p = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: return
            if (p.isBlank()) return
            if (partialView == null) partialView = bubble(true, p, "Aap 🎤").apply { alpha = 0.7f } else partialView?.text = p
            scrollEnd()
        }
        override fun onEvent(t: Int, b: Bundle?) {}
    }

    private fun listenWithPopup() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Boliye…")
        try { startActivityForResult(i, REQ_SPEECH) }
        catch (e: Exception) { sys("Is phone mein voice typing (Google app) nahi mila. Google app install/update karein.") }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) listen()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_SPEECH && resultCode == RESULT_OK) {
            val said = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!said.isNullOrBlank()) handle(said, "Aap 🎤")
        }
    }

    private fun sendTyped() {
        val t = input.text.toString().trim()
        if (t.isEmpty() || busy) return
        input.setText("")
        handle(t, "Aap")
    }

    // ------------------------------------------------------------------ brain
    private fun systemPrompt(): String = """
You are Saathi, a warm, friendly voice assistant on the user's Android phone; you can also control their Windows PC with pc_command.
Reply in the user's language (Hindi, English or Hinglish). Keep replies short: 1-2 spoken sentences, no markdown, lists or emojis.
Use tools to actually do things and chain them. If the user means the PC/computer/laptop, use pc_command. Use web tools for current facts; never guess. Save lasting facts with remember(). If a tool returns ok=false, say what failed.
Now: ${SimpleDateFormat("yyyy-MM-dd EEEE hh:mm a", Locale.US).format(Date())}. User: ${prefs.getString("user_name", "")}.
Memory:
${tools.memoryText().ifBlank { "(nothing yet)" }}
""".trimIndent()

    private fun brain(): Gemini? {
        val key = prefs.getString("api_key", "")!!.trim()
        if (key.isEmpty()) return null
        var model = prefs.getString("model", "gemini-3.5-flash-lite")!!.trim()
        if (model.isEmpty() || model == "gemini-2.5-flash") { model = "gemini-3.5-flash-lite"; prefs.edit().putString("model", model).apply() }
        if (gemini == null) gemini = Gemini(key, model, ::systemPrompt, tools) { newModel ->
            prefs.edit().putString("model", newModel).apply()
            sys("Model badal kar $newModel kar diya.")
        }
        return gemini
    }

    private fun handle(text: String, who: String) {
        write(who, text, true)
        busy = true
        setState("thinking")
        firstUtt = true
        speakBuf = StringBuilder()
        var aiView: TextView? = null
        val shown = StringBuilder()
        worker.execute {
            val reply = try {
                if (prefs.getBoolean("pc_mode", false)) {
                    val r = tools.sendToPc(text)
                    r.optString("reply").ifBlank { r.optString("error", "PC se jawab nahi aaya") }
                } else {
                    val g = brain()
                    if (g == null) "Pehle ⚙ Settings mein Gemini API key daaliye."
                    else g.ask(text, onText = { d ->
                        runOnUiThread {
                            shown.append(d)
                            if (aiView == null) { aiView = bubble(false, shown.toString().trimStart(), "Saathi"); setState("speaking") }
                            else { aiView?.text = shown.toString().trimStart(); scrollEnd() }
                            feedSpeech(d)
                        }
                    }, onTool = { name -> runOnUiThread { status.text = "● Kaam: ${name.replace('_', ' ')}…" } })
                }
            } catch (e: Exception) {
                "Gadbad ho gayi: ${e.message}"
            }
            runOnUiThread {
                if (aiView == null) { bubble(false, reply.ifBlank { "Ho gaya ✓" }, "Saathi"); feedSpeech(reply, true) }
                else feedSpeech("", true)
                busy = false
                setState(if (tts?.isSpeaking == true) "speaking" else "idle")
            }
        }
    }

    // --------------------------------------------------------------- settings
    private fun settings() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
        fun label(t: String) = box.addView(TextView(this).apply { text = t; setPadding(0, dp(12), 0, dp(2)); setTextColor(MUTED) })
        fun field(lab: String, key: String, def: String = "", secret: Boolean = false): EditText {
            label(lab)
            return EditText(this).apply {
                setText(prefs.getString(key, def))
                if (secret) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                box.addView(this)
            }
        }
        val key = field("Gemini API key (free: aistudio.google.com → Get API key)", "api_key", secret = true)
        val name = field("Aapka naam", "user_name")
        val model = field("Gemini model", "model", "gemini-3.5-flash-lite")
        val pc = field("PC address (PC app → Phone jodein), jaise 192.168.1.5:8765", "pc_addr")
        val code = field("PC code (6 ank)", "pc_code").apply { inputType = InputType.TYPE_CLASS_NUMBER }

        label("Awaaz (Hindi voice)")
        val voices = hindiVoices()
        val names = listOf("Auto (sabse achhi)") + voices.mapIndexed { i, v ->
            "Awaaz ${i + 1}" + (if (v.isNetworkConnectionRequired) " · online HD" else " · offline") + "  (${v.name})"
        }
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, names)
            val cur = voices.indexOfFirst { it.name == prefs.getString("tts_voice", "auto") }
            setSelection(if (cur >= 0) cur + 1 else 0)
        }
        box.addView(spinner)
        val rateL = TextView(this).apply { setTextColor(MUTED); setPadding(0, dp(12), 0, 0) }
        box.addView(rateL)
        val rate = SeekBar(this).apply { max = 100; progress = ((prefs.getFloat("tts_rate", 1.0f) - 0.5f) * 100).toInt() }
        box.addView(rate)
        val pitchL = TextView(this).apply { setTextColor(MUTED); setPadding(0, dp(12), 0, 0) }
        box.addView(pitchL)
        val pitch = SeekBar(this).apply { max = 60; progress = ((prefs.getFloat("tts_pitch", 1.05f) - 0.7f) * 100).toInt() }
        box.addView(pitch)
        fun labels() {
            rateL.text = "Bolne ki raftaar: ${"%.2f".format(0.5f + rate.progress / 100f)}x"
            pitchL.text = "Awaaz ki pitch: ${"%.2f".format(0.7f + pitch.progress / 100f)}"
        }
        labels()
        val lis = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) = labels()
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        }
        rate.setOnSeekBarChangeListener(lis); pitch.setOnSeekBarChangeListener(lis)
        fun saveVoice() {
            val sel = spinner.selectedItemPosition
            prefs.edit().putString("tts_voice", if (sel <= 0) "auto" else voices[sel - 1].name)
                .putFloat("tts_rate", 0.5f + rate.progress / 100f).putFloat("tts_pitch", 0.7f + pitch.progress / 100f).apply()
            applyVoice()
        }
        box.addView(Button(this).apply {
            text = "🔊 Awaaz suniye"; isAllCaps = false
            setOnClickListener { saveVoice(); firstUtt = true; speakNow("Namaste! Main Saathi hoon. Aaj main aapki kya madad karun?") }
        })
        val speakBox = CheckBox(this).apply { text = "Jawab bolkar sunao"; isChecked = prefs.getBoolean("speak", true) }
        box.addView(speakBox)

        AlertDialog.Builder(this)
            .setTitle("Saathi Settings")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Save") { _, _ ->
                prefs.edit()
                    .putString("api_key", key.text.toString().trim())
                    .putString("user_name", name.text.toString().trim())
                    .putString("model", model.text.toString().trim().ifEmpty { "gemini-3.5-flash-lite" })
                    .putString("pc_addr", pc.text.toString().trim())
                    .putString("pc_code", code.text.toString().trim())
                    .putBoolean("speak", speakBox.isChecked)
                    .apply()
                saveVoice()
                gemini = null
                sys("Settings save ho gayi ✓")
                if (pc.text.isNotBlank()) worker.execute {
                    val r = try { tools.run("pc_status", org.json.JSONObject()) } catch (e: Exception) { null }
                    sys(if (r?.optBoolean("ok") == true) "💻 PC jud gaya: ${r.optString("pc")}" else
                        "PC se connect nahi hua. PC par Saathi khula hai? Dono ek hi Wi-Fi par hain? (${r?.optString("error") ?: "no reply"})")
                }
            }
            .setNegativeButton("Band", null)
            .show()
    }

    override fun onDestroy() {
        recognizer?.destroy()
        tts?.shutdown()
        super.onDestroy()
    }
}
