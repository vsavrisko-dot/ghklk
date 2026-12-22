package com.example.aikeyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.widget.TextView

/** Клавіша з маленькою підказкою у правому верхньому куті (як цифри на літерах у Gboard). */
class KeyView(ctx: Context) : TextView(ctx) {
    var fill = 0
    var pill = false
    /** Видимий відступ між клавішами всередині самої клавіші: дотик у проміжок теж потрапляє в найближчу клавішу. */
    var inset = 0
    var hint: String? = null
    var hintColor = 0
    private val hp = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val h = hint ?: return
        hp.color = hintColor
        hp.textSize = textSize * 0.5f
        hp.typeface = typeface
        val pad = textSize * 0.3f
        canvas.drawText(h, width - inset - pad - hp.measureText(h), inset + pad + hp.textSize * 0.85f, hp)
    }
}
