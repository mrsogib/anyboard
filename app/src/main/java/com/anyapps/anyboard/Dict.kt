package com.anyapps.anyboard

import android.content.Context
import java.io.File
import kotlin.math.abs

/**
 * Word source: built-in lists plus words learned from the user's typing (only after repeated use).
 * The big lists load on a background thread so the keyboard starts instantly; lookups are indexed so typing stays fast.
 */
class Dict(private val ctx: Context) {
    private val en = ArrayList<String>()
    private val bn = ArrayList<String>()
    private val bnSkel = ArrayList<String>()
    private val enSet = HashSet<String>()
    private val bnSet = HashSet<String>()
    private val byPrefix = HashMap<String, ArrayList<Int>>()      // first 2 letters -> word numbers (most common first)
    private val byFirstLen = HashMap<Int, ArrayList<Int>>()       // first letter + length -> word numbers
    private val topByFirst = HashMap<Char, ArrayList<String>>()
    private val learned = HashMap<String, Int>()
    private val typoSeen = HashMap<String, Int>()
    private val pending = ArrayList<Pair<String, Int>>()
    private var dirty = 0
    private val minSeen = 3
    @Volatile private var ready = false
    var onSaved: (() -> Unit)? = null
    private val file = File(ctx.filesDir, "learned.txt")

    init {
        val t = Thread { loadAll() }
        t.priority = Thread.MIN_PRIORITY
        t.start()
    }

    companion object {
        @Volatile private var inst: Dict? = null
        fun get(c: Context): Dict = inst ?: synchronized(this) {
            inst ?: Dict(c.applicationContext).also { inst = it }
        }
    }

    fun isReady() = ready

    private fun loadAll() {
        try {
            load("en_words.txt", en)
            load("bn_words.txt", bn)
            for (i in en.indices) {
                val w = en[i]
                enSet.add(w)
                if (w.length >= 2) byPrefix.getOrPut(w.substring(0, 2)) { ArrayList() }.add(i)
                byFirstLen.getOrPut(w[0].code * 32 + minOf(w.length, 31)) { ArrayList() }.add(i)
                val top = topByFirst.getOrPut(w[0]) { ArrayList() }
                if (top.size < 6 && w.length > 1) top.add(w)
            }
            bn.forEach { bnSet.add(it); bnSkel.add(skel(it)) }
            try {
                if (file.exists()) file.forEachLine {
                    val p = it.split('\t')
                    if (p.size == 2) learned[p[0]] = p[1].toIntOrNull() ?: 1
                }
            } catch (e: Exception) {
            }
            // clean up older junk: seen once, already known, or just a typo of a known word
            val it = learned.entries.iterator()
            while (it.hasNext()) {
                val e = it.next()
                if (e.value < 2 || inDict(e.key) || (e.value < 6 && likelyTypo(e.key))) it.remove()
            }
            synchronized(pending) {
                pending.forEach { p -> if (p.first.length >= 3 && !inDict(p.first)) learned[p.first] = maxOf(learned[p.first] ?: 0, p.second) }
                pending.clear()
            }
        } catch (t: Throwable) {
        }
        ready = true
    }

    private fun load(name: String, out: ArrayList<String>) {
        try {
            ctx.assets.open(name).bufferedReader().useLines { ls ->
                val seen = HashSet<String>()
                ls.map { it.trim() }.filter { it.isNotEmpty() && seen.add(it) }.forEach { out.add(it) }
            }
        } catch (e: Exception) {
        }
    }

    private fun isBn(w: String) = w.isNotEmpty() && w[0].code in 0x0980..0x09FF

    private fun inDict(k: String) = if (isBn(k)) bnSet.contains(k) else enSet.contains(k)

    // Damerau-style distance (a swap of two neighbours is one edit), stops early above max. Reuses its work arrays.
    private val dA = IntArray(48)
    private val dB = IntArray(48)
    private val dC = IntArray(48)

