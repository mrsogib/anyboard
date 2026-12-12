package com.anyapps.anyboard

import android.content.Context
import android.os.Environment
import java.io.File
import java.util.TreeMap
import kotlin.math.abs

/**
 * The user-editable dictionary files: one per keyboard (English / Bijoy / Avro) with the built-in corrections, and one
 * learned.txt with everything the keyboard learned from you. Every line is  typed = corrected.
 */
object UserFiles {
    /** index of the learned-words file (the three keyboards are 0 English, 1 Bijoy, 2 Avro) */
    const val LEARNED = 3

    fun name(mode: Int) = when (mode) { Layouts.BIJOY -> "bijoy.txt"; Layouts.AVRO -> "avro.txt"; LEARNED -> "learned.txt"; else -> "english.txt" }
    fun seed(mode: Int) = when (mode) { Layouts.BIJOY, Layouts.AVRO -> "bn_autocorrect.txt"; LEARNED -> ""; else -> "en_autocorrect.txt" }

    /** AnyBoard/dictionary on shared storage when file access is allowed (survives uninstall), else the app's own folder. */
    fun dir(ctx: Context): File {
        if (Backup.canAuto(ctx)) {
            val d = File(Environment.getExternalStorageDirectory(), "AnyBoard/dictionary")
            d.mkdirs()
            if (d.isDirectory) return d
        }
        val d = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "dictionary")
        d.mkdirs()
        return d
    }

    fun file(ctx: Context, mode: Int): File {
        val f = File(dir(ctx), name(mode))
        if (!f.exists()) {
            // file access was allowed after the files were made in the app's own folder: move them over once
            val old = File(File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "dictionary"), name(mode))
            if (old.exists() && old.absolutePath != f.absolutePath) try { old.copyTo(f) } catch (e: Exception) { }
        }
        return f
    }
}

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
    private val enSkelIdx = HashMap<String, ArrayList<Int>>()     // consonant-only shape (mny, pls, tmrw) -> word numbers (most common first)
    private val topByFirst = HashMap<Char, ArrayList<String>>()
    private val learned = HashMap<String, Int>()          // how often a not-yet-listed word was typed
    private val typoSeen = HashMap<String, Int>()
    private val user = Array(4) { TreeMap<String, String>() }   // index = keyboard mode (EN, BIJOY, AVRO) or LEARNED: typed -> corrected
    private val loadedAt = LongArray(4)
    private var dirty = 0
    private val minSeen = 3
    @Volatile private var ready = false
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
                if (w.length >= 3 && w.all { it in 'a'..'z' }) {
                    val sk = skelEn(w)
                    if (sk.length >= 2 && sk != w) {
                        val l = enSkelIdx.getOrPut(sk) { ArrayList() }
                        if (l.size < 4) l.add(i)
                    }
                }
            }
            bn.forEach { bnSet.add(it); bnSkel.add(skel(it)) }
            Backup.restoreLearned(ctx, UserFiles.file(ctx, UserFiles.LEARNED))   // after a reinstall: the copy in the chosen place comes back first
            for (m in 0..3) loadUser(m, seed = true)
            splitLearned()
            try {
                // older versions kept counted words here: promote the ones typed often enough into the dictionary files
                if (file.exists()) {
                    file.forEachLine {
                        val p = it.split('\t')
                        val n = p.getOrNull(1)?.toIntOrNull() ?: 0
                        val w = p.getOrNull(0) ?: ""
                        if (n >= minSeen && w.length >= 3 && !inDict(w)) {
                            addUser(UserFiles.LEARNED, w, w)
                        }
                    }
                    file.delete()
                    saveUser(UserFiles.LEARNED)
                }
            } catch (e: Exception) {
            }
        } catch (t: Throwable) {
        }
        ready = true
    }

    private fun addUser(mode: Int, k: String, v: String) {
        synchronized(user) { if (!user[mode].containsKey(k)) user[mode][k] = v }
    }

    private fun parseLine(line: String): Pair<String, String>? {
        val t = line.trim()
        if (t.isEmpty() || t.startsWith("#")) return null
        val i = t.indexOf('=')
        if (i < 0) return Pair(t, t)
        val l = t.substring(0, i).trim()
        val r = t.substring(i + 1).trim()
        return if (l.isEmpty()) null else Pair(l, if (r.isEmpty()) l else r)
    }

    /** Read one dictionary file. The first time, it is created from the bundled correction list. The file wins over memory. */
    private fun loadUser(mode: Int, seed: Boolean = false) {
        try {
            val f = UserFiles.file(ctx, mode)
            val fresh = TreeMap<String, String>()
            if (!f.exists() && seed) {
                try { ctx.assets.open(UserFiles.seed(mode)).bufferedReader().forEachLine { parseLine(it)?.let { p -> fresh[p.first] = p.second } } } catch (e: Exception) { }
                synchronized(user) { fresh.forEach { (k, v) -> if (!user[mode].containsKey(k)) user[mode][k] = v } }
                saveUser(mode)
                return
            }
            if (f.exists()) {
                f.forEachLine { l -> parseLine(l)?.let { p -> fresh[p.first] = p.second } }
                // a line the user deleted stays deleted
                synchronized(user) { user[mode].clear(); user[mode].putAll(fresh) }
                loadedAt[mode] = f.lastModified()
            }
        } catch (e: Exception) {
        }
    }

    // the file was edited outside (or in Settings) since it was last read: take the edits before anything is added or saved
    private fun refresh(mode: Int) {
        try {
            val f = UserFiles.file(ctx, mode)
            if (f.exists() && f.lastModified() != loadedAt[mode]) loadUser(mode)
        } catch (e: Exception) {
        }
    }

    private fun saveUser(mode: Int) {
        try {
            val f = UserFiles.file(ctx, mode)
            val head = if (mode == UserFiles.LEARNED)
                "# AnyBoard learned words. One entry per line:   typed = actual word\n" +
                    "# Saved on the go: a mistake you fix by tapping a suggestion, a short form made of consonants (mny = money) and new words you keep.\n" +
                    "# Change the right side to change what a word becomes, or delete a line to forget it. Lines with # are ignored.\n"
            else
                "# AnyBoard dictionary (${Layouts.name(mode)}). One entry per line:   typed = corrected\n" +
                    "# Change the right side to fix a word. Lines with # are ignored.\n"
            val body = synchronized(user) { user[mode].entries.joinToString("\n") { it.key + " = " + it.value } }
            val text = head + body + "\n"
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(f)) { f.writeText(text); tmp.delete() }
            loadedAt[mode] = f.lastModified()
            if (mode == UserFiles.LEARNED) Thread { Backup.mirrorLearned(ctx, f) }.start()   // the extra copy in the place the user chose
        } catch (e: Exception) {
        }
    }

    /** Re-read the files if they changed (after the user edited them). */
    fun reloadUser() {
        if (!ready) return
        for (m in 0..3) {
            val f = UserFiles.file(ctx, m)
            if (!f.exists() || f.lastModified() != loadedAt[m]) loadUser(m, seed = true)
        }
    }

    /** Older versions saved learned words as  word = word  inside english / bijoy / avro: they move to learned.txt once. */
    private fun splitLearned() {
        try {
            val p = Prefs(ctx)
            if (p.b("learned_split", false)) return
            var moved = false
            for (m in 0..2) {
                val ids = synchronized(user) { user[m].entries.filter { it.key == it.value }.map { it.key } }
                if (ids.isEmpty()) continue
                ids.forEach { addUser(UserFiles.LEARNED, it, it) }
                synchronized(user) { ids.forEach { user[m].remove(it) } }
                saveUser(m)
                moved = true
            }
            if (moved) saveUser(UserFiles.LEARNED)
            p.put("learned_split", true)
        } catch (e: Exception) {
        }
    }

    /** Words (or  typed = actual  lines) from a file the user picked: added to learned.txt, nothing is overwritten. */
    fun importLearned(text: String): Int {
        if (!ready) return 0
        refresh(UserFiles.LEARNED)
        var n = 0
        synchronized(user) {
            text.lines().forEach { l ->
                val pr = parseLine(l)
                if (pr != null && !user[UserFiles.LEARNED].containsKey(pr.first)) { user[UserFiles.LEARNED][pr.first] = pr.second; n++ }
            }
        }
        if (n > 0) saveUser(UserFiles.LEARNED)
        return n
    }

    private fun userKey(w: String) = if (isBn(w)) w else w.lowercase()

    private fun userRights(bangla: Boolean): Set<String> {
        val out = HashSet<String>()
        synchronized(user) {
            if (bangla) { out.addAll(user[Layouts.BIJOY].values); out.addAll(user[Layouts.AVRO].values) } else out.addAll(user[Layouts.EN].values)
            user[UserFiles.LEARNED].values.forEach { if (isBn(it) == bangla) out.add(it) }
        }
        return out
    }

    private fun inUser(k: String): Boolean = synchronized(user) {
        val l = user[UserFiles.LEARNED]
        if (isBn(k)) user[Layouts.BIJOY].containsKey(k) || user[Layouts.AVRO].containsKey(k) || user[Layouts.BIJOY].containsValue(k) || user[Layouts.AVRO].containsValue(k) ||
            l.containsKey(k) || l.containsValue(k)
        else user[Layouts.EN].containsKey(k) || user[Layouts.EN].containsValue(k) || l.containsKey(k) || l.containsValue(k)
    }

    /** What the user's files say this typed word should become (null = nothing to change). What you taught it wins over the built-in list. */
    fun mapped(word: String, mode: Int): String? {
        if (!ready || word.isEmpty()) return null
        val k = userKey(word)
        val v = synchronized(user) { user[UserFiles.LEARNED][k] ?: user[mode.coerceIn(0, 2)][k] } ?: return null
        return if (v == k) null else if (isBn(word)) v else cased(v, word)
    }

    /** Word to put in place of the typed one when Space is pressed (null = leave it). */
    fun correct(word: String, mode: Int): String? {
        if (!ready || word.length < 2) return null
        mapped(word, mode)?.let { return it }
        if (mode != Layouts.EN || !word.all { it in 'a'..'z' || it in 'A'..'Z' } || word.length < 4 || isKnown(word)) return null
        val lw = word.lowercase()
        val f = lw[0].code * 32
        var best = -1
        for (len in (lw.length - 1)..(lw.length + 1)) {
            val b = byFirstLen[f + minOf(len, 31)] ?: continue
            for (idx in b) if ((best < 0 || idx < best) && dist(en[idx], lw, 1) == 1) best = idx
        }
        return if (best >= 0) cased(en[best], word) else null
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
        if (isBn(word)) return bnSet.contains(word) || inUser(word)
        val lw = word.lowercase()
        return enSet.contains(lw) || inUser(lw)
    }

    /** Words that start with what you typed. */
    fun suggest(word: String, bangla: Boolean, max: Int = 3): List<String> {
        val out = ArrayList<String>()
        if (!ready || word.isEmpty()) return out
        fun add(w: String) { if (out.size < max && w != word && w !in out) out.add(w) }
        if (bangla) {
            val k = skel(word)
            userRights(true).filter { skel(it).startsWith(k) }.sorted().forEach { add(it) }
            for (i in bn.indices) {
                if (out.size >= max) break
                if (bnSkel[i].startsWith(k)) add(bn[i])
            }
        } else {
            val lw = word.lowercase()
            userRights(false).filter { it.startsWith(lw) }.sorted().forEach { add(cased(it, word)) }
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
            userRights(true).forEach {
                val dd = dist(it, word, max)
                if (dd in 1..max) res.add(Pair(it, dd * 100000 - 500))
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
            userRights(false).forEach {
                if (it.isNotEmpty() && it[0] == lw[0]) {
                    val dd = dist(it, lw, max)
                    if (dd in 1..max) res.add(Pair(it, dd * 100000 - 500))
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
    fun slots(word: String, bangla: Boolean, mode: Int): List<String> {
        if (!ready || word.isEmpty()) return emptyList()
        val comp = suggest(word, bangla, 3)
        val fix = mapped(word, mode)
        if (fix != null) return listOf(word, fix, comp.firstOrNull { it != fix && it != word } ?: "")   // the typed (misspelled) word stays choosable
        val known = isKnown(word)
        val corr = if (known || word.length < 3) emptyList() else corrections(word, bangla)
        // a short form made of consonants (mny, tmrw, pls) points to the full word
        val jg = if (known || bangla) emptyList() else jargon(word.lowercase()).map { cased(it, word) }
        val best: String
        val rest = ArrayList<String>()
        if (known) {
            best = word
            rest.addAll(comp); rest.addAll(corr)
        } else if (comp.isNotEmpty()) {
            best = comp[0]
            rest.addAll(comp.drop(1)); rest.addAll(jg); rest.addAll(corr)
        } else if (jg.isNotEmpty()) {
            best = jg[0]
            rest.addAll(jg.drop(1)); rest.addAll(corr)
        } else if (corr.isNotEmpty()) {
            best = corr[0]
            rest.addAll(corr.drop(1))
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
        userRights(false).forEach { consider(it, 0) }
        en.forEachIndexed { i, w -> consider(w, i + 5) }
        return scored.sortedBy { it.second }.map { it.first }.distinct().take(max)
    }

    private fun addLearned(k: String, v: String) {
        refresh(UserFiles.LEARNED)
        synchronized(user) { user[UserFiles.LEARNED][k] = v }
        saveUser(UserFiles.LEARNED)
    }

    // First letter kept, the other vowels dropped, doubled letters merged: tomorrow -> tmrw, money -> mny, please -> pls
    private fun skelEn(w: String): String {
        val sb = StringBuilder()
        for (i in w.indices) {
            val c = w[i]
            if (i > 0 && (c == 'a' || c == 'e' || c == 'i' || c == 'o' || c == 'u')) continue
            if (sb.isNotEmpty() && sb[sb.length - 1] == c) continue
            sb.append(c)
        }
        return sb.toString()
    }

    /** Full words whose consonants are exactly what was typed (most common first). */
    private fun jargon(word: String): List<String> {
        if (word.length < 2 || word.length > 12 || !word.all { it in 'a'..'z' }) return emptyList()
        if (skelEn(word) != word) return emptyList()
        val l = enSkelIdx[word] ?: return emptyList()
        return l.map { en[it] }.filter { it != word }
    }

    /**
     * Only unknown words are learned, and only after you typed them several times.
     * They are then written to learned.txt as  word = word.
     */
    fun learn(w: String) {
        if (!ready || w.length < 3 || w.any { it.isDigit() }) return
        val k = userKey(w)
        if (inDict(k) || inUser(k)) return
        val c = learned[k]
        if (c == null && likelyTypo(k)) {
            val s = (typoSeen[k] ?: 0) + 1
            typoSeen[k] = s
            if (s < 6) return
        }
        val n = (c ?: 0) + 1
        if (n >= minSeen) {
            learned.remove(k)
            addLearned(k, k)
        } else learned[k] = n
    }

    /** You tapped your own, not yet known word in the suggestion bar: it is kept at once. */
    fun keep(w: String) {
        if (!ready || w.length < 2 || w.any { it.isDigit() }) return
        val k = userKey(w)
        if (inDict(k) || inUser(k)) return
        learned.remove(k)
        typoSeen.remove(k)
        addLearned(k, k)
    }

    /**
     * You typed [typed] and tapped [chosen] in the suggestion bar: that is saved as  typed = chosen  in learned.txt, so the same
     * mistake (or the same short form made of consonants, like mny = money) is fixed next time. Finishing a word you were still
     * typing, or replacing a real word by another one, teaches nothing.
     */
    fun learnFix(typed: String, chosen: String) {
        if (!ready || typed.length < 2 || chosen.isEmpty() || typed == chosen) return
        if (isBn(typed) != isBn(chosen)) return
        if (typed.any { it.isDigit() } || chosen.any { it.isDigit() }) return
        val k = userKey(typed)
        if (k == userKey(chosen)) return   // only the capital letters differ
        if (isBn(typed)) {
            if (chosen.startsWith(typed)) return
            val a = skel(typed)
            val b = skel(chosen)
            if (b.length > a.length && b.startsWith(a)) return   // finishing the word
        } else if (chosen.lowercase().startsWith(k)) return
        if (isKnown(typed)) return   // a real word is never turned into another one by itself
        var v = chosen
        if (!isBn(v) && typed[0].isUpperCase() && v.length > 1 && v[0].isUpperCase() && v.drop(1).none { it.isUpperCase() }) {
            v = v.replaceFirstChar { it.lowercase() }
        }
        typoSeen.remove(k)
        addLearned(k, v)
    }

    /**
     * Forget what the keyboard learned about a word (long-press it in the suggestion bar): its  word = word  line, a correction
     * that was taught for it, or the correction that [typed] was taught to become. Built-in corrections stay.
     */
    fun forget(w: String, typed: String = ""): Boolean {
        if (!ready) return false
        val k = userKey(w)
        typoSeen.remove(k)
        var had = learned.remove(k) != null
        refresh(UserFiles.LEARNED)
        var changed = false
        synchronized(user) {
            val l = user[UserFiles.LEARNED]
            if (l.remove(k) != null) { had = true; changed = true }
            if (typed.isNotEmpty()) {
                val tk = userKey(typed)
                val v = l[tk]
                if (v != null && v.lowercase() == w.lowercase()) { l.remove(tk); had = true; changed = true }
            }
        }
        if (changed) saveUser(UserFiles.LEARNED)
        for (m in 0..2) {
            refresh(m)
            val removed = synchronized(user) { if (user[m][k] == k) { user[m].remove(k); true } else false }
            if (removed) { had = true; saveUser(m) }
        }
        return had
    }

    /** Settings: forget the words learned by use (word = word); the corrections you taught stay. */
    fun clearLearned() {
        learned.clear()
        typoSeen.clear()
        for (m in 0..3) {
            refresh(m)
            synchronized(user) { user[m].entries.removeAll { it.key == it.value } }
            saveUser(m)
        }
    }

    fun folderPath(): String = UserFiles.dir(ctx).absolutePath

    fun learnedCount(): Int = synchronized(user) { user[UserFiles.LEARNED].size }

    fun save() {}
}
