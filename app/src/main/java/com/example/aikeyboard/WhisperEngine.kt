package com.example.aikeyboard

import java.io.File

/** Обгортка над whisper.cpp (JNI). Модель тримається в пам'яті між диктуваннями. */
class WhisperEngine {
    private var handle = 0L
    private var loadedKey: String? = null

    @Synchronized
    fun ensureLoaded(model: File) {
        val key = "${model.path}:${model.lastModified()}"
        if (handle != 0L && loadedKey == key) return
        release()
        handle = nativeInit(model.absolutePath)
        if (handle == 0L) throw IllegalStateException("Не вдалося завантажити модель")
        loadedKey = key
    }

    @Synchronized
    fun transcribe(audio: FloatArray, lang: String, prompt: String, speed: String): String {
        // Whisper завжди кодує 30 с звуку. Для коротких фраз кодуємо лише потрібну частину:
        // так розпізнавання в 2-4 рази швидше (трохи менша точність у режимі "Швидко").
        val secs = audio.size / 16000f
        val ctx = when {
            speed == "accurate" || secs >= 28f -> 0
            speed == "fast" -> (secs * 50 + 100).toInt().coerceIn(400, 1500)
            else -> (secs * 50 + 250).toInt().coerceIn(750, 1500)
        }
        val bytes = nativeTranscribe(handle, audio, lang, prompt, 4, ctx, speed == "fast", speed == "accurate")
        return String(bytes, Charsets.UTF_8).trim()
    }

    @Synchronized
    fun release() {
        if (handle != 0L) nativeFree(handle)
        handle = 0L
        loadedKey = null
    }

    private external fun nativeInit(path: String): Long
    private external fun nativeFree(handle: Long)
    private external fun nativeTranscribe(
        handle: Long, audio: FloatArray, lang: String, prompt: String, threads: Int,
        audioCtx: Int, fast: Boolean, beam: Boolean
    ): ByteArray

    companion object {
        init { System.loadLibrary("whisperjni") }
    }
}
