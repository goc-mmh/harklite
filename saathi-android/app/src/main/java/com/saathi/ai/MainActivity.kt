package com.saathi.ai

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity(), TextToSpeech.OnInitListener {

    private val BG = Color.parseColor("#0F1115")
    private val PANEL = Color.parseColor("#181B22")
    private val FG = Color.parseColor("#E8E8E8")
    private val ACC = Color.parseColor("#7C5CFF")
    private val MUTED = Color.parseColor("#8A8F98")
    private val ME = Color.parseColor("#9AD1FF")
    private val REQ_SPEECH = 11

    private lateinit var tools: Tools
    private var gemini: Gemini? = null
    private lateinit var logView: TextView
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var mic: Button
    private lateinit var status: TextView
    private lateinit var pcMode: CheckBox
    private var tts: TextToSpeech? = null
    private val worker = Executors.newSingleThreadExecutor()
    private var busy = false
    private val prefs by lazy { getSharedPreferences("saathi", Context.MODE_PRIVATE) }
    private val log = SpannableStringBuilder()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = BG
        tools = Tools(this)
        tts = TextToSpeech(this, this)
        setContentView(buildUi())
        requestPermissions(arrayOf(Manifest.permission.CALL_PHONE, Manifest.permission.READ_CONTACTS), 5)
        write(null, "Namaste! Main Saathi hoon. ${tools.count} tools taiyaar hain. Mic dabakar Hindi ya English mein boliye. " +
                "Udaharan: 'Papa ko call karo', 'subah 6 baje ka alarm', 'torch jalao', 'Saharsa ka mausam', " +
                "'PC par notepad kholo'.", MUTED)
        if (prefs.getString("api_key", "").isNullOrBlank()) settings()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun btn(text: String, bg: Int, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply { setColor(bg); cornerRadius = dp(10).toFloat() }
        setPadding(dp(14), dp(8), dp(14), dp(8))
        setOnClickListener { onClick() }
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(TextView(this).apply {
            text = "Saathi AI"; textSize = 22f; setTextColor(FG); typeface = Typeface.DEFAULT_BOLD
        })
        status = TextView(this).apply { text = "  Taiyaar"; setTextColor(MUTED); textSize = 13f }
        top.addView(status, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(btn("Naya", PANEL) { gemini?.reset(); write(null, "— naya chat —", MUTED) })
        top.addView(View(this), LinearLayout.LayoutParams(dp(6), 1))
        top.addView(btn("⚙", PANEL) { settings() })
        root.addView(top)

        pcMode = CheckBox(this).apply {
            text = "Sab kuch PC ko bhejo (PC mode)"
            setTextColor(MUTED)
            isChecked = prefs.getBoolean("pc_mode", false)
            setOnCheckedChangeListener { _, c -> prefs.edit().putBoolean("pc_mode", c).apply() }
        }
        root.addView(pcMode)

        logView = TextView(this).apply {
            setTextColor(FG); textSize = 16f; setTextIsSelectable(true)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        scroll = ScrollView(this).apply {
            background = GradientDrawable().apply { setColor(PANEL); cornerRadius = dp(12).toFloat() }
            addView(logView)
        }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(6); bottomMargin = dp(10) })

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        input = EditText(this).apply {
            hint = "Yahan likhein…"; setHintTextColor(MUTED); setTextColor(FG)
            background = GradientDrawable().apply { setColor(PANEL); cornerRadius = dp(10).toFloat() }
            setPadding(dp(12), dp(10), dp(12), dp(10))
            imeOptions = EditorInfo.IME_ACTION_SEND
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_SEND) { sendTyped(); true } else false }
        }
        row.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(View(this), LinearLayout.LayoutParams(dp(6), 1))
        row.addView(btn("➤", PANEL) { sendTyped() })
        root.addView(row)

        mic = btn("🎤  Boliye", ACC) { listen() }.apply { textSize = 18f }
        root.addView(mic, LinearLayout.LayoutParams(-1, dp(58)).apply { topMargin = dp(10) })
        root.addView(btn("⏹ Chup", PANEL) { tts?.stop() }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        return root
    }

    private fun write(who: String?, text: String, color: Int) {
        runOnUiThread {
            val s = log.length
            if (who != null) {
                log.append("$who: ")
                log.setSpan(StyleSpan(Typeface.BOLD), s, log.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            log.append(text).append("\n\n")
            log.setSpan(ForegroundColorSpan(color), s, log.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            logView.text = log
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun setStatus(s: String) = runOnUiThread { status.text = "  $s" }

    // ------------------------------------------------------------------ voice
    override fun onInit(st: Int) {
        if (st == TextToSpeech.SUCCESS) {
            val r = tts?.setLanguage(Locale("hi", "IN"))
            if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) tts?.language = Locale("en", "IN")
        }
    }

    private fun speak(text: String) {
        if (!prefs.getBoolean("speak", true)) return
        val clean = text.replace(Regex("[*#_`>\\[\\]]"), "").take(1500)
        tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "saathi")
    }

    private fun listen() {
        if (busy) return
        tts?.stop()
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Boliye…")
        try {
            startActivityForResult(i, REQ_SPEECH)
        } catch (e: Exception) {
            write(null, "Is phone mein voice typing (Google app) nahi mila. Google app install/update karein.", MUTED)
        }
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
You are Saathi, a friendly voice assistant on the user's Android phone. You can also control the user's Windows PC through the pc_command tool.
- Reply in the user's language (Hindi, English or Hinglish). Keep replies short, 1-3 sentences, no markdown or emojis.
- Use tools to actually do things; chain them when needed.
- If the user talks about the PC / computer / laptop, use pc_command with their instruction.
- For current facts use web_search_results / read_webpage; do not guess.
- Save lasting facts about the user with remember().
- Never claim success if a tool returned ok=false; say what went wrong.
Current date/time: ${SimpleDateFormat("yyyy-MM-dd EEEE hh:mm a", Locale.US).format(Date())}
User's name: ${prefs.getString("user_name", "")}
What you remember about the user:
${tools.memoryText().ifBlank { "(nothing yet)" }}
""".trimIndent()

    private fun brain(): Gemini? {
        val key = prefs.getString("api_key", "")!!.trim()
        if (key.isEmpty()) return null
        var model = prefs.getString("model", "gemini-3.5-flash-lite")!!.trim()
        if (model.isEmpty() || model == "gemini-2.5-flash") { model = "gemini-3.5-flash-lite"; prefs.edit().putString("model", model).apply() }
        if (gemini == null) gemini = Gemini(key, model, ::systemPrompt, tools) { newModel ->
            prefs.edit().putString("model", newModel).apply()
            write(null, "Model badal kar $newModel kar diya.", MUTED)
        }
        return gemini
    }

    private fun handle(text: String, who: String) {
        write(who, text, ME)
        busy = true
        mic.isEnabled = false
        setStatus("Soch raha hoon…")
        worker.execute {
            val reply = try {
                if (pcMode.isChecked) {
                    val r = tools.sendToPc(text)
                    r.optString("reply").ifBlank { r.optString("error", "PC se jawab nahi aaya") }
                } else {
                    val g = brain()
                    if (g == null) "Pehle ⚙ Settings mein Gemini API key daaliye."
                    else g.ask(text) { name -> setStatus("Kaam: $name…") }
                }
            } catch (e: Exception) {
                "Gadbad ho gayi: ${e.message}"
            }
            write("Saathi", reply.ifBlank { "Ho gaya." }, FG)
            speak(reply)
            runOnUiThread { busy = false; mic.isEnabled = true; setStatus("Taiyaar") }
        }
    }

    // --------------------------------------------------------------- settings
    private fun settings() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        fun field(label: String, key: String, def: String = "", secret: Boolean = false): EditText {
            box.addView(TextView(this).apply { text = label; setPadding(0, dp(10), 0, 0) })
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
                gemini = null
                write(null, "Settings save ho gayi.", MUTED)
                if (pc.text.isNotBlank()) worker.execute {
                    val r = try { tools.run("pc_status", org.json.JSONObject()) } catch (e: Exception) { null }
                    write(null, if (r?.optBoolean("ok") == true) "PC jud gaya: ${r.optString("pc")}" else
                        "PC se connect nahi hua. PC par Saathi khula hai? Dono ek hi Wi-Fi par hain? (${r?.optString("error") ?: "no reply"})", MUTED)
                }
            }
            .setNegativeButton("Band", null)
            .show()
    }

    override fun onDestroy() {
        tts?.shutdown()
        super.onDestroy()
    }
}
