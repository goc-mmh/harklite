package com.saathi.ai

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class GeminiError(val code: Int, msg: String) : Exception(msg)

/**
 * Gemini REST se streaming baat (streamGenerateContent + SSE).
 * Function calling ka loop khud chalata hai; jawab ke tukde aate hi onText ko deta hai.
 */
class Gemini(
    private val key: String,
    private var model: String,
    private val systemPrompt: () -> String,
    private val tools: Tools,
    private val onModelChange: (String) -> Unit = {},
) {
    private val history = mutableListOf<JSONObject>()
    private val decls: JSONArray by lazy { tools.declarations() }
    private var thinkIdx = 0

    @Synchronized
    fun reset() = history.clear()

    private fun thinkingModes(): List<JSONObject?> =
        if (model.contains("gemini-2")) listOf(JSONObject().put("thinkingBudget", 0), null)
        else listOf(JSONObject().put("thinkingLevel", "minimal"), JSONObject().put("thinkingLevel", "low"), null)

    /** SSE stream padho; har part onPart ko. */
    private fun stream(body: JSONObject, onPart: (JSONObject) -> Unit) {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:streamGenerateContent?alt=sse")
        val c = url.openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 20000
        c.readTimeout = 120000
        c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        c.setRequestProperty("x-goog-api-key", key)
        c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val code = c.responseCode
        if (code >= 400) {
            val txt = (c.errorStream ?: c.inputStream).bufferedReader(Charsets.UTF_8).readText()
            val msg = try {
                val t = txt.trim()
                val o = if (t.startsWith("[")) JSONArray(t).getJSONObject(0) else JSONObject(t)
                o.getJSONObject("error").getString("message")
            } catch (e: Exception) { txt.take(300) }
            throw GeminiError(code, msg)
        }
        c.inputStream.bufferedReader(Charsets.UTF_8).use { r ->
            while (true) {
                val line = r.readLine() ?: break
                if (!line.startsWith("data:")) continue
                val j = try { JSONObject(line.substring(5).trim()) } catch (e: Exception) { continue }
                val parts = j.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts") ?: continue
                for (i in 0 until parts.length()) onPart(parts.getJSONObject(i))
            }
        }
    }

    /** Galti theek ho sakti hai to true. */
    private fun recover(e: GeminiError): Boolean {
        val m = Regex("use (?:models/)?(gemini-[\\w.-]+)").find(e.message ?: "")
        if (e.code == 404 && m != null && m.groupValues[1] != model) {
            model = m.groupValues[1]; thinkIdx = 0; onModelChange(model); return true
        }
        // model 'thinking' setting nahi maanta: halki ya bina setting ke
        if (e.code == 400 && thinkIdx < thinkingModes().size - 1) { thinkIdx++; return true }
        return false
    }

    private fun trim() {
        // sirf haal ki baatein rakho (chhota history = tez jawab); shuruaat hamesha saade user text se
        while (history.size > 24) {
            history.removeAt(0)
            while (history.isNotEmpty()) {
                val first = history[0]
                val parts = first.optJSONArray("parts")
                val plainUser = first.optString("role") == "user" && parts != null && parts.length() > 0 &&
                        parts.getJSONObject(0).has("text")
                if (plainUser) break
                history.removeAt(0)
            }
        }
    }

    @Synchronized
    fun ask(userText: String, onText: (String) -> Unit = {}, onTool: (String) -> Unit = {}): String {
        trim()
        val cur = mutableListOf<JSONObject>(
            JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", userText))))
        val full = StringBuilder()
        var steps = 0
        while (steps < 12) {
            steps++
            var parts = JSONArray()
            var calls = mutableListOf<JSONObject>()
            val stepText = StringBuilder()
            var tries = 0
            while (true) {
                parts = JSONArray(); calls = mutableListOf()
                val contents = JSONArray()
                history.forEach { contents.put(it) }
                cur.forEach { contents.put(it) }
                val gen = JSONObject().put("temperature", 0.5)
                thinkingModes()[minOf(thinkIdx, thinkingModes().size - 1)]?.let { gen.put("thinkingConfig", it) }
                val body = JSONObject()
                    .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt()))))
                    .put("contents", contents)
                    .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", decls)))
                    .put("generationConfig", gen)
                try {
                    stream(body) { p ->
                        when {
                            p.has("functionCall") -> { calls.add(p.getJSONObject("functionCall")); parts.put(p) }
                            p.has("text") && !p.optBoolean("thought") -> {
                                val t = p.getString("text")
                                if (t.isNotEmpty() && stepText.isEmpty() && full.isNotBlank()) { full.append(' '); onText(" ") }
                                stepText.append(t); full.append(t); onText(t)
                                val last = if (parts.length() > 0) parts.getJSONObject(parts.length() - 1) else null
                                if (last != null && last.has("text") && !last.has("thoughtSignature") && !p.has("thoughtSignature"))
                                    last.put("text", last.getString("text") + t)
                                else parts.put(JSONObject(p.toString()))
                            }
                            else -> parts.put(p)
                        }
                    }
                    break
                } catch (e: GeminiError) {
                    tries++
                    if (stepText.isNotEmpty() || calls.isNotEmpty() || tries > 3 || !recover(e))
                        throw Exception("Gemini error ${e.code}: ${e.message}")
                }
            }
            if (parts.length() == 0) break
            cur.add(JSONObject().put("role", "model").put("parts", parts))
            if (calls.isEmpty()) break
            val respParts = JSONArray()
            for (fc in calls) {
                val name = fc.getString("name")
                val args = fc.optJSONObject("args") ?: JSONObject()
                onTool(name)
                val out = try { tools.run(name, args) } catch (e: Exception) { JSONObject().put("ok", false).put("error", e.toString()) }
                val fr = JSONObject().put("name", name).put("response", out)
                if (fc.has("id")) fr.put("id", fc.getString("id"))
                respParts.put(JSONObject().put("functionResponse", fr))
            }
            cur.add(JSONObject().put("role", "user").put("parts", respParts))
            if (steps >= 12) full.append(" (Bahut saare steps ho gaye, kaam shayad adhoora hai.)")
        }
        history.addAll(cur)
        return full.toString().trim()
    }
}
