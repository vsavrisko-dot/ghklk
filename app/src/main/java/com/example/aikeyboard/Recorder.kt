package com.example.aikeyboard

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Запис мікрофона 16 кГц моно. У режимі live сам ріже мовлення на фрази за паузами
 * і віддає кожну фразу через onChunk, поки людина ще говорить.
 * snapshot() віддає поточну (ще не закінчену) фразу для проміжного розпізнавання.
 */
class Recorder {
    private var rec: AudioRecord? = null
    private var thread: Thread? = null
    @Volatile private var running = false
    private val lock = Any()

    private var buf = ShortArray(16000 * 30)
    private var len = 0
    private var speechSamples = 0
    private var silenceSamples = 0
    private var noise = 0.004f

    var live = true
    /** false: нічого не накопичуємо, лише віддаємо PCM через onPcm (режим Gemini) */
    var buffering = true
    var onPcm: ((ShortArray, Int) -> Unit)? = null
    var onChunk: ((FloatArray) -> Unit)? = null
    var onLimit: (() -> Unit)? = null

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        val min = AudioRecord.getMinBufferSize(
            16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (min <= 0) return false
        val r = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min * 4
            )
        } catch (e: Exception) { return false }
        if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); return false }

        synchronized(lock) {
            len = 0; speechSamples = 0; silenceSamples = 0; noise = 0.004f
        }
        running = true
        rec = r
        r.startRecording()
        thread = Thread {
            val chunk = ShortArray(2048)
            while (running) {
                val n = r.read(chunk, 0, chunk.size)
                if (n < 0) break
                if (n == 0) continue
                handle(chunk, n)
            }
        }.also { it.start() }
        return true
    }

    private fun handle(chunk: ShortArray, n: Int) {
        onPcm?.invoke(chunk, n)
        if (!buffering) return
        var sum = 0.0
        for (i in 0 until n) { val v = chunk[i] / 32768.0; sum += v * v }
        val e = sqrt(sum / n).toFloat()
        val speech = e > max(0.012f, noise * 3f)
        if (!speech) noise = noise * 0.95f + e * 0.05f

        var seg: FloatArray? = null
        var limit = false
        synchronized(lock) {
            // довга тиша на початку не накопичується
            if (!speech && speechSamples == 0 && len > 9600) {
                System.arraycopy(buf, len - 4800, buf, 0, 4800)
                len = 4800
            }
            if (len + n > buf.size) {
                if (len + n > MAX_SAMPLES) limit = true
                else buf = buf.copyOf(minOf(MAX_SAMPLES, buf.size * 2))
            }
            if (!limit) {
                System.arraycopy(chunk, 0, buf, len, n)
                len += n
                if (speech) { speechSamples += n; silenceSamples = 0 } else silenceSamples += n
                if (live) {
                    val pause = speechSamples >= 12000 && silenceSamples >= 11200
                    val tooLong = len >= 16000 * 25 && speechSamples >= 4800
                    if (pause || tooLong) seg = takeSegment()
                }
            }
        }
        if (limit) { running = false; onLimit?.invoke(); return }
        seg?.let { if (it.isNotEmpty()) onChunk?.invoke(it) }
    }

    private fun takeSegment(): FloatArray {
        val seg = if (speechSamples >= 4800) FloatArray(len) { buf[it] / 32768f } else FloatArray(0)
        len = 0; speechSamples = 0; silenceSamples = 0
        return seg
    }

    /** Копія поточної фрази (порожня, якщо в ній ще немає мови). */
    fun snapshot(): FloatArray = synchronized(lock) {
        if (speechSamples < 4800) FloatArray(0) else FloatArray(len) { buf[it] / 32768f }
    }

    /** Зупиняє запис і повертає невідправлений залишок (порожній, якщо там була тиша). */
    fun stop(): FloatArray {
        running = false
        thread?.join()
        thread = null
        rec?.let {
            try { it.stop() } catch (_: Exception) {}
            it.release()
        }
        rec = null
        return synchronized(lock) { takeSegment() }
    }

    companion object { const val MAX_SAMPLES = 16000 * 120 }
}
