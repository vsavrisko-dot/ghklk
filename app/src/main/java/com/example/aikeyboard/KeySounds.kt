package com.example.aikeyboard

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * М'які «клацання» клавіш, синтезовані в коді (0 — літери, 1 — видалення, 2 — інші клавіші).
 * Це схожий на айфонівський звук, але не копія: Apple-звуки використовувати не можна.
 */
class KeySounds(private val ctx: Context) {
    private var pool: SoundPool? = null
    private val ids = IntArray(3)
    private val ready = BooleanArray(3)

    fun init() {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val p = SoundPool.Builder().setMaxStreams(4).setAudioAttributes(attrs).build()
        p.setOnLoadCompleteListener { _, id, status ->
            for (i in 0..2) if (ids[i] == id && status == 0) ready[i] = true
        }
        // частота, швидкість згасання, тривалість
        val specs = listOf(
            Triple(1900.0, 0.0045, 0.035),
            Triple(1300.0, 0.0055, 0.040),
            Triple(950.0, 0.0070, 0.050)
        )
        specs.forEachIndexed { i, spec ->
            val file = File(ctx.cacheDir, "click$i.wav")
            file.writeBytes(wav(spec.first, spec.second, spec.third))
            ids[i] = p.load(file.absolutePath, 1)
        }
        pool = p
    }

    fun play(kind: Int, volume: Float) {
        if (kind in 0..2 && ready[kind]) pool?.play(ids[kind], volume, volume, 1, 0, 1f)
    }

    fun release() {
        pool?.release()
        pool = null
    }

    private fun wav(freq: Double, tau: Double, dur: Double): ByteArray {
        val sr = 44100
        val n = (sr * dur).toInt()
        val pcm = ShortArray(n) { i ->
            val t = i / sr.toDouble()
            val env = exp(-t / tau)
            val tone = sin(2 * PI * freq * t)
            val noise = if (i < 90) (Random.nextDouble() * 2 - 1) * 0.6 else 0.0
            ((tone * 0.7 + noise) * env * 0.9 * 32767).toInt().coerceIn(-32768, 32767).toShort()
        }
        val bb = ByteBuffer.allocate(44 + n * 2).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray()); bb.putInt(36 + n * 2)
        bb.put("WAVE".toByteArray()); bb.put("fmt ".toByteArray())
        bb.putInt(16); bb.putShort(1); bb.putShort(1)
        bb.putInt(sr); bb.putInt(sr * 2); bb.putShort(2); bb.putShort(16)
        bb.put("data".toByteArray()); bb.putInt(n * 2)
        for (s in pcm) bb.putShort(s)
        return bb.array()
    }
}
