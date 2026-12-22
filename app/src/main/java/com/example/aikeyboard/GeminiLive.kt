package com.example.aikeyboard

import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Потокове розпізнавання через Gemini Live API (модель gemini-transcribe-live-1).
 * Аудіо: PCM 16 кГц моно, 16 біт. Callback-и приходять з потоків OkHttp.
 */
class GeminiLive(
    private val apiKey: String,
    private val langTag: String,
    private val vocab: List<String>,
    private val listener: Listener
) {
    interface Listener {
        fun onReady()
        fun onInterim(text: String)
        fun onFinal(text: String)
        fun onError(msg: String, network: Boolean)
        fun onClosed()
    }

    private var ws: WebSocket? = null
    private val lock = Any()
    private var ready = false
    @Volatile private var closedByUs = false
    private val queue = ArrayDeque<String>()

    fun connect() {
        val url = "wss://generativelanguage.googleapis.com/ws/" +
                "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$apiKey"
        ws = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(setupJson())
            }

            override fun onMessage(webSocket: WebSocket, text: String) = handle(text)

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = handle(bytes.utf8())

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (closedByUs) return
                if (code == 1008) {
                    listener.onError(
                        "Gemini відхилив запит: " + reason.ifBlank { "перевірте ключ API" }, false
                    )
                } else listener.onClosed()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (closedByUs) return
                val c = response?.code
                if (c == 400 || c == 401 || c == 403) {
                    listener.onError("Невірний ключ API Gemini або немає доступу ($c)", false)
                } else listener.onError("Немає зв'язку з Gemini", true)
            }
        })
    }

    private fun setupJson(): String {
        val langs = JSONArray()
        if (langTag.isNotEmpty()) langs.put(langTag)
        val transcription = JSONObject().put("languageCodes", langs)
        if (vocab.isNotEmpty()) transcription.put("customVocabulary", JSONArray(vocab.take(100)))
        val setup = JSONObject()
            .put("model", "models/gemini-transcribe-live-1")
            .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("TEXT")))
            .put("inputAudioTranscription", transcription)
        return JSONObject().put("setup", setup).toString()
    }

    private fun handle(msg: String) {
        val o = try { JSONObject(msg) } catch (_: Exception) { return }
        if (o.has("setupComplete")) {
            synchronized(lock) {
                ready = true
                while (queue.isNotEmpty()) ws?.send(queue.removeFirst())
            }
            listener.onReady()
            return
        }
        o.optJSONObject("error")?.let {
            listener.onError(it.optString("message", "Помилка Gemini"), false)
            return
        }
        val sc = o.optJSONObject("serverContent") ?: return
        sc.optJSONObject("interimInputTranscription")?.optString("text", "")?.let {
            if (it.isNotEmpty()) listener.onInterim(it)
        }
        sc.optJSONObject("inputTranscription")?.let { listener.onFinal(it.optString("text", "")) }
    }

    fun sendAudio(pcm: ByteArray) {
        val b64 = Base64.encodeToString(pcm, Base64.NO_WRAP)
        val json = "{\"realtimeInput\":{\"audio\":{\"data\":\"$b64\",\"mimeType\":\"audio/pcm;rate=16000\"}}}"
        synchronized(lock) {
            if (ready) ws?.send(json)
            else {
                queue.addLast(json)
                while (queue.size > 80) queue.removeFirst()   // ≈10 с, поки триває з'єднання
            }
        }
    }

    /** Кінець мовлення: сервер одразу віддає остаточний текст. */
    fun endStream() {
        synchronized(lock) {
            if (ready) ws?.send("{\"realtimeInput\":{\"audioStreamEnd\":true}}")
        }
    }

    fun close() {
        closedByUs = true
        try { ws?.close(1000, null) } catch (_: Exception) {}
        ws = null
    }

    companion object {
        private val client = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()
    }
}
