package com.anyapps.anyboard

import android.content.Context
import android.os.Environment
import java.io.File
import android.net.Uri
import java.util.TreeMap
import kotlin.math.abs

/**
 * The user-editable dictionary files, one per keyboard (English / Bijoy / Avro). Every line is  typed = corrected.
 * New words the user types are added as  word = word ; the user fixes a word by changing the right-hand side.
 */
object UserFiles {
    fun name(mode: Int) = when (mode) { Layouts.BIJOY -> "bijoy.txt"; Layouts.AVRO -> "avro.txt"; else -> "english.txt" }
    fun seed(mode: Int) = when (mode) { Layouts.BIJOY, Layouts.AVRO -> "bn_autocorrect.txt"; else -> "en_autocorrect.txt" }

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
    private val topByFirst = HashMap<Char, ArrayList<String>>()
    private val learned = HashMap<String, Int>()          // how often a not-yet-listed word was typed
    private val typoSeen = HashMap<String, Int>()
    private val user = Array(3) { TreeMap<String, String>() }   // index = keyboard mode (EN, BIJOY, AVRO): typed -> corrected
    private val loadedAt = LongArray(3)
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

    // ================= learned words: ONE separate file, "typed = actual word"
    // A mistake or a short form on the left (bngl), the real word on the right (bangla). Added when you fix a word from the
    // suggestion bar, or by editing the file / the editor in Settings. Applied on Space and shown in the suggestion bar.
    private val learnedMap = Array(3) { TreeMap<String, String>() }   // index = keyboard mode
    private val learnedLock = Any()
    private var learnedAt = 0L

    private fun parseLearned(text: String): Array<TreeMap<String, String>> {
        val out = Array(3) { TreeMap<String, String>() }
        var m = 0
        for (raw in text.split("\n")) {
            val t = raw.trim().trimStart('\uFEFF')
            if (t.isEmpty() || t.startsWith("#")) continue
            if (t.startsWith("[") && t.endsWith("]")) {
                m = when (t.substring(1, t.length - 1).trim().lowercase()) { "bijoy" -> Layouts.BIJOY; "avro" -> Layouts.AVRO; else -> Layouts.EN }
                continue
            }
            val i = t.indexOf('=')
            if (i <= 0) continue
            val l = t.substring(0, i).trim()
            val r = t.substring(i + 1).trim()
            if (l.isEmpty() || r.isEmpty() || l == r) continue
            out[m][userKey(l)] = r
        }
        return out
    }

    private fun formatLearned(): String {
        val sb = StringBuilder()
        sb.append("# AnyBoard learned words. One per line:   typed = actual word\n")
        sb.append("# A mistake or a short form on the left, the real word on the right, for example:   bngl = bangla\n")
        sb.append("# [English] [Bijoy] [Avro] choose the keyboard. Lines with # are ignored. You can edit this file anywhere.\n")
        synchronized(learnedLock) {
            for (m in 0..2) {
                sb.append("\n[").append(Layouts.name(m)).append("]\n")
                learnedMap[m].forEach { (k, v) -> sb.append(k).append(" = ").append(v).append("\n") }
            }
        }
        return sb.toString()
    }

    /** Read the file again (the user may have edited it with a file editor). */
    fun loadLearned() {
        try {
            LearnedFile.restoreIfMissing(ctx)
            val f = LearnedFile.file(ctx)
            if (!f.exists()) { learnedAt = 0L; return }
            val fresh = parseLearned(f.readText())
            synchronized(learnedLock) { for (m in 0..2) { learnedMap[m].clear(); learnedMap[m].putAll(fresh[m]) } }
            learnedAt = f.lastModified()
        } catch (e: Exception) {
        }
    }

    private fun reloadLearnedIfChanged() {
        try {
            val f = LearnedFile.file(ctx)
            if (f.exists() && f.lastModified() != learnedAt) loadLearned()
        } catch (e: Exception) {
        }
    }

    /** Write the working file, and the copy in the place the user chose. */
    fun saveLearned() {
        synchronized(learnedLock) {
            reloadLearnedIfChanged()   // the user edited the file meanwhile: take their edits first
            val text = formatLearned()
            try {
                val f = LearnedFile.file(ctx)
                f.parentFile?.mkdirs()
                f.writeText(text)
                learnedAt = f.lastModified()
            } catch (e: Exception) {
            }
            LearnedFile.copyOut(ctx, text)
        }
    }

    /** The editor in Settings: the text is saved exactly as written (comments stay). */
    fun saveLearnedText(text: String) {
        synchronized(learnedLock) {
            try {
                val f = LearnedFile.file(ctx)
                f.parentFile?.mkdirs()
                f.writeText(text)
                learnedAt = f.lastModified()
            } catch (e: Exception) {
            }
            val fresh = parseLearned(text)
            for (m in 0..2) { learnedMap[m].clear(); learnedMap[m].putAll(fresh[m]) }
            LearnedFile.copyOut(ctx, text)
        }
    }

