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
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) SaathiAI/0.1")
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
