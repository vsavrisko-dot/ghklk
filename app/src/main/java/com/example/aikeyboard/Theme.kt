package com.example.aikeyboard

import android.graphics.Color

/** enter / enterText: колір клавіші Enter і активних елементів (у Gboard це «акцентний» пігулковий колір). */
data class Palette(
    val bg: Int, val key: Int, val special: Int, val text: Int,
    val accent: Int, val enter: Int, val enterText: Int
)

object Themes {
    private fun c(v: Long) = v.toInt()

    // «Gboard» (Material You), світла і темна
    private val LIGHT = Palette(
        c(0xFFE8EDF4), Color.WHITE, c(0xFFD6DFEB), c(0xFF1F1F1F),
        c(0xFF7BA7F0), c(0xFFA8C7FA), c(0xFF041E49)
    )
    private val DARK = Palette(
        c(0xFF1F2023), c(0xFF3B3D42), c(0xFF2C2E33), c(0xFFE3E3E3),
        c(0xFF8AB4F8), c(0xFF8AB4F8), c(0xFF062E6F)
    )
    private val AMOLED = Palette(
        Color.BLACK, c(0xFF1C1C1E), c(0xFF101012), Color.WHITE,
        c(0xFF3F7DF0), c(0xFF3F7DF0), Color.WHITE
    )
    private val OCEAN = Palette(
        c(0xFFDCEBF7), Color.WHITE, c(0xFFB5D3EA), c(0xFF0B2A44),
        c(0xFF0277BD), c(0xFF0277BD), Color.WHITE
    )
    private val FOREST = Palette(
        c(0xFFDDEBDD), Color.WHITE, c(0xFFB9D6BA), c(0xFF123318),
        c(0xFF2E7D32), c(0xFF2E7D32), Color.WHITE
    )
    private val ROSE = Palette(
        c(0xFFF8E1EA), Color.WHITE, c(0xFFF0BFD1), c(0xFF4A1230),
        c(0xFFD81B60), c(0xFFD81B60), Color.WHITE
    )

    val names = listOf(
        "auto" to "Як у Gboard (авто: світла/темна)", "light" to "Світла", "dark" to "Темна",
        "amoled" to "Чорна (AMOLED)", "ocean" to "Океан", "forest" to "Ліс", "rose" to "Рожева"
    )

    fun palette(id: String, systemDark: Boolean): Palette = when (id) {
        "light" -> LIGHT
        "dark" -> DARK
        "amoled" -> AMOLED
        "ocean" -> OCEAN
        "forest" -> FOREST
        "rose" -> ROSE
        else -> if (systemDark) DARK else LIGHT
    }

    val fonts = listOf(
        "sans-serif" to "Стандартний",
        "sans-serif-light" to "Тонкий",
        "sans-serif-medium" to "Середній",
        "sans-serif-condensed" to "Вузький",
        "serif" to "З засічками",
        "monospace" to "Моноширинний"
    )
}
