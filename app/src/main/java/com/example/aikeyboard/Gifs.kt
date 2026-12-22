package com.example.aikeyboard

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class Gif(val id: String, val preview: String, val url: String, val page: String)

/** Пошук GIF через Giphy API (потрібен безкоштовний ключ розробника). */
object GifApi {
    private const val BASE = "https://api.giphy.com/v1/gifs/"

    fun trendingUrl(key: String) = "${BASE}trending?api_key=$key&limit=30&rating=pg-13"

    fun searchUrl(key: String, q: String) =
        "${BASE}search?api_key=$key&q=${URLEncoder.encode(q, "UTF-8")}&limit=30&rating=pg-13&lang=uk"

    fun get(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 15000
        try {
            if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }

    fun parse(bytes: ByteArray): List<Gif> {
        val arr = JSONObject(String(bytes, Charsets.UTF_8)).getJSONArray("data")
        val out = ArrayList<Gif>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val imgs = o.optJSONObject("images") ?: continue
            val prev = (imgs.optJSONObject("fixed_width_small_still")
                ?: imgs.optJSONObject("fixed_width_still"))?.optString("url").orEmpty()
            val send = imgs.optJSONObject("downsized")?.optString("url").orEmpty()
                .ifEmpty { imgs.optJSONObject("original")?.optString("url").orEmpty() }
            if (prev.isEmpty() || send.isEmpty()) continue
            out += Gif(o.optString("id"), prev, send, o.optString("url"))
        }
        return out
    }
}
