package com.example.aikeyboard

import android.content.Context
import kotlin.math.abs
import kotlin.math.ln

class Cand(val word: String, val cost: Float)

/** Словник для підказок і автовиправлення (слова впорядковані за частотою). */
class Dict(lines: List<String>, private val alphabet: String) {
    private val rank = HashMap<String, Int>(lines.size * 2)
    private val sorted: Array<String>
    private val sortedRank: IntArray
    @Volatile private var user: Set<String> = emptySet()

    init {
        lines.forEachIndexed { i, w -> if (!rank.containsKey(w)) rank[w] = i }
        sorted = rank.keys.sorted().toTypedArray()
        sortedRank = IntArray(sorted.size) { rank[sorted[it]] ?: Int.MAX_VALUE }
    }

    fun setUserWords(w: Set<String>) { user = w }

    fun known(w: String) = rank.containsKey(w) || user.contains(w)

    /** Місце слова за частотою (менше = частіше); для невідомих слів дуже велике число. */
    fun rankOf(w: String): Int = rank[w] ?: Int.MAX_VALUE

    /** Найчастіші продовження слова. */
    fun complete(prefix: String, n: Int): List<String> {
        var lo = 0
        var hi = sorted.size
        while (lo < hi) {
            val m = (lo + hi) ushr 1
            if (sorted[m] < prefix) lo = m + 1 else hi = m
        }
        // відбираємо n найчастіших без сортування всіх збігів
        val best = arrayOfNulls<String>(n)
        val bestRank = IntArray(n) { Int.MAX_VALUE }
        var i = lo
        while (i < sorted.size && sorted[i].startsWith(prefix)) {
            val w = sorted[i]
            val r = sortedRank[i]
            if (w != prefix && r < bestRank[n - 1]) {
                var j = n - 1
                while (j > 0 && bestRank[j - 1] > r) {
                    bestRank[j] = bestRank[j - 1]; best[j] = best[j - 1]; j--
                }
                bestRank[j] = r; best[j] = w
            }
            i++
        }
        return best.filterNotNull()
    }

    /**
     * Кандидати на відстані однієї правки. Заміна на сусідню клавішу, перестановка двох літер
     * і пропущена/зайва літера «дешевші» за довільну заміну. Порядок: менша ціна, потім частіше слово.
     */
    fun corrections(w: String, n: Int, adj: (Char, Char) -> Boolean): List<Cand> {
        val cost = HashMap<String, Float>()
        fun add(c: String, v: Float) {
            if (rank.containsKey(c)) {
                val old = cost[c]
                if (old == null || v < old) cost[c] = v
            }
        }
        for (i in 0..w.length) {
            if (i < w.length) add(w.removeRange(i, i + 1), 1.0f)
            if (i < w.length - 1) add(w.substring(0, i) + w[i + 1] + w[i] + w.substring(i + 2), 0.7f)
            for (ch in alphabet) {
                if (i < w.length && ch != w[i]) {
                    add(w.substring(0, i) + ch + w.substring(i + 1), if (adj(w[i], ch)) 0.6f else 1.3f)
                }
                add(w.substring(0, i) + ch + w.substring(i), 1.0f)
            }
        }
        return cost.entries
            .sortedBy { e -> e.value * 3f + ln(2f + (rank[e.key] ?: 0)) }
            .take(n)
            .map { Cand(it.key, it.value) }
    }

    /**
     * Глибший пошук (до двох помилок): зважена відстань Дамерау-Левенштейна з дешевшою заміною на
     * сусідню клавішу. Перебирає лише слова схожої довжини серед 30 000 найчастіших.
     */
    fun fuzzy(w: String, adj: (Char, Char) -> Boolean, maxCost: Float): Cand? {
        val n = w.length
        var best: Cand? = null
        var bestScore = Float.MAX_VALUE
        val dp = Array(n + 1) { FloatArray(n + 4) }
        for (idx in sorted.indices) {
            val word = sorted[idx]
            val m = word.length
            if (abs(m - n) > 2) continue
            val r = sortedRank[idx]
            if (r > 30000) continue
            for (j in 0..m) dp[0][j] = j.toFloat()
            var dead = false
            for (i in 1..n) {
                dp[i][0] = i.toFloat()
                var rowMin = dp[i][0]
                for (j in 1..m) {
                    val a = w[i - 1]
                    val b = word[j - 1]
                    val sub = if (a == b) 0f else if (adj(a, b)) 0.6f else 1.3f
                    var v = minOf(dp[i - 1][j - 1] + sub, dp[i - 1][j] + 1f, dp[i][j - 1] + 1f)
                    if (i > 1 && j > 1 && a == word[j - 2] && w[i - 2] == b) v = minOf(v, dp[i - 2][j - 2] + 0.7f)
                    dp[i][j] = v
                    if (v < rowMin) rowMin = v
                }
                if (rowMin > maxCost) { dead = true; break }
            }
            if (dead) continue
            val cost = dp[n][m]
            if (cost > maxCost) continue
            val score = cost * 3f + ln(2f + r)
            if (score < bestScore) { bestScore = score; best = Cand(word, cost) }
        }
        return best
    }

    companion object {
        fun load(ctx: Context, asset: String, alphabet: String): Dict {
            val lines = ctx.assets.open(asset).bufferedReader().use { it.readLines() }
            return Dict(lines.filter { it.isNotBlank() }, alphabet)
        }
    }
}
