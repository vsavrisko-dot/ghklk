package com.example.aikeyboard

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Виправлення тексту через Claude (Anthropic Messages API, ключ API з console.anthropic.com). */
object ClaudeText {
    private const val ENDPOINT = "https://api.anthropic.com/v1/messages"
    private const val FALLBACK = "claude-haiku-4-5"

    private class Reply(val code: Int, val text: String?)

    fun correct(key: String, model: String, ctx: String, fix: String, wide: Boolean): String? {
        val m = model.ifBlank { "claude-haiku-5-5" }
        var r = call(key, m, ctx, fix, wide)
        // якщо назва моделі недійсна, пробуємо попередню швидку модель
        if ((r.code == 404 || r.code == 400) && m != FALLBACK) r = call(key, FALLBACK, ctx, fix, wide)
        return r.text
    }

    private fun call(key: String, model: String, ctx: String, fix: String, wide: Boolean): Reply {
        val body = JSONObject()
            .put("model", model)
            .put("max_tokens", 600)
            .put("temperature", 0)
            .put("system", GeminiText.system(wide))
            .put(
                "messages", JSONArray().put(
                    JSONObject().put("role", "user").put("content", "<ctx>$ctx</ctx>\n<fix>$fix</fix>")
                )
            )
        val c = URL(ENDPOINT).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 6000
            c.readTimeout = 12000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("x-api-key", key)
            c.setRequestProperty("anthropic-version", "2023-06-01")
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            if (code != 200) return Reply(code, null)
            val txt = c.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
            val parts = JSONObject(txt).optJSONArray("content")
            val sb = StringBuilder()
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    val p = parts.optJSONObject(i) ?: continue
                    if (p.optString("type") == "text") sb.append(p.optString("text"))
                }
            }
            val out = sb.toString().trim().removePrefix("<fix>").removeSuffix("</fix>").trim()
            return Reply(code, out.ifEmpty { null })
        } catch (e: Exception) {
            return Reply(-1, null)
        } finally {
            c.disconnect()
        }
    }
}