    fun learnedFileText(): String {
        try {
            val f = LearnedFile.file(ctx)
            if (f.exists()) return f.readText()
        } catch (e: Exception) {
        }
        return formatLearned()
    }

    fun learnedPath(): String = try { LearnedFile.file(ctx).absolutePath } catch (e: Exception) { "" }

    /** Add the entries of another learned-words file that are not here yet (nothing is overwritten). Returns how many. */
    fun importLearned(text: String): Int {
        var n = 0
        val fresh = parseLearned(text)
        synchronized(learnedLock) {
            for (m in 0..2) fresh[m].forEach { (k, v) -> if (!learnedMap[m].containsKey(k)) { learnedMap[m][k] = v; n++ } }
        }
        if (n > 0) saveLearned()
        return n
    }

    /** Long-press in the suggestion bar: drop the learned entry that has this word on either side. */
    fun forgetLearned(s: String, mode: Int): Boolean {
        var any = false
        synchronized(learnedLock) {
            val m = learnedMap[mode.coerceIn(0, 2)]
            if (m.remove(userKey(s)) != null) any = true
            if (m.values.removeAll { it == s }) any = true
        }
        if (any) saveLearned()
        return any
    }

    /**
     * Called when a word was fixed from the suggestion bar. Only real mistakes / short forms are kept:
     * not a plain completion (hel -> hello), not a word that is already a real word, no digits.
     */
    fun learnPair(typed: String, actual: String, mode: Int): Boolean {
        if (!ready) return false
        val t = typed.trim()
        val a = actual.trim().let { if (isBn(it)) it else it.lowercase() }   // stored in lower case; the typed case is applied when it is used
        if (t.length < 2 || a.length < 2 || t.any { it.isDigit() } || a.any { it.isDigit() }) return false
        if (a.lowercase().startsWith(t.lowercase())) return false
        val k = userKey(t)
        if (k == userKey(a) || isKnown(t) || !isKnown(a)) return false
        val m = mode.coerceIn(0, 2)
        synchronized(learnedLock) {
            if (learnedMap[m][k] == a) return false
            learnedMap[m][k] = a
        }
        saveLearned()
        return true
    }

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
            for (m in 0..2) loadUser(m, seed = true)
            loadLearned()
            try {
                // older versions kept counted words here: promote the ones typed often enough into the dictionary files
                if (file.exists()) {
                    file.forEachLine {
                        val p = it.split('\t')
                        val n = p.getOrNull(1)?.toIntOrNull() ?: 0
                        val w = p.getOrNull(0) ?: ""
                        if (n >= minSeen && w.length >= 3 && !inDict(w)) {
                            if (isBn(w)) { addUser(Layouts.BIJOY, w, w); addUser(Layouts.AVRO, w, w) } else addUser(Layouts.EN, w, w)
                        }
                    }
                    file.delete()
                    for (m in 0..2) saveUser(m)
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

    /** Read one dictionary file. The first time, it is created from the bundled correction list. */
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
            if (f.exists()) f.forEachLine { l -> parseLine(l)?.let { p -> fresh[p.first] = p.second } }
            synchronized(user) {
                // the file wins over memory; words only known in memory are kept
                fresh.forEach { (k, v) -> user[mode][k] = v }
            }
            loadedAt[mode] = f.lastModified()
        } catch (e: Exception) {
        }
    }

    private fun saveUser(mode: Int) {
        try {
            val f = UserFiles.file(ctx, mode)
            if (f.exists() && f.lastModified() > loadedAt[mode]) loadUser(mode)   // the user edited it meanwhile: take their edits first
            val head = "# AnyBoard dictionary (${Layouts.name(mode)}). One entry per line:   typed = corrected\n" +
                "# New words you type are added as  word = word.  Change the right side to fix a word. Lines with # are ignored.\n"
            val body = synchronized(user) { user[mode].entries.joinToString("\n") { it.key + " = " + it.value } }
            f.writeText(head + body + "\n")
            loadedAt[mode] = f.lastModified()
        } catch (e: Exception) {
        }
    }

    /** Re-read the three files (after the user edited them). */
    fun reloadUser() {
        if (!ready) return
        reloadLearnedIfChanged()
        for (m in 0..2) {
            val f = UserFiles.file(ctx, m)
            if (!f.exists() || f.lastModified() > loadedAt[m]) loadUser(m, seed = true)
        }
    }

    private fun userKey(w: String) = if (isBn(w)) w else w.lowercase()

    private fun userRights(bangla: Boolean): Set<String> {
        val out = HashSet<String>()
        synchronized(user) {
            if (bangla) { out.addAll(user[Layouts.BIJOY].values); out.addAll(user[Layouts.AVRO].values) } else out.addAll(user[Layouts.EN].values)
        }
        return out
    }

