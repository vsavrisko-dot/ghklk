package com.example.aikeyboard

import android.content.Context
import org.json.JSONObject

/** Пам'ять користувача: слова (імена, прізвища, рідкісні слова) і пошта, які він уже вводив, із лічильником. */
class UserMem(private val ctx: Context) {
    private val map = HashMap<String, Int>()      // ключ — запис як набрано (з регістром)
    private var dirty = 0

    fun load() {
        map.clear()
        try {
            val o = JSONObject(Prefs.prefs(ctx).getString("userMem", "{}") ?: "{}")
            for (k in o.keys()) map[k] = o.optInt(k, 1)
        } catch (_: Exception) {}
    }

    private fun save() {
        if (map.size > MAX) {
            val keep = map.entries.sortedByDescending { it.value }.take(MAX - 300)
            map.clear(); keep.forEach { map[it.key] = it.value }
        }
        val o = JSONObject()
        map.forEach { (k, v) -> o.put(k, v) }
        Prefs.prefs(ctx).edit().putString("userMem", o.toString()).apply()
        dirty = 0
    }

    fun add(entry: String) {
        if (entry.length < 2 || entry.length > 80) return
        map[entry] = (map[entry] ?: 0) + 1
        if (++dirty >= 3 || map[entry] == 1) save()
    }

    fun remove(entry: String) { if (map.remove(entry) != null) save() }

    fun clear() { map.clear(); save() }

    /** Слова без пошти, у нижньому регістрі (щоб автовиправлення не чіпало знайомі слова). */
    fun plainWords(): Set<String> =
        map.keys.filter { '@' !in it && it.none { c -> c.isWhitespace() } }.map { it.lowercase() }.toSet()

    /** Записи, що починаються з prefix (без урахування регістру), найчастіші першими. */
    fun match(prefix: String, n: Int, emailsOnly: Boolean = false): List<String> {
        if (prefix.isEmpty()) return emptyList()
        val p = prefix.lowercase()
        return map.entries
            .filter { it.key.length > prefix.length && it.key.lowercase().startsWith(p) &&
                    (!emailsOnly || '@' in it.key) }
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key.length })
            .take(n).map { it.key }
    }

    companion object { const val MAX = 3000 }
}
