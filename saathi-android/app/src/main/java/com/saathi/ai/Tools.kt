package com.saathi.ai

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Phone ke tools. Har tool ka naam, description aur parameters Gemini ko jaate hain. */
class Tools(private val act: Activity) {

    private class P(val name: String, val type: String, val desc: String, val required: Boolean = true)
    private class T(val name: String, val desc: String, val params: List<P>, val fn: (JSONObject) -> Any?)

    private val prefs = act.getSharedPreferences("saathi", Context.MODE_PRIVATE)
    /** UI isse PC ka screenshot chat mein dikhata hai. */
    var showImage: (android.graphics.Bitmap) -> Unit = {}
    private var swStart = 0L
    private val swLaps = mutableListOf<Double>()
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun ok(vararg kv: Pair<String, Any?>) = JSONObject().put("ok", true).also { o -> kv.forEach { o.put(it.first, it.second) } }
    private fun fail(msg: String) = JSONObject().put("ok", false).put("error", msg)

    private fun start(i: Intent) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        act.startActivity(i)
    }

    private fun view(url: String) = start(Intent(Intent.ACTION_VIEW, Uri.parse(url)))

    private fun get(url: String, timeout: Int = 15000): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = timeout
        c.readTimeout = timeout
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) SaathiAI/0.2")
        return c.inputStream.bufferedReader(Charsets.UTF_8).readText()
    }

    private fun stripHtml(s: String): String =
        android.text.Html.fromHtml(
            s.replace(Regex("(?is)<(script|style|noscript)[^>]*>.*?</\\1>"), " "),
            android.text.Html.FROM_HTML_MODE_LEGACY
        ).toString().replace(Regex("\\s+"), " ").trim()

    private fun granted(p: String) = act.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    // ------------------------------------------------------------- contacts
    private fun findContacts(name: String): List<Pair<String, String>> {
        if (!granted(Manifest.permission.READ_CONTACTS)) return emptyList()
        val out = mutableListOf<Pair<String, String>>()
        val proj = arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER)
        act.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI, proj,
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?", arrayOf("%$name%"), null
        )?.use { c ->
            while (c.moveToNext() && out.size < 10) out.add(c.getString(0) to c.getString(1))
        }
        return out.distinctBy { it.second.replace(Regex("\\D"), "").takeLast(10) }
    }

    /** Naam ho to contact se number nikaalo. */
    private fun resolveNumber(who: String): Any {
        val digits = who.replace(Regex("[^0-9+]"), "")
        if (digits.replace("+", "").length >= 6) return digits
        val found = findContacts(who)
        return when {
            found.isEmpty() -> fail(if (granted(Manifest.permission.READ_CONTACTS)) "'$who' contacts mein nahi mila" else "Contacts ki permission nahi hai")
            found.size > 1 -> JSONObject().put("ok", false).put("error", "Kai contacts mile, user se poochho kaunsa")
                .put("matches", JSONArray(found.map { "${it.first}: ${it.second}" }))
            else -> found[0].second
        }
    }

    private fun waNumber(n: String): String {
        var d = n.replace(Regex("\\D"), "")
        if (d.length == 10) d = "91$d"
        if (d.startsWith("0") && d.length == 11) d = "91" + d.substring(1)
        return d
    }

    // ---------------------------------------------------------- memory/notes
    private fun arr(key: String) = JSONArray(prefs.getString(key, "[]"))
    private fun save(key: String, a: JSONArray) = prefs.edit().putString(key, a.toString()).apply()

    fun memoryText(): String {
        val a = arr("memory")
        val sb = StringBuilder()
        for (i in maxOf(0, a.length() - 80) until a.length()) sb.append("- ").append(a.getString(i)).append('\n')
        return sb.toString()
    }

    // --------------------------------------------------------------- PC link
    private fun pcAddr(): String = prefs.getString("pc_addr", "")!!.trim().removePrefix("http://").trimEnd('/')
    private fun pcCode(): String = prefs.getString("pc_code", "")!!.trim()

    fun sendToPc(text: String): JSONObject {
        if (pcAddr().isEmpty()) return fail("PC jodha nahi gaya. Settings mein PC address aur code bharein (PC app ke 'Phone jodein' button se milega).")
        val c = URL("http://${pcAddr()}/ask").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 6000
        c.readTimeout = 180000
        c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        c.outputStream.use { it.write(JSONObject().put("token", pcCode()).put("text", text).toString().toByteArray(Charsets.UTF_8)) }
        val code = c.responseCode
        val body = (if (code < 400) c.inputStream else c.errorStream).bufferedReader(Charsets.UTF_8).readText()
        val j = try { JSONObject(body) } catch (e: Exception) { JSONObject().put("ok", false).put("error", body.take(200)) }
        if (code == 403) return fail("PC code galat hai")
        return j
    }

    // ----------------------------------------------------------------- tools
    private val list: List<T> = listOf(
        T("open_app", "Open an installed app on the phone by its name, e.g. WhatsApp, YouTube, Camera, PhonePe, Settings.",
            listOf(P("name", "STRING", "app name"))) { a ->
            val q = a.getString("name").lowercase().trim()
            val pm = act.packageManager
            val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            val match = apps.map { it to it.loadLabel(pm).toString() }
                .filter { it.second.lowercase().contains(q) || q.contains(it.second.lowercase()) }
                .minByOrNull { kotlin.math.abs(it.second.length - q.length) }
                ?: return@T fail("'$q' naam ka app nahi mila")
            start(pm.getLaunchIntentForPackage(match.first.activityInfo.packageName)!!)
            ok("opened" to match.second)
        },
        T("list_apps", "List the names of apps installed on the phone (optionally filtered).",
            listOf(P("filter", "STRING", "part of name, or empty", false))) { a ->
            val f = a.optString("filter").lowercase()
            val pm = act.packageManager
            val names = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .map { it.loadLabel(pm).toString() }.filter { it.lowercase().contains(f) }.sorted().distinct()
            ok("apps" to JSONArray(names.take(150)))
        },
        T("call", "Phone call a number or a contact name (e.g. 'Papa', '9876543210').",
            listOf(P("who", "STRING", "number or contact name"))) { a ->
            val n = resolveNumber(a.getString("who"))
            if (n is JSONObject) return@T n
            val direct = granted(Manifest.permission.CALL_PHONE)
            start(Intent(if (direct) Intent.ACTION_CALL else Intent.ACTION_DIAL, Uri.parse("tel:$n")))
            ok("number" to n, "calling" to direct)
        },
        T("find_contact", "Search the phone contacts by name and return numbers.",
            listOf(P("name", "STRING", "contact name"))) { a ->
            if (!granted(Manifest.permission.READ_CONTACTS)) return@T fail("Contacts ki permission nahi hai")
            ok("matches" to JSONArray(findContacts(a.getString("name")).map { "${it.first}: ${it.second}" }))
        },
        T("whatsapp_message", "Open WhatsApp chat with a number or contact name with the message typed in (user taps send).",
            listOf(P("who", "STRING", "number or contact name"), P("message", "STRING", "message text"))) { a ->
            val n = resolveNumber(a.getString("who"))
            if (n is JSONObject) return@T n
            view("https://wa.me/${waNumber(n as String)}?text=${enc(a.getString("message"))}")
            ok("number" to n, "note" to "WhatsApp khul gaya, user Send dabayega")
        },
        T("send_sms", "Open an SMS to a number or contact with the text filled in.",
            listOf(P("who", "STRING", "number or contact name"), P("message", "STRING", "text"))) { a ->
            val n = resolveNumber(a.getString("who"))
            if (n is JSONObject) return@T n
            start(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$n")).putExtra("sms_body", a.getString("message")))
            ok("number" to n)
        },
        T("send_email", "Open an email draft (Gmail) with recipient, subject and body.",
            listOf(P("to", "STRING", "email address"), P("subject", "STRING", "subject"), P("body", "STRING", "body"))) { a ->
            start(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:${a.getString("to")}"))
                .putExtra(Intent.EXTRA_SUBJECT, a.getString("subject")).putExtra(Intent.EXTRA_TEXT, a.getString("body")))
            ok()
        },
        T("open_website", "Open a website/URL in the browser.", listOf(P("url", "STRING", "url"))) { a ->
            var u = a.getString("url"); if (!u.contains("://")) u = "https://$u"
            view(u); ok("url" to u)
        },
        T("google_search", "Open a Google search on the phone for the user to see.", listOf(P("query", "STRING", "query"))) { a ->
            view("https://www.google.com/search?q=${enc(a.getString("query"))}"); ok()
        },
        T("youtube_play", "Play a song/video on YouTube (opens the top result).", listOf(P("query", "STRING", "what to play"))) { a ->
            val q = a.getString("query")
            val id = try {
                Regex("\"videoId\":\"([\\w-]{11})\"").find(get("https://www.youtube.com/results?search_query=${enc(q)}"))?.groupValues?.get(1)
            } catch (e: Exception) { null }
            view(if (id != null) "https://www.youtube.com/watch?v=$id" else "https://www.youtube.com/results?search_query=${enc(q)}")
            ok("video" to id)
        },
        T("open_maps", "Start Google Maps navigation/directions to a place.", listOf(P("destination", "STRING", "place"))) { a ->
            try { start(Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${enc(a.getString("destination"))}"))) }
            catch (e: Exception) { view("https://www.google.com/maps/dir/?api=1&destination=${enc(a.getString("destination"))}") }
            ok()
        },
        T("set_alarm", "Set an alarm on the phone at hour:minute (24h).",
            listOf(P("hour", "INTEGER", "0-23"), P("minute", "INTEGER", "0-59"), P("label", "STRING", "label", false))) { a ->
            start(Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, a.getInt("hour"))
                .putExtra(AlarmClock.EXTRA_MINUTES, a.getInt("minute"))
                .putExtra(AlarmClock.EXTRA_MESSAGE, a.optString("label", "Saathi"))
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true))
            ok()
        },
        T("set_timer", "Start a countdown timer for some minutes.",
            listOf(P("minutes", "NUMBER", "minutes"), P("label", "STRING", "label", false))) { a ->
            start(Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, (a.getDouble("minutes") * 60).toInt())
                .putExtra(AlarmClock.EXTRA_MESSAGE, a.optString("label", "Saathi timer"))
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true))
            ok()
        },
        T("show_alarms", "Open the phone's alarm list.", listOf()) { start(Intent(AlarmClock.ACTION_SHOW_ALARMS)); ok() },
        T("add_calendar_event", "Add an event/reminder to the phone calendar. start like '2027-01-11 10:00'.",
            listOf(P("title", "STRING", "title"), P("start", "STRING", "yyyy-MM-dd HH:mm"), P("duration_minutes", "INTEGER", "length", false))) { a ->
            val t = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).parse(a.getString("start"))!!.time
            start(Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI)
                .putExtra(CalendarContract.Events.TITLE, a.getString("title"))
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, t)
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, t + a.optInt("duration_minutes", 60) * 60000L))
            ok("note" to "Calendar khula, user Save dabayega")
        },
        T("flashlight", "Turn the torch/flashlight on or off.", listOf(P("on", "BOOLEAN", "true = on"))) { a ->
            val cm = act.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
                ?: return@T fail("Torch nahi mila")
            cm.setTorchMode(id, a.getBoolean("on")); ok()
        },
        T("set_volume", "Set media volume percent (0-100).", listOf(P("percent", "INTEGER", "0-100"))) { a ->
            val am = act.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            am.setStreamVolume(AudioManager.STREAM_MUSIC, max * a.getInt("percent").coerceIn(0, 100) / 100, AudioManager.FLAG_SHOW_UI)
            ok()
        },
        T("set_ringer_mode", "Set phone ringer: 'normal', 'vibrate' or 'silent'.", listOf(P("mode", "STRING", "normal/vibrate/silent"))) { a ->
            val am = act.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            try {
                am.ringerMode = when (a.getString("mode").lowercase()) {
                    "silent" -> AudioManager.RINGER_MODE_SILENT; "vibrate" -> AudioManager.RINGER_MODE_VIBRATE
                    else -> AudioManager.RINGER_MODE_NORMAL
                }
                ok()
            } catch (e: SecurityException) {
                start(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                fail("Silent ke liye 'Do Not Disturb access' chahiye, settings khol di hai")
            }
        },
        T("media_control", "Control music: play, pause, next, previous.", listOf(P("action", "STRING", "play/pause/next/previous"))) { a ->
            val am = act.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val k = when (a.getString("action").lowercase()) {
                "next" -> KeyEvent.KEYCODE_MEDIA_NEXT; "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE; "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
                else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            }
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, k)); am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, k)); ok()
        },
        T("battery_status", "Get battery percent and charging state.", listOf()) {
            val bm = act.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            ok("percent" to bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY), "charging" to bm.isCharging)
        },
        T("device_info", "Get phone model, Android version and free storage.", listOf()) {
            val st = android.os.StatFs(android.os.Environment.getDataDirectory().path)
            ok("model" to "${Build.MANUFACTURER} ${Build.MODEL}", "android" to Build.VERSION.RELEASE,
                "free_storage_gb" to st.availableBytes / 1_000_000_000.0)
        },
        T("current_datetime", "Get today's date, day and time.", listOf()) {
            val d = Date()
            ok("date" to SimpleDateFormat("yyyy-MM-dd", Locale.US).format(d), "day" to SimpleDateFormat("EEEE", Locale.US).format(d),
                "time" to SimpleDateFormat("hh:mm a", Locale.US).format(d))
        },
        T("open_settings", "Open a phone settings page: wifi, bluetooth, display, sound, battery, location, apps, hotspot, data, storage, date, language, accessibility, main.",
            listOf(P("page", "STRING", "page name"))) { a ->
            val act2 = when (a.getString("page").lowercase()) {
                "wifi" -> Settings.ACTION_WIFI_SETTINGS; "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
                "display", "brightness" -> Settings.ACTION_DISPLAY_SETTINGS; "sound" -> Settings.ACTION_SOUND_SETTINGS
                "battery" -> Intent.ACTION_POWER_USAGE_SUMMARY; "location", "gps" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
                "apps" -> Settings.ACTION_APPLICATION_SETTINGS; "hotspot" -> Settings.ACTION_WIRELESS_SETTINGS
                "data", "mobile data" -> Settings.ACTION_DATA_ROAMING_SETTINGS; "storage" -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
                "date", "time" -> Settings.ACTION_DATE_SETTINGS; "language" -> Settings.ACTION_LOCALE_SETTINGS
                "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS; else -> Settings.ACTION_SETTINGS
            }
            start(Intent(act2)); ok()
        },
        T("open_camera", "Open the camera to take a photo (or video if video=true).", listOf(P("video", "BOOLEAN", "video mode", false))) { a ->
            start(Intent(if (a.optBoolean("video")) MediaStore.INTENT_ACTION_VIDEO_CAMERA else MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)); ok()
        },
        T("share_text", "Share text via any app (opens share sheet).", listOf(P("text", "STRING", "text"))) { a ->
            start(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, a.getString("text")), "Share")); ok()
        },
        T("copy_to_clipboard", "Copy text to the clipboard.", listOf(P("text", "STRING", "text"))) { a ->
            act.runOnUiThread {
                (act.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Saathi", a.getString("text")))
            }
            ok()
        },
        T("upi_pay_screen", "Open a UPI app payment screen for a UPI ID and amount (user confirms and enters PIN themselves).",
            listOf(P("upi_id", "STRING", "e.g. name@okaxis"), P("amount", "NUMBER", "rupees"), P("note", "STRING", "note", false))) { a ->
            view("upi://pay?pa=${enc(a.getString("upi_id"))}&am=${a.getDouble("amount")}&cu=INR&tn=${enc(a.optString("note", "Saathi"))}")
            ok("note" to "UPI app khula, payment user khud confirm karega")
        },
        T("web_search_results", "Search the web and return titles, links and snippets (use for current facts: news, results, prices, exam dates).",
            listOf(P("query", "STRING", "query"))) { a ->
            val page = get("https://html.duckduckgo.com/html/?q=${enc(a.getString("query"))}")
            val rx = Regex("class=\"result__a\" href=\"([^\"]+)\"[^>]*>(.*?)</a>.*?class=\"result__snippet\"[^>]*>(.*?)</a>", RegexOption.DOT_MATCHES_ALL)
            val res = JSONArray()
            rx.findAll(page).take(6).forEach { m ->
                var href = android.text.Html.fromHtml(m.groupValues[1], 0).toString()
                Regex("uddg=([^&]+)").find(href)?.let { href = URLDecoder.decode(it.groupValues[1], "UTF-8") }
                res.put(JSONObject().put("title", stripHtml(m.groupValues[2])).put("url", href).put("snippet", stripHtml(m.groupValues[3])))
            }
            ok("results" to res)
        },
        T("read_webpage", "Download a web page and return its text (first 6000 chars).", listOf(P("url", "STRING", "url"))) { a ->
            var u = a.getString("url"); if (!u.contains("://")) u = "https://$u"
            ok("text" to stripHtml(get(u)).take(6000))
        },
        T("weather", "Current weather and forecast for a city.", listOf(P("city", "STRING", "city"))) { a ->
            val g = JSONObject(get("https://geocoding-api.open-meteo.com/v1/search?count=1&name=${enc(a.getString("city"))}"))
            val r = g.optJSONArray("results")?.optJSONObject(0) ?: return@T fail("City nahi mila")
            val w = JSONObject(get("https://api.open-meteo.com/v1/forecast?latitude=${r.getDouble("latitude")}&longitude=${r.getDouble("longitude")}" +
                    "&current=temperature_2m,relative_humidity_2m,wind_speed_10m,weather_code" +
                    "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max&timezone=auto&forecast_days=2"))
            ok("place" to r.optString("name"), "current" to w.optJSONObject("current"), "daily" to w.optJSONObject("daily"))
        },
        T("news_headlines", "Latest India news headlines, optionally on a topic. language hi or en.",
            listOf(P("topic", "STRING", "topic or empty", false), P("language", "STRING", "hi/en", false))) { a ->
            val hl = if (a.optString("language", "hi").startsWith("en")) "en-IN" else "hi"
            val t = a.optString("topic")
            val url = (if (t.isNotEmpty()) "https://news.google.com/rss/search?q=${enc(t)}&" else "https://news.google.com/rss?") +
                    "hl=$hl&gl=IN&ceid=IN:${hl.take(2)}"
            val titles = Regex("<item>.*?<title>(.*?)</title>", RegexOption.DOT_MATCHES_ALL).findAll(get(url))
                .take(8).map { android.text.Html.fromHtml(it.groupValues[1], 0).toString() }.toList()
            ok("headlines" to JSONArray(titles))
        },
        T("wikipedia_summary", "Short Wikipedia summary of a topic (language en or hi).",
            listOf(P("topic", "STRING", "topic"), P("language", "STRING", "en/hi", false))) { a ->
            val l = if (a.optString("language", "en").startsWith("hi")) "hi" else "en"
            val j = JSONObject(get("https://$l.wikipedia.org/api/rest_v1/page/summary/${enc(a.getString("topic").replace(' ', '_')).replace("+", "%20")}"))
            ok("title" to j.optString("title"), "summary" to j.optString("extract"))
        },
        T("currency_convert", "Convert an amount between currencies at today's rate.",
            listOf(P("amount", "NUMBER", "amount"), P("from", "STRING", "e.g. USD"), P("to", "STRING", "e.g. INR"))) { a ->
            val j = JSONObject(get("https://open.er-api.com/v6/latest/${a.getString("from").uppercase()}"))
            val rate = j.getJSONObject("rates").getDouble(a.getString("to").uppercase())
            ok("result" to Math.round(a.getDouble("amount") * rate * 100) / 100.0, "rate" to rate)
        },
        T("remember", "Save a lasting fact about the user to long-term memory.", listOf(P("fact", "STRING", "fact"))) { a ->
            save("memory", arr("memory").put(a.getString("fact"))); ok()
        },
        T("recall", "Read everything saved in long-term memory.", listOf()) { ok("facts" to arr("memory")) },
        T("forget", "Delete memories containing this text.", listOf(P("text", "STRING", "text"))) { a ->
            val old = arr("memory"); val keep = JSONArray(); val t = a.getString("text").lowercase()
            for (i in 0 until old.length()) if (!old.getString(i).lowercase().contains(t)) keep.put(old.getString(i))
            save("memory", keep); ok("deleted" to old.length() - keep.length())
        },
        T("add_note", "Save a note / to-do item.", listOf(P("note", "STRING", "note"))) { a ->
            save("notes", arr("notes").put(a.getString("note") + "  (" + SimpleDateFormat("dd MMM HH:mm", Locale.US).format(Date()) + ")")); ok()
        },
        T("list_notes", "Show saved notes with numbers.", listOf()) {
            val n = arr("notes"); ok("notes" to JSONArray((0 until n.length()).map { "${it + 1}. ${n.getString(it)}" }))
        },
        T("delete_note", "Delete a note by its number.", listOf(P("number", "INTEGER", "note number"))) { a ->
            val n = arr("notes"); n.remove(a.getInt("number") - 1); save("notes", n); ok()
        },
        // ===================================================== v0.2.0: naye tools
        T("read_clipboard", "Read the text currently copied on the phone clipboard.", listOf()) {
            val latch = java.util.concurrent.CountDownLatch(1)
            var text = ""
            act.runOnUiThread {
                try {
                    val cm = act.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    text = cm.primaryClip?.getItemAt(0)?.coerceToText(act)?.toString() ?: ""
                } catch (e: Exception) { }
                latch.countDown()
            }
            latch.await(3, java.util.concurrent.TimeUnit.SECONDS)
            if (text.isEmpty()) fail("Clipboard khaali hai") else ok("text" to text.take(5000))
        },
        T("translate_text", "Translate text into another language (hindi/hi, english/en, urdu, bengali, maithili, bhojpuri, ...).",
            listOf(P("text", "STRING", "text"), P("to_language", "STRING", "target language"))) { a ->
            val names = mapOf("hindi" to "hi", "english" to "en", "urdu" to "ur", "bengali" to "bn", "bangla" to "bn",
                "tamil" to "ta", "telugu" to "te", "marathi" to "mr", "gujarati" to "gu", "punjabi" to "pa",
                "nepali" to "ne", "maithili" to "mai", "bhojpuri" to "bho", "sanskrit" to "sa", "arabic" to "ar",
                "french" to "fr", "spanish" to "es", "german" to "de", "japanese" to "ja", "chinese" to "zh-CN")
            val tl = a.getString("to_language").lowercase().trim().let { names[it] ?: it }
            try {
                val j = JSONArray(get("https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&dt=t&tl=${enc(tl)}&q=${enc(a.getString("text").take(4500))}"))
                val segs = j.getJSONArray(0)
                val sb = StringBuilder()
                for (i in 0 until segs.length()) segs.optJSONArray(i)?.optString(0)?.let { sb.append(it) }
                ok("translation" to sb.toString())
            } catch (e: Exception) {
                fail("Translate service nahi mila (${e.message}). Translate it yourself instead.")
            }
        },
        T("calculate", "Calculate a math expression exactly, e.g. '1250*12*18/100', 'sqrt(144)+2^10', 'sin(30)'. Supports + - * / ^ % ( ) sqrt sin cos tan log ln abs pi e.",
            listOf(P("expression", "STRING", "expression"))) { a ->
            val v = Calc(a.getString("expression")).parse()
            ok("result" to (if (v == Math.rint(v) && Math.abs(v) < 1e15) v.toLong() else v))
        },
        T("unit_convert", "Convert units: length (km, mile, ft, inch, m, cm), weight (kg, g, lb, quintal), volume (l, ml, gallon), area (acre, hectare, sqft, bigha, katha), speed (km/h, mph), data (mb, gb), time, temperature (c, f, k).",
            listOf(P("value", "NUMBER", "number"), P("from", "STRING", "unit"), P("to", "STRING", "unit"))) { a ->
            unitConvert(a.getDouble("value"), a.getString("from"), a.getString("to"))
        },
        T("define_word", "Dictionary meaning of an English word with an example.", listOf(P("word", "STRING", "word"))) { a ->
            val j = JSONArray(get("https://api.dictionaryapi.dev/api/v2/entries/en/${enc(a.getString("word").trim())}")).getJSONObject(0)
            val ms = j.getJSONArray("meanings"); val out = JSONArray()
            for (i in 0 until minOf(3, ms.length())) {
                val m = ms.getJSONObject(i); val d = m.getJSONArray("definitions").getJSONObject(0)
                out.put(JSONObject().put("type", m.optString("partOfSpeech")).put("meaning", d.optString("definition")).put("example", d.optString("example")))
            }
            ok("word" to j.optString("word"), "meanings" to out)
        },
        T("tell_joke", "Get a random clean joke (you may retell it in Hindi).", listOf()) {
            ok("joke" to JSONObject(get("https://v2.jokeapi.dev/joke/Any?safe-mode&type=single")).optString("joke"))
        },
        T("random_quote", "Get a random motivational quote and its author.", listOf()) {
            val j = JSONArray(get("https://zenquotes.io/api/random")).getJSONObject(0)
            ok("quote" to j.optString("q"), "author" to j.optString("a"))
        },
        T("world_time", "Current local time and date in any city of the world (e.g. Dubai, London, New York).",
            listOf(P("city", "STRING", "city"))) { a ->
            val g = JSONObject(get("https://geocoding-api.open-meteo.com/v1/search?count=1&name=${enc(a.getString("city"))}"))
            val r = g.optJSONArray("results")?.optJSONObject(0) ?: return@T fail("City nahi mila")
            val tz = java.util.TimeZone.getTimeZone(r.getString("timezone"))
            val f = SimpleDateFormat("hh:mm a, EEEE dd MMM yyyy", Locale.US).apply { timeZone = tz }
            ok("place" to "${r.optString("name")}, ${r.optString("country")}", "time" to f.format(Date()), "timezone" to tz.id)
        },
        T("stock_price", "Live share/index price. NSE stocks end with .NS (RELIANCE.NS, TCS.NS); Nifty 50 = ^NSEI, Sensex = ^BSESN, USD/INR = INR=X, gold = GC=F.",
            listOf(P("symbol", "STRING", "symbol"))) { a ->
            val m = JSONObject(get("https://query1.finance.yahoo.com/v8/finance/chart/${enc(a.getString("symbol").trim().uppercase())}"))
                .getJSONObject("chart").getJSONArray("result").getJSONObject(0).getJSONObject("meta")
            val p = m.optDouble("regularMarketPrice"); val prev = m.optDouble("chartPreviousClose")
            ok("symbol" to m.optString("symbol"), "price" to p, "currency" to m.optString("currency"),
                "change_percent" to if (prev > 0) Math.round((p - prev) / prev * 10000) / 100.0 else null)
        },
        T("date_math", "Date calculator. With end_date: days between start_date and end_date. With add_days: the date that many days after start_date. Dates yyyy-MM-dd; empty start_date = today.",
            listOf(P("start_date", "STRING", "yyyy-MM-dd or empty", false), P("add_days", "INTEGER", "days to add", false),
                P("end_date", "STRING", "yyyy-MM-dd", false))) { a ->
            val f = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            val s = a.optString("start_date").trim().let { if (it.isEmpty()) f.parse(f.format(Date()))!! else f.parse(it)!! }
            val e = a.optString("end_date").trim()
            if (e.isNotEmpty()) ok("days" to Math.round((f.parse(e)!!.time - s.time) / 86400000.0))
            else {
                val c = java.util.Calendar.getInstance().apply { time = s; add(java.util.Calendar.DAY_OF_MONTH, a.optInt("add_days", 0)) }
                ok("date" to f.format(c.time), "day" to SimpleDateFormat("EEEE", Locale.US).format(c.time))
            }
        },
        T("random_pick", "Toss a coin ('coin'), roll a dice ('dice') or pick a random number 1..maximum ('number').",
            listOf(P("kind", "STRING", "coin/dice/number"), P("maximum", "INTEGER", "for number", false))) { a ->
            val k = a.getString("kind").lowercase()
            when {
                k.startsWith("coin") -> ok("result" to listOf("Heads (Chit)", "Tails (Pat)").random())
                k.startsWith("dice") -> ok("result" to (1..6).random())
                else -> ok("result" to (1..maxOf(1, a.optInt("maximum", 100))).random())
            }
        },
        T("generate_password", "Generate a strong random password (also copied to the clipboard).",
            listOf(P("length", "INTEGER", "length, default 14", false))) { a ->
            val chars = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789@#\$%&*!?"
            val rnd = java.security.SecureRandom()
            val pw = (1..a.optInt("length", 14).coerceIn(8, 64)).map { chars[rnd.nextInt(chars.length)] }.joinToString("")
            act.runOnUiThread {
                (act.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("password", pw))
            }
            ok("password" to pw, "copied" to true)
        },
        T("ip_info", "Get the phone's public IP and approximate internet location/provider.", listOf()) {
            val j = JSONObject(get("https://ipinfo.io/json", 8000))
            ok("public_ip" to j.optString("ip"), "city" to j.optString("city"), "region" to j.optString("region"), "provider" to j.optString("org"))
        },
        T("network_info", "Check whether the phone is online and on Wi-Fi or mobile data.", listOf()) {
            val cm = act.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            val type = when {
                caps == null -> "offline"
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
                else -> "other"
            }
            ok("connection" to type, "internet" to (caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true))
        },
        T("quick_panel", "Show a quick settings panel to switch Wi-Fi ('wifi'), mobile internet ('internet'), NFC ('nfc') or volume ('volume'). Also use for Bluetooth/location via open_settings.",
            listOf(P("type", "STRING", "wifi/internet/nfc/volume"))) { a ->
            if (Build.VERSION.SDK_INT >= 29) {
                start(Intent(when (a.getString("type").lowercase()) {
                    "wifi" -> Settings.Panel.ACTION_WIFI; "nfc" -> Settings.Panel.ACTION_NFC
                    "volume" -> Settings.Panel.ACTION_VOLUME; else -> Settings.Panel.ACTION_INTERNET_CONNECTIVITY
                }))
            } else start(Intent(if (a.getString("type").lowercase() == "wifi") Settings.ACTION_WIFI_SETTINGS else Settings.ACTION_WIRELESS_SETTINGS))
            ok("note" to "Panel khula, user khud on/off karega")
        },
        T("set_brightness", "Set the screen brightness percent (0-100). Needs 'Modify system settings' permission once.",
            listOf(P("percent", "INTEGER", "0-100"))) { a ->
            if (Build.VERSION.SDK_INT >= 23 && !Settings.System.canWrite(act)) {
                start(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${act.packageName}")))
                return@T fail("Pehli baar 'Modify system settings' ki ijazat chahiye, settings khol di hai. Allow karke dobara boliye.")
            }
            val v = (a.getInt("percent").coerceIn(0, 100) * 255 / 100).coerceAtLeast(5)
            Settings.System.putInt(act.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(act.contentResolver, Settings.System.SCREEN_BRIGHTNESS, v)
            ok()
        },
        T("add_contact", "Open the 'new contact' screen with a name and number filled in (user taps save).",
            listOf(P("name", "STRING", "name"), P("phone", "STRING", "number"))) { a ->
            start(Intent(ContactsContract.Intents.Insert.ACTION).setType(ContactsContract.RawContacts.CONTENT_TYPE)
                .putExtra(ContactsContract.Intents.Insert.NAME, a.getString("name"))
                .putExtra(ContactsContract.Intents.Insert.PHONE, a.getString("phone")))
            ok()
        },
        T("nearby_places", "Show nearby places on Google Maps, e.g. 'petrol pump', 'hospital', 'ATM', 'restaurant'.",
            listOf(P("query", "STRING", "what to find"))) { a ->
            try { start(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${enc(a.getString("query"))}"))) }
            catch (e: Exception) { view("https://www.google.com/maps/search/${enc(a.getString("query") + " near me")}") }
            ok()
        },
        T("youtube_search", "Open YouTube search results for a query.", listOf(P("query", "STRING", "query"))) { a ->
            view("https://www.youtube.com/results?search_query=${enc(a.getString("query"))}"); ok()
        },
        T("spotify_play", "Search and open a song/artist/playlist in Spotify.", listOf(P("query", "STRING", "what to play"))) { a ->
            try { start(Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:${enc(a.getString("query"))}"))) }
            catch (e: Exception) { view("https://open.spotify.com/search/${enc(a.getString("query"))}") }
            ok()
        },
        T("play_music", "Play a song by name in the phone's music app (YouTube Music, Spotify, etc.).", listOf(P("query", "STRING", "song or artist"))) { a ->
            try {
                start(Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).putExtra(android.app.SearchManager.QUERY, a.getString("query"))
                    .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*"))
                ok()
            } catch (e: Exception) { fail("Music app nahi mila, youtube_play use karo") }
        },
        T("open_gallery", "Open the phone's photo gallery.", listOf()) {
            start(Intent(Intent.ACTION_VIEW, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)); ok()
        },
        T("open_play_store", "Search an app in the Play Store (to install it).", listOf(P("app", "STRING", "app name"))) { a ->
            try { start(Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=${enc(a.getString("app"))}"))) }
            catch (e: Exception) { view("https://play.google.com/store/search?q=${enc(a.getString("app"))}&c=apps") }
            ok()
        },
        T("whatsapp_share", "Open WhatsApp's share screen with this text so the user can pick a chat or group.",
            listOf(P("text", "STRING", "text"))) { a ->
            try { start(Intent(Intent.ACTION_SEND).setType("text/plain").setPackage("com.whatsapp").putExtra(Intent.EXTRA_TEXT, a.getString("text"))); ok() }
            catch (e: Exception) { fail("WhatsApp nahi mila") }
        },
        T("pc_screenshot", "Show the user a live screenshot of their PC screen inside this app (PC must be linked).", listOf()) {
            if (pcAddr().isEmpty()) return@T fail("PC jodha nahi gaya")
            val c = URL("http://${pcAddr()}/screenshot?token=${enc(pcCode())}").openConnection() as HttpURLConnection
            c.connectTimeout = 6000; c.readTimeout = 30000
            if (c.responseCode != 200) return@T fail("PC se screenshot nahi mila (code ${c.responseCode})")
            val bmp = android.graphics.BitmapFactory.decodeStream(c.inputStream) ?: return@T fail("Image kharab thi")
            showImage(bmp)
            ok("shown" to true, "note" to "Screenshot app mein dikha diya. Screen ke baare mein jaanne ke liye pc_command('describe the screen') use karo.")
        },
        T("pc_describe_screen", "Ask the linked PC to look at its own screen and answer a question about it (e.g. 'what is open?', 'read the error').",
            listOf(P("question", "STRING", "question about the PC screen"))) { a ->
            sendToPc("Use describe_screen to look at the screen and answer: " + a.getString("question"))
        },
        T("show_timers", "Open the phone's running timers.", listOf()) {
            start(Intent(if (Build.VERSION.SDK_INT >= 26) AlarmClock.ACTION_SHOW_TIMERS else AlarmClock.ACTION_SHOW_ALARMS)); ok()
        },
        T("stopwatch", "Simple stopwatch: 'start', 'lap', 'stop' or 'status'.", listOf(P("action", "STRING", "start/lap/stop/status"))) { a ->
            val now = System.currentTimeMillis()
            val act0 = a.getString("action").lowercase()
            if (act0 == "start" || swStart == 0L) { swStart = now; swLaps.clear(); return@T ok("started" to true) }
            val el = (now - swStart) / 100 / 10.0
            if (act0 == "lap") swLaps.add(el)
            if (act0 == "stop") swStart = 0L
            ok("elapsed_seconds" to el, "laps" to JSONArray(swLaps))
        },
        T("pc_command", "Send a command to the user's Windows PC (Saathi PC app) over Wi-Fi and get its reply. Use whenever the user mentions the PC/computer/laptop, e.g. 'PC par notepad kholo', 'computer ka volume kam karo', 'PC band karo'.",
            listOf(P("command", "STRING", "the full instruction in the user's words"))) { a -> sendToPc(a.getString("command")) },
        T("pc_status", "Check whether the PC is connected and reachable.", listOf()) {
            if (pcAddr().isEmpty()) return@T fail("PC jodha nahi gaya")
            JSONObject(get("http://${pcAddr()}/ping?token=${enc(pcCode())}", 5000))
        },
    )

    private val byName = list.associateBy { it.name }
    val count get() = list.size

    fun declarations(): JSONArray {
        val a = JSONArray()
        for (t in list) {
            val d = JSONObject().put("name", t.name).put("description", t.desc)
            if (t.params.isNotEmpty()) {
                val props = JSONObject()
                val req = JSONArray()
                for (p in t.params) {
                    props.put(p.name, JSONObject().put("type", p.type).put("description", p.desc))
                    if (p.required) req.put(p.name)
                }
                d.put("parameters", JSONObject().put("type", "OBJECT").put("properties", props).put("required", req))
            }
            a.put(d)
        }
        return a
    }

    fun run(name: String, args: JSONObject): JSONObject {
        val t = byName[name] ?: return fail("unknown tool $name")
        return when (val r = t.fn(args)) {
            is JSONObject -> r
            null -> ok()
            else -> ok("result" to r)
        }
    }
}

/** Chhota sa calculator parser (bina eval ke). */
class Calc(src: String) {
    private val s = src.lowercase().replace("**", "^").replace("×", "*").replace("÷", "/").replace(",", "").replace(" ", "")
    private var i = 0
    fun parse(): Double {
        val v = expr()
        if (i < s.length) throw IllegalArgumentException("samajh nahi aaya: '${s.substring(i)}'")
        return v
    }
    private fun peek() = if (i < s.length) s[i] else '\u0000'
    private fun expr(): Double {
        var v = term()
        while (true) when (peek()) {
            '+' -> { i++; v += term() }
            '-' -> { i++; v -= term() }
            else -> return v
        }
    }
    private fun term(): Double {
        var v = power()
        while (true) when (peek()) {
            '*' -> { i++; v *= power() }
            '/' -> { i++; v /= power() }
            '%' -> { i++; v %= power() }
            else -> return v
        }
    }
    private fun power(): Double {
        val b = unary()
        if (peek() == '^') { i++; return Math.pow(b, power()) }
        return b
    }
    private fun unary(): Double = when (peek()) {
        '-' -> { i++; -unary() }
        '+' -> { i++; unary() }
        else -> atom()
    }
    private fun atom(): Double {
        if (peek() == '(') {
            i++
            val v = expr()
            if (peek() == ')') i++
            return v
        }
        if (peek().isLetter()) {
            val st = i
            while (peek().isLetter()) i++
            val name = s.substring(st, i)
            if (name == "pi") return Math.PI
            if (name == "e") return Math.E
            val x = unary()
            return when (name) {
                "sqrt" -> Math.sqrt(x); "abs" -> Math.abs(x); "ln" -> Math.log(x); "log" -> Math.log10(x)
                "sin" -> Math.sin(Math.toRadians(x)); "cos" -> Math.cos(Math.toRadians(x)); "tan" -> Math.tan(Math.toRadians(x))
                "round" -> Math.rint(x); "floor" -> Math.floor(x); "ceil" -> Math.ceil(x)
                else -> throw IllegalArgumentException("'$name' function nahi pata")
            }
        }
        val st = i
        while (peek().isDigit() || peek() == '.') i++
        if (st == i) throw IllegalArgumentException("number chahiye tha")
        return s.substring(st, i).toDouble()
    }
}

private val UNITS = mapOf(
    "length" to mapOf("m" to 1.0, "km" to 1000.0, "cm" to 0.01, "mm" to 0.001, "mile" to 1609.344, "yard" to 0.9144, "ft" to 0.3048, "inch" to 0.0254),
    "mass" to mapOf("kg" to 1.0, "g" to 0.001, "mg" to 1e-6, "tonne" to 1000.0, "quintal" to 100.0, "lb" to 0.45359237, "oz" to 0.0283495),
    "volume" to mapOf("l" to 1.0, "ml" to 0.001, "gallon" to 3.785411784, "cup" to 0.24, "m3" to 1000.0),
    "area" to mapOf("m2" to 1.0, "km2" to 1e6, "hectare" to 1e4, "acre" to 4046.8564224, "sqft" to 0.09290304, "katha" to 126.45, "bigha" to 2529.0),
    "speed" to mapOf("m/s" to 1.0, "km/h" to 1 / 3.6, "mph" to 0.44704, "knot" to 0.514444),
    "data" to mapOf("b" to 1.0, "kb" to 1024.0, "mb" to 1048576.0, "gb" to 1073741824.0, "tb" to 1099511627776.0),
    "time" to mapOf("s" to 1.0, "min" to 60.0, "h" to 3600.0, "day" to 86400.0, "week" to 604800.0, "year" to 31557600.0),
)
private val UALIAS = mapOf(
    "meter" to "m", "metre" to "m", "meters" to "m", "kilometer" to "km", "kilometre" to "km", "kms" to "km",
    "centimeter" to "cm", "millimeter" to "mm", "miles" to "mile", "yards" to "yard", "foot" to "ft", "feet" to "ft",
    "inches" to "inch", "in" to "inch", "kilogram" to "kg", "kilo" to "kg", "gram" to "g", "grams" to "g", "ton" to "tonne",
    "pound" to "lb", "pounds" to "lb", "lbs" to "lb", "ounce" to "oz", "litre" to "l", "liter" to "l", "litres" to "l",
    "liters" to "l", "millilitre" to "ml", "milliliter" to "ml", "gallons" to "gallon", "acres" to "acre",
    "square feet" to "sqft", "sq ft" to "sqft", "kmph" to "km/h", "kph" to "km/h", "seconds" to "s", "second" to "s",
    "minute" to "min", "minutes" to "min", "hour" to "h", "hours" to "h", "days" to "day", "weeks" to "week",
    "years" to "year", "celsius" to "c", "fahrenheit" to "f", "kelvin" to "k",
)

fun unitConvert(value: Double, from: String, to: String): JSONObject {
    val f = from.lowercase().trim().let { UALIAS[it] ?: it }
    val t = to.lowercase().trim().let { UALIAS[it] ?: it }
    val temps = setOf("c", "f", "k")
    if (f in temps && t in temps) {
        val c = when (f) { "c" -> value; "f" -> (value - 32) * 5 / 9; else -> value - 273.15 }
        val out = when (t) { "c" -> c; "f" -> c * 9 / 5 + 32; else -> c + 273.15 }
        return JSONObject().put("ok", true).put("result", Math.round(out * 100) / 100.0)
    }
    for ((kind, tab) in UNITS) {
        val a = tab[f]; val b = tab[t]
        if (a != null && b != null) return JSONObject().put("ok", true).put("kind", kind)
            .put("result", Math.round(value * a / b * 1e6) / 1e6)
    }
    return JSONObject().put("ok", false).put("error", "'$from' se '$to' convert nahi kar sakta")
}
