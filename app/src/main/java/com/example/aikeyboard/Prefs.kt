package com.example.aikeyboard

import android.content.Context
import java.io.File
import java.util.regex.Matcher
import java.util.regex.Pattern

object Prefs {
    fun prefs(c: Context) = c.getSharedPreferences("ai_kb", Context.MODE_PRIVATE)
    fun modelFile(c: Context) = File(c.filesDir, "model.bin")
    fun language(c: Context): String = prefs(c).getString("lang", "uk") ?: "uk"
    fun vocab(c: Context): String = prefs(c).getString("vocab", "") ?: ""
    fun speed(c: Context): String = prefs(c).getString("speed", "balanced") ?: "balanced"
    fun bool(c: Context, k: String, d: Boolean) = prefs(c).getBoolean(k, d)
    fun int(c: Context, k: String, d: Int) = prefs(c).getInt(k, d)
    fun str(c: Context, k: String, d: String) = prefs(c).getString(k, d) ?: d
}

/**
 * Власний словник. Рядки:
 *   Олександр Шевченко        -> термін, який підказується моделі
 *   шевченко=Шевченко         -> після розпізнавання "шевченко" замінюється на "Шевченко"
 */
class Vocabulary(text: String) {
    private val terms = mutableListOf<String>()
    private val fixes = mutableListOf<Pair<Pattern, String>>()

    init {
        text.lines().map { it.trim() }.filter { it.isNotEmpty() }.forEach { line ->
            val p = line.split("=", limit = 2)
            if (p.size == 2 && p[0].isNotBlank() && p[1].isNotBlank()) {
                val wrong = p[0].trim()
                val right = p[1].trim()
                terms += right
                fixes += Pattern.compile(
                    "(?<![\\p{L}\\p{N}])" + Pattern.quote(wrong) + "(?![\\p{L}\\p{N}])",
                    Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
                ) to Matcher.quoteReplacement(right)
            } else terms += line
        }
    }

    fun prompt(lang: String): String {
        val base = if (lang == "uk")
            "Привіт! Це розмова українською мовою, з правильними розділовими знаками."
        else "Hello! This is a conversation with proper punctuation."
        val t = terms.distinct().take(40).joinToString(", ")
        val label = if (lang == "uk") "Імена та терміни" else "Names and terms"
        return if (t.isEmpty()) base else "$base $label: $t."
    }

    fun apply(text: String): String {
        var s = text
        for ((p, r) in fixes) s = p.matcher(s).replaceAll(r)
        return s
    }

    fun terms(): List<String> = terms.distinct().take(100)

    /** Слова зі словника (малими літерами), щоб автовиправлення їх не «виправляло». */
    fun allWords(): Set<String> =
        terms.flatMap { it.split(Regex("[^\\p{L}']+")) }
            .map { it.lowercase().replace('’', '\'') }
            .filter { it.length >= 2 }.toSet()
}