    private fun inUser(k: String): Boolean = synchronized(user) {
        if (isBn(k)) user[Layouts.BIJOY].containsKey(k) || user[Layouts.AVRO].containsKey(k) || user[Layouts.BIJOY].containsValue(k) || user[Layouts.AVRO].containsValue(k)
        else user[Layouts.EN].containsKey(k) || user[Layouts.EN].containsValue(k)
    }

    /** What the user's file says this typed word should become (null = nothing to change). */
    fun mapped(word: String, mode: Int): String? {
        if (!ready || word.isEmpty()) return null
        val k = userKey(word)
        synchronized(learnedLock) { learnedMap[mode.coerceIn(0, 2)][k] }?.let { return if (isBn(word)) it else cased(it, word) }
        val v = synchronized(user) { user[mode.coerceIn(0, 2)][k] } ?: return null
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

    private fun sameConsonants(w: String, cons: String): Boolean {
        var j = 0
        for (c in w) {
            if (c in "aeiou") continue
            if (j >= cons.length || c != cons[j]) return false
            j++
        }
        return j == cons.length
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
            if (lw.length >= 2 && out.isEmpty() && lw.all { it.isLetter() && it !in "aeiou" }) {
                // typed without vowels (bngl): offer the words whose consonants are exactly these (bangla)
                for (w in en) {
                    if (out.size >= max) break
                    if (w.length > lw.length && w[0] == lw[0] && sameConsonants(w, lw)) add(cased(w, word))
                }
            } else if (lw.length == 1) {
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
        userRights(false).forEach { consider(it, 0) }
        en.forEachIndexed { i, w -> consider(w, i + 5) }
        return scored.sortedBy { it.second }.map { it.first }.distinct().take(max)
    }

    /**
     * Only unknown words are learned, and only after you typed them several times.
     * They are then written to the dictionary file of the keyboard you typed them on, as  word = word.
     */
    fun learn(w: String, mode: Int) {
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
            addUser(mode.coerceIn(0, 2), k, k)
            saveUser(mode.coerceIn(0, 2))
        } else learned[k] = n
    }

    /** Remove a learned word (long-press it in the suggestion bar). Only plain  word = word  lines are removed. */
    fun forget(w: String): Boolean {
        if (!ready) return false
        val k = userKey(w)
        typoSeen.remove(k)
        var had = learned.remove(k) != null
        for (m in 0..2) {
            val removed = synchronized(user) { if (user[m][k] == k) { user[m].remove(k); true } else false }
            if (removed) { had = true; saveUser(m) }
        }
        return had
    }

    fun clearLearned() {
        learned.clear()
        typoSeen.clear()
        for (m in 0..2) { synchronized(user) { user[m].entries.removeAll { it.key == it.value } }; saveUser(m) }
    }

    fun folderPath(): String = UserFiles.dir(ctx).absolutePath

    fun save() {}
}

/**
 * Where the learned-words file lives. Working copy: AnyBoard/anyboard_learned.txt (next to the pins file, survives uninstall)
 * when file access is allowed, else the app's own folder. Extra copy: the place the user chose in Settings.
 */
object LearnedFile {
    const val NAME = "anyboard_learned.txt"

    private fun shared(): File = File(android.os.Environment.getExternalStorageDirectory(), "AnyBoard/$NAME")
    private fun own(ctx: Context): File = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, NAME)

    fun file(ctx: Context): File {
        if (Backup.canAuto(ctx)) {
            val f = shared()
            f.parentFile?.mkdirs()
            val o = own(ctx)
            // file access was allowed after words were learned in the app's own folder: move them over once
            if (!f.exists() && o.exists()) try { o.copyTo(f) } catch (e: Exception) { }
            return f
        }
        return own(ctx)
    }

    private fun chosen(ctx: Context): Uri? = Prefs(ctx).s("learned_uri", "").takeIf { it.isNotEmpty() }?.let { Uri.parse(it) }

    /** after a fresh install: no working file yet, but a copy in the chosen place -> take it back */
    fun restoreIfMissing(ctx: Context) {
        try {
            val f = file(ctx)
            if (f.exists()) return
            val u = chosen(ctx) ?: return
            val text = ctx.contentResolver.openInputStream(u)?.use { it.bufferedReader(Charsets.UTF_8).readText() } ?: return
            if (text.isNotBlank()) { f.parentFile?.mkdirs(); f.writeText(text) }
        } catch (e: Exception) {
        }
    }

    /** the copy in the chosen place (background, so typing never waits for it) */
    fun copyOut(ctx: Context, text: String) {
        val u = chosen(ctx) ?: return
        Thread {
            try {
                val os = try { ctx.contentResolver.openOutputStream(u, "wt") } catch (e: Exception) { ctx.contentResolver.openOutputStream(u, "w") }
                os?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
            } catch (e: Exception) {
            }
        }.start()
    }
}
