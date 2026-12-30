package com.saathi.ai

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Gemini REST se baat: function calling ka loop khud chalata hai. */
class Gemini(
    private val key: String,
    private var model: String,
    private val systemPrompt: () -> String,
    private val tools: Tools,
    private val onModelChange: (String) -> Unit = {},
) {
    private val history = JSONArray()

    fun reset() {
        while (history.length() > 0) history.remove(0)
    }

    private fun post(body: JSONObject): JSONObject {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
        val c = url.openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 20000
        c.readTimeout = 120000
        c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        c.setRequestProperty("x-goog-api-key", key)
        c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val code = c.responseCode
        val txt = (if (code < 400) c.inputStream else c.errorStream).bufferedReader(Charsets.UTF_8).readText()
        if (code >= 400) {
            val msg = try { JSONObject(txt).getJSONObject("error").getString("message") } catch (e: Exception) { txt.take(300) }
            // purana model band: Google jo naya model bataye, use karke dobara
            val m = Regex("use (?:models/)?(gemini-[\\w.-]+)").find(msg)
            if (code == 404 && m != null && m.groupValues[1] != model) {
                model = m.groupValues[1]
                onModelChange(model)
                return post(body)
            }
            throw Exception("Gemini error $code: $msg")
        }
        return JSONObject(txt)
    }

    private fun trim() {
        // bahut lamba history ho to purana hissa hata do (user turn se shuru hona chahiye)
        while (history.length() > 40) {
            history.remove(0)
            while (history.length() > 0) {
                val first = history.getJSONObject(0)
                val parts = first.optJSONArray("parts")
                val isPlainUser = first.optString("role") == "user" && parts != null &&
                        parts.length() > 0 && parts.getJSONObject(0).has("text")
                if (isPlainUser) break
                history.remove(0)
            }
        }
    }

    @Synchronized
    fun ask(userText: String, onTool: (String) -> Unit = {}): String {
        trim()
        history.put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", userText))))
        repeat(12) {
            val body = JSONObject()
                .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt()))))
                .put("contents", history)
                .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", tools.declarations())))
                .put("generationConfig", JSONObject().put("temperature", 0.4))
            val res = post(body)
            val cands = res.optJSONArray("candidates")
            if (cands == null || cands.length() == 0) return "Koi jawab nahi aaya."
            val content = cands.getJSONObject(0).optJSONObject("content") ?: return "Koi jawab nahi aaya."
            if (!content.has("role")) content.put("role", "model")
            val parts = content.optJSONArray("parts") ?: JSONArray()
            history.put(content)
            val calls = mutableListOf<JSONObject>()
            val sb = StringBuilder()
            for (i in 0 until parts.length()) {
                val p = parts.getJSONObject(i)
                if (p.has("functionCall")) calls.add(p.getJSONObject("functionCall"))
                else if (p.has("text") && !p.optBoolean("thought")) sb.append(p.getString("text"))
            }
            if (calls.isEmpty()) return sb.toString().trim()
            val respParts = JSONArray()
            for (fc in calls) {
                val name = fc.getString("name")
                val args = fc.optJSONObject("args") ?: JSONObject()
                onTool(name)
                val out = try {
                    tools.run(name, args)
                } catch (e: Exception) {
                    JSONObject().put("ok", false).put("error", e.toString())
                }
                respParts.put(JSONObject().put("functionResponse", JSONObject().put("name", name).put("response", out)))
            }
            history.put(JSONObject().put("role", "user").put("parts", respParts))
        }
        return "Bahut saare steps ho gaye, kaam shayad adhoora hai."
    }
}
