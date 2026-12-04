package com.anyapps.anyboard

import android.content.Context
import java.io.File

/** Tiny on-device word source: small asset lists + words learned from the user's typing. */
class Dict(private val ctx: Context) {
    private val en = ArrayList<String>()
    private val bn = ArrayList<String>()
    private val bnSkel = ArrayList<String>()
    private val learned = HashMap<String, Int>()
    private var dirty = 0
    var onSaved: (() -> Unit)? = null
    private val file = File(ctx.filesDir, "learned.txt")

    init {
        load("en_words.txt", en)
        load("bn_words.txt", bn)
        bn.forEach { bnSkel.add(skel(it)) }
        try {
            if (file.exists()) file.forEachLine {
                val p = it.split('\t')
                if (p.size == 2) learned[p[0]] = p[1].toIntOrNull() ?: 1
            }
        } catch (e: Exception) {
        }
    }

    companion object {
        @Volatile private var inst: Dict? = null
        fun get(c: Context): Dict = inst ?: synchronized(this) {
            inst ?: Dict(c.applicationContext).also { inst = it }
        }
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
        if (typed.length > 1 && typed.all { it.isUpperCase() }) w.uppercase()
        else if (typed[0].isUpperCase()) w.replaceFirstChar { it.uppercase() }
        else w

    fun suggest(word: String, bangla: Boolean, max: Int = 3): List<String> {
        val out = ArrayList<String>()
        if (word.isEmpty()) return out
        fun add(w: String) { if (out.size < max && w != word && w !in out) out.add(w) }
        if (bangla) {
            val k = skel(word)
            learned.entries.filter { isBn(it.key) && skel(it.key).startsWith(k) }
                .sortedByDescending { it.value }.forEach { add(it.key) }
            for (i in bn.indices) {
                if (out.size >= max) break
                if (bnSkel[i].startsWith(k)) add(bn[i])
            }
        } else {
            val lw = word.lowercase()
            learned.entries.filter { !isBn(it.key) && it.key.startsWith(lw) }
                .sortedByDescending { it.value }.forEach { add(cased(it.key, word)) }
            for (w in en) {
                if (out.size >= max) break
                if (w.length > lw.length && w.startsWith(lw)) add(cased(w, word))
            }
        }
        return out
    }

    /** Glide typing: seq = letters of keys the finger passed over. */
    fun swipe(seq: String, max: Int = 3): List<String> {
        if (seq.length < 2) return emptyList()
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
        learned.entries.forEach { if (!isBn(it.key)) consider(it.key, 0) }
        en.forEachIndexed { i, w -> consider(w, i + 5) }
        return scored.sortedBy { it.second }.map { it.first }.distinct().take(max)
    }

    fun learn(w: String) {
        if (w.length < 2 || w.any { it.isDigit() }) return
        val k = if (isBn(w)) w else w.lowercase()
        learned[k] = (learned[k] ?: 0) + 1
        if (++dirty >= 15) save()
    }

    fun exportWords(): List<Pair<String, Int>> = learned.entries.map { Pair(it.key, it.value) }

    fun importWord(w: String, n: Int) {
        if (w.length < 2) return
        learned[w] = maxOf(learned[w] ?: 0, n)
        dirty++
    }

    fun save() {
        dirty = 0
        try {
            file.writeText(learned.entries.joinToString("\n") { it.key + "\t" + it.value })
        } catch (e: Exception) {
        }
        onSaved?.invoke()
    }

    fun clearLearned() {
        learned.clear()
        save()
    }
}