    private fun dist(a: String, b: String, max: Int): Int {
        val n = a.length
        val m = b.length
        if (abs(n - m) > max || n > 44 || m > 44) return max + 1
        var prev2 = dA
        var prev = dB
        var cur = dC
        for (j in 0..m) prev[j] = j
        for (i in 1..n) {
            cur[0] = i
            var rowMin = i
            for (j in 1..m) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var v = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) v = minOf(v, prev2[j - 2] + 1)
                cur[j] = v
                if (v < rowMin) rowMin = v
            }
            if (rowMin > max) return max + 1
            val t = prev2; prev2 = prev; prev = cur; cur = t
        }
        return prev[m]
    }

    private fun likelyTypo(w: String): Boolean {
        if (w.isEmpty() || isBn(w)) return false
        val f = w[0].code * 32
        for (len in maxOf(1, w.length - 1)..minOf(31, w.length + 1)) {
            val b = byFirstLen[f + len] ?: continue
            for (idx in b) if (dist(en[idx], w, 1) <= 1) return true
        }
        return false
    }

    // Loose phonetic skeleton so "kal" can also suggest কল / কালো etc.
    private fun skel(s: String): String {
        val sb = StringBuilder()
        for (c in s) when (c) {
            'া', 'ি', 'ী', 'ু', 'ূ', 'ৃ', 'ে', 'ৈ', 'ো', 'ৌ' -> {}
            'ণ' -> sb.append('ন')
            'শ', 'ষ' -> sb.append('স')
            'য' -> sb.append('জ')
            'আ' -> sb.append('অ')
            'ঈ' -> sb.append('ই')
            'ঊ' -> sb.append('উ')
            else -> sb.append(c)
        }
        return sb.toString()
    }

    private fun cased(w: String, typed: String): String =
        if (typed.isEmpty()) w
        else if (typed.length > 1 && typed.all { it.isUpperCase() }) w.uppercase()
        else if (typed[0].isUpperCase()) w.replaceFirstChar { it.uppercase() }
        else w

    fun isKnown(word: String): Boolean {
        if (!ready) return true
        if (isBn(word)) return bnSet.contains(word) || (learned[word] ?: 0) >= minSeen
        val lw = word.lowercase()
        return enSet.contains(lw) || (learned[lw] ?: 0) >= minSeen
    }

    /** Words that start with what you typed. */
    fun suggest(word: String, bangla: Boolean, max: Int = 3): List<String> {
        val out = ArrayList<String>()
        if (!ready || word.isEmpty()) return out
        fun add(w: String) { if (out.size < max && w != word && w !in out) out.add(w) }
        if (bangla) {
            val k = skel(word)
            learned.entries.filter { it.value >= minSeen && isBn(it.key) && skel(it.key).startsWith(k) }
                .sortedByDescending { it.value }.forEach { add(it.key) }
            for (i in bn.indices) {
                if (out.size >= max) break
                if (bnSkel[i].startsWith(k)) add(bn[i])
            }
        } else {
            val lw = word.lowercase()
            learned.entries.filter { it.value >= minSeen && !isBn(it.key) && it.key.startsWith(lw) }
                .sortedByDescending { it.value }.forEach { add(cased(it.key, word)) }
            if (lw.length == 1) {
                topByFirst[lw[0]]?.forEach { add(cased(it, word)) }
            } else {
                val b = byPrefix[lw.substring(0, 2)]
                if (b != null) for (idx in b) {
                    if (out.size >= max) break
                    val w = en[idx]
                    if (w.length > lw.length && w.startsWith(lw)) add(cased(w, word))
                }
            }
        }
        return out
    }

    /** Words one or two edits away: what you probably meant. */
    private fun corrections(word: String, bangla: Boolean): List<String> {
        val res = ArrayList<Pair<String, Int>>()
        val max = if (word.length >= 6) 2 else 1
        if (bangla) {
            for (i in bn.indices) {
                val dd = dist(bn[i], word, max)
                if (dd in 1..max) res.add(Pair(bn[i], dd * 100000 + i))
            }
            learned.entries.forEach {
                if (it.value >= minSeen && isBn(it.key)) {
                    val dd = dist(it.key, word, max)
                    if (dd in 1..max) res.add(Pair(it.key, dd * 100000 - 500))
                }
            }
        } else {
            val lw = word.lowercase()
            val f = lw[0].code * 32
            for (len in maxOf(1, lw.length - max)..minOf(31, lw.length + max)) {
                val b = byFirstLen[f + len] ?: continue
                for (idx in b) {
                    val dd = dist(en[idx], lw, max)
                    if (dd in 1..max) res.add(Pair(en[idx], dd * 100000 + idx))
                }
            }
            learned.entries.forEach {
                if (it.value >= minSeen && !isBn(it.key) && it.key.isNotEmpty() && it.key[0] == lw[0]) {
                    val dd = dist(it.key, lw, max)
                    if (dd in 1..max) res.add(Pair(it.key, dd * 100000 - 500))
                }
            }
        }
        return res.sortedBy { it.second }.map { cased(it.first, word) }.distinct().take(3)
    }

    /**
     * Three suggestion slots, left to right. The MIDDLE one is what the keyboard thinks you mean.
     * What you actually typed sits on the left (unless it is already the best word, then it is in the middle).
     * Empty slots are "".
     */
    fun slots(word: String, bangla: Boolean): List<String> {
        if (!ready || word.isEmpty()) return emptyList()
        val comp = suggest(word, bangla, 3)
        val known = isKnown(word)
        val corr = if (known || word.length < 3) emptyList() else corrections(word, bangla)
        val best: String
        val rest = ArrayList<String>()
        if (known) {
            best = word
            rest.addAll(comp); rest.addAll(corr)
        } else if (corr.isNotEmpty() && comp.isEmpty()) {
            best = corr[0]
            rest.addAll(corr.drop(1))
        } else if (comp.isNotEmpty()) {
            best = comp[0]
            rest.addAll(comp.drop(1)); rest.addAll(corr)
        } else {
            best = word
        }
        val others = rest.filter { it != best && it != word }.distinct()
        return if (best == word) listOf(others.getOrNull(0) ?: "", word, others.getOrNull(1) ?: "")
        else listOf(word, best, others.getOrNull(0) ?: "")
    }

    /** Glide typing: seq = letters of keys the finger passed over. */
    fun swipe(seq: String, max: Int = 3): List<String> {
        if (!ready || seq.length < 2) return emptyList()
        val f = seq[0]
        val l = seq.last()
        val scored = ArrayList<Pair<String, Int>>()
        fun consider(w: String, rank: Int) {
            if (w.length < 2 || w[0] != f || w.last() != l) return
            val cw = StringBuilder()
            for (c in w) if (cw.isEmpty() || cw.last() != c) cw.append(c)
            var p = 0
            for (c in seq) if (p < cw.length && c == cw[p]) p++
            if (p == cw.length) scored.add(Pair(w, (seq.length - cw.length) * 10 + minOf(rank / 200, 40)))
        }
        learned.entries.forEach { if (it.value >= minSeen && !isBn(it.key)) consider(it.key, 0) }
        en.forEachIndexed { i, w -> consider(w, i + 5) }
        return scored.sortedBy { it.second }.map { it.first }.distinct().take(max)
    }

    /**
     * Only unknown words are learned, and only after you typed them several times.
     * Words that look like a typo of a known word need many more sightings.
     */
    fun learn(w: String) {
        if (!ready || w.length < 3 || w.any { it.isDigit() }) return
        val k = if (isBn(w)) w else w.lowercase()
        if (inDict(k)) return
        val c = learned[k]
        if (c == null && likelyTypo(k)) {
            val s = (typoSeen[k] ?: 0) + 1
            typoSeen[k] = s
            if (s < 6) return
        }
        learned[k] = (c ?: 0) + 1
        if (++dirty >= 15) save()
    }

    /** Remove a learned word (long-press it in the suggestion bar). */
    fun forget(w: String): Boolean {
        if (!ready) return false
        val k = if (isBn(w)) w else w.lowercase()
        typoSeen.remove(k)
        val had = learned.remove(k) != null
        if (had) save()
        return had
    }

    fun exportWords(): List<Pair<String, Int>> = if (ready) learned.entries.map { Pair(it.key, it.value) } else emptyList()

    fun importWord(w: String, n: Int) {
        if (!ready) { synchronized(pending) { pending.add(Pair(w, n)) }; return }
        if (w.length < 3 || inDict(w)) return
        learned[w] = maxOf(learned[w] ?: 0, n)
        dirty++
    }

    fun save() {
        if (!ready) return
        dirty = 0
        try {
            file.writeText(learned.entries.joinToString("\n") { it.key + "\t" + it.value })
        } catch (e: Exception) {
        }
        onSaved?.invoke()
    }

    fun clearLearned() {
        learned.clear()
        typoSeen.clear()
        save()
    }
}
