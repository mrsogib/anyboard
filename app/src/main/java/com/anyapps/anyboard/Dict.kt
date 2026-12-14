package com.anyapps.anyboard

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.util.Log
import java.io.File
import java.util.TreeMap
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * The words AnyBoard knows, and everything it does with them: completions, spelling fixes, auto-correct, glide typing.
 *
 * Two sources:
 *  1. BUILT-IN lists in assets (read-only): `en_words.txt` (about 9,000 everyday English words and their forms,
 *     most common first, so the order is the ranking) and `bn_words.txt` (Bangla).
 *  2. The user's own file, `anyboard_learned.txt` (see [LearnedFile]): corrections ("teh = the") and words the user
 *     taught the keyboard. It is created from the bundled lists `en_autocorrect.txt` / `bn_autocorrect.txt` the first time.
 *
 * The built-in English list is intentionally small. A word that is not in it is not an error: the user teaches it once
 * (tap the left, typed suggestion; or Backspace right after an auto-correction; or just type it a few times) and it
 * is known from then on.
 *
 * Performance: the lists load on a background thread so the keyboard appears at once, and every lookup that runs per
 * keystroke is indexed (sorted arrays + binary search, hash sets) instead of scanning the whole list.
 */
class Dict(private val ctx: Context) {

    // ---------------------------------------------------------------- built-in lists and their indexes
    private val en = ArrayList<String>()             // most common first: the position IS the rank
    private val bn = ArrayList<String>()
    private val bnSkel = ArrayList<String>()         // loose phonetic skeleton of each Bangla word (see [skel])
    private val enSet = HashSet<String>()
    private val bnSet = HashSet<String>()
    private var enAlpha = IntArray(0)                // word numbers sorted A..Z: any prefix is one contiguous range
    private var bnAlpha = IntArray(0)                // word numbers sorted by skeleton
    private val byFirstLen = HashMap<Int, ArrayList<Int>>()   // first letter + length -> word numbers (spelling fixes)
    private val bnByLen = HashMap<Int, ArrayList<Int>>()      // length -> word numbers (spelling fixes)
    private val byFirstLast = HashMap<Int, ArrayList<Int>>()  // first + last letter -> word numbers (glide typing)

    @Volatile private var ready = false
    fun isReady() = ready

    companion object {
        private const val TAG = "AnyBoard.Dict"
        @Volatile private var inst: Dict? = null
        fun get(c: Context): Dict = inst ?: synchronized(this) {
            inst ?: Dict(c.applicationContext).also { inst = it }
        }

        /** Index of the file section a keyboard uses: 0 = [English], 1 = [Bangla] (Bijoy and Avro share it). */
        fun slot(mode: Int) = if (mode == Layouts.EN) 0 else 1
    }

    // ---------------------------------------------------------------- the user's file (typed = right)
    // learnedMap[slot][typed] = right.   typed == right means "this word is correct" (never changed, offered as a suggestion).
    private val learnedMap = Array(2) { TreeMap<String, String>() }
    private val rights = Array(2) { HashSet<String>() }      // every right-hand side + every word-on-its-own: O(1) "is it known"
    private val rightsSorted = Array(2) { ArrayList<String>() }   // the same, sorted, for prefix lookups
    private val learnedLock = Any()
    @Volatile private var learnedAt = 0L

    private fun userKey(w: String) = if (isBn(w)) w else w.lowercase()

    private fun rebuildRights() {
        synchronized(learnedLock) {
            for (s in 0..1) {
                rights[s].clear()
                learnedMap[s].forEach { (_, v) -> rights[s].add(userKey(v)) }
                rightsSorted[s].clear()
                rightsSorted[s].addAll(rights[s].sorted())
            }
        }
    }

    private fun parseLearned(text: String): Array<TreeMap<String, String>> {
        val out = Array(2) { TreeMap<String, String>() }
        var s = 0
        for (raw in text.split("\n")) {
            val t = raw.trim().trimStart('\uFEFF')
            if (t.isEmpty() || t.startsWith("#")) continue
            if (t.startsWith("[") && t.endsWith("]")) {
                // [English] = slot 0. Anything else ([Bangla], and the old [Bijoy] / [Avro]) = slot 1.
                s = if (t.lowercase().contains("english")) 0 else 1
                continue
            }
            val i = t.indexOf('=')
            val l = (if (i < 0) t else t.substring(0, i)).trim()
            val r = (if (i < 0) "" else t.substring(i + 1).trim()).ifEmpty { l }   // a word on its own = "word = word"
            if (l.isEmpty()) continue
            out[s][userKey(l)] = r
        }
        return out
    }

    private fun formatLearned(): String {
        val sb = StringBuilder()
        sb.append("# AnyBoard learned words  (file: ").append(LearnedFile.NAME).append(")\n")
        sb.append("#\n")
        sb.append("# HOW TO READ THIS FILE\n")
        sb.append("#   typed = right    A mistake or a short form on the left, the word you want on the right.\n")
        sb.append("#                    After you type the left side and press Space, AnyBoard puts the right side.\n")
        sb.append("#                    Examples:   teh = the      bngl = bangla\n")
        sb.append("#   word             A word on its own line (or  word = word ) means \"this word is correct\":\n")
        sb.append("#                    it is never auto-corrected and it is offered as a suggestion.\n")
        sb.append("#   [English]        The lines below it are used by the English keyboard.\n")
        sb.append("#   [Bangla]         The lines below it are used by BOTH Bijoy and Avro (they type the same Bangla words).\n")
        sb.append("#   # text          A line that starts with # is a comment and is ignored.\n")
        sb.append("#\n")
        sb.append("# Capitals on the left do not matter (Teh = the). Your capitals are kept: Teh becomes The, TEH becomes THE.\n")
        sb.append("# New lines appear here when you fix a word from the suggestion bar, tap the left (typed) suggestion,\n")
        sb.append("# press Backspace right after an auto-correction, or type the same new word a few times.\n")
        sb.append("# You may edit this file with any editor. The keyboard reads it again every time it appears;\n")
        sb.append("# a line you delete is forgotten. A copy is also kept in the place chosen in Settings, and\n")
        sb.append("# is restored from there after a reinstall.\n")
        synchronized(learnedLock) {
            for (s in 0..1) {
                sb.append("\n[").append(if (s == 0) "English" else "Bangla").append("]\n")
                learnedMap[s].forEach { (k, v) -> sb.append(k).append(" = ").append(v).append("\n") }
            }
        }
        return sb.toString()
    }

    /** First start: nothing saved yet, so begin with the bundled correction lists. */
    private fun seedLearned() {
        synchronized(learnedLock) {
            fun seed(asset: String, s: Int) {
                try {
                    ctx.assets.open(asset).bufferedReader().forEachLine { line ->
                        val t = line.trim()
                        val i = t.indexOf('=')
                        if (t.isEmpty() || t.startsWith("#") || i <= 0) return@forEachLine
                        val l = t.substring(0, i).trim()
                        val r = t.substring(i + 1).trim()
                        if (l.isNotEmpty() && r.isNotEmpty()) learnedMap[s][userKey(l)] = r
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "could not read bundled list $asset", e)
                }
            }
            seed("en_autocorrect.txt", 0)
            seed("bn_autocorrect.txt", 1)
        }
    }

    /** Read the file again. What is in memory is REPLACED by what is in the file, so a line the user deleted is forgotten. */
    fun loadLearned() {
        try {
            LearnedFile.restoreIfMissing(ctx)
            val f = LearnedFile.file(ctx)
            if (!f.exists()) {
                learnedAt = 0L
                synchronized(learnedLock) { learnedMap.forEach { it.clear() } }
                seedLearned()
                rebuildRights()
                saveLearned()
                return
            }
            val fresh = parseLearned(f.readText())
            synchronized(learnedLock) { for (s in 0..1) { learnedMap[s].clear(); learnedMap[s].putAll(fresh[s]) } }
            rebuildRights()
            learnedAt = f.lastModified()
        } catch (e: Exception) {
            Log.w(TAG, "could not read the learned-words file", e)
        }
    }

    /** Called whenever the keyboard appears: pick up edits made with a file editor. */
    fun reloadFiles() {
        if (!ready) return
        try {
            val f = LearnedFile.file(ctx)
            if (!f.exists() || f.lastModified() != learnedAt) loadLearned()
        } catch (e: Exception) {
            Log.w(TAG, "reload failed", e)
        }
    }

    /** Write the working file and the copy in the place the user chose. */
    fun saveLearned() {
        synchronized(learnedLock) {
            val text = formatLearned()
            try {
                val f = LearnedFile.file(ctx)
                f.parentFile?.mkdirs()
                f.writeText(text)
                learnedAt = f.lastModified()
            } catch (e: Exception) {
                Log.w(TAG, "could not write the learned-words file", e)
            }
            LearnedFile.copyOut(ctx, text)
        }
    }

    // typing must never wait for the disk: saves caused by typing go through one background thread
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "anyboard-dict-io").also { it.priority = Thread.MIN_PRIORITY } }
    @Volatile private var savePending = false
    private fun saveSoon() {
        if (savePending) return
        savePending = true
        io.execute { savePending = false; saveLearned() }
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
                Log.w(TAG, "could not write the learned-words file", e)
            }
            val fresh = parseLearned(text)
            for (s in 0..1) { learnedMap[s].clear(); learnedMap[s].putAll(fresh[s]) }
            LearnedFile.copyOut(ctx, text)
        }
        rebuildRights()
    }

    fun learnedFileText(): String {
        try {
            val f = LearnedFile.file(ctx)
            if (f.exists()) return f.readText()
        } catch (e: Exception) {
            Log.w(TAG, "could not read the learned-words file", e)
        }
        return formatLearned()
    }

    fun learnedPath(): String = try { LearnedFile.file(ctx).absolutePath } catch (e: Exception) { "" }

    /** Add the entries of another learned-words file that are not here yet (nothing is overwritten). Returns how many. */
    fun importLearned(text: String): Int {
        var n = 0
        val fresh = parseLearned(text)
        synchronized(learnedLock) {
            for (s in 0..1) fresh[s].forEach { (k, v) -> if (!learnedMap[s].containsKey(k)) { learnedMap[s][k] = v; n++ } }
        }
        if (n > 0) { rebuildRights(); saveLearned() }
        return n
    }

    /** Long-press in the suggestion bar: drop the entry that has this word on either side. */
    fun forgetLearned(w: String, mode: Int): Boolean {
        var any = false
        val k = userKey(w)
        synchronized(learnedLock) {
            val m = learnedMap[slot(mode)]
            if (m.remove(k) != null) any = true
            if (m.values.removeAll { userKey(it) == k }) any = true
        }
        if (synchronized(seen) { seen.remove(k) } != null) { any = true; seenDirty = true }
        if (any) { rebuildRights(); saveSoon() }
        return any
    }

    /** Settings: forget the words the keyboard learned or you taught ("word = word" lines). Corrections ("teh = the") stay. */
    fun clearLearned() {
        synchronized(learnedLock) { for (s in 0..1) learnedMap[s].entries.removeAll { it.key == it.value } }
        synchronized(seen) { seen.clear() }
        seenDirty = true
        rebuildRights()
        saveLearned()
        flush()
    }

    /**
     * The user fixed a word from the suggestion bar (typed -> actual). Kept only when it is a real mistake or a short form:
     * not a plain completion (hel -> hello), not a word that is already a real word, no digits.
     */
    fun learnPair(typed: String, actual: String, mode: Int): Boolean {
        if (!ready) return false
        val t = typed.trim()
        val a = actual.trim().let { if (isBn(it)) it else it.lowercase() }   // stored in lower case; the typed case is applied when used
        if (t.length < 2 || a.length < 2 || t.any { it.isDigit() } || a.any { it.isDigit() }) return false
        if (a.lowercase().startsWith(t.lowercase())) return false
        val k = userKey(t)
        if (k == userKey(a) || isKnown(t) || !isKnown(a)) return false
        synchronized(learnedLock) {
            val m = learnedMap[slot(mode)]
            if (m[k] == a) return false
            m[k] = a
        }
        rebuildRights()
        saveSoon()
        return true
    }

    /**
     * The user clearly meant this word: they tapped the left (typed) suggestion, or pressed Backspace right after the
     * keyboard "corrected" it. It is written as  word = word  so it is known and never changed again.
     */
    fun teach(word: String, mode: Int): Boolean {
        if (!ready) return false
        val w = word.trim()
        if (w.length < 2 || w.any { it.isDigit() || !it.isLetter() && it != '\'' }) return false
        val k = userKey(w)
        if (isKnown(k)) return false
        synchronized(learnedLock) { learnedMap[slot(mode)][k] = k }
        synchronized(seen) { seen.remove(k) }
        rebuildRights()
        saveSoon()
        return true
    }

    // ---------------------------------------------------------------- learning on the go
    // An unknown word you type again and again is taught automatically: 3 times, or 6 times when it looks like a typo of a
    // real word. The counts are kept between sessions in a small private file, so "a few days of typing" is enough.
    private val seen = HashMap<String, Int>()
    @Volatile private var seenDirty = false
    private val seenFile = File(ctx.filesDir, "seen_words.txt")

    private fun loadSeen() {
        try {
            if (seenFile.exists()) seenFile.forEachLine {
                val p = it.split('\t')
                val n = p.getOrNull(1)?.toIntOrNull() ?: return@forEachLine
                if (p[0].isNotEmpty()) seen[p[0]] = n
            }
        } catch (e: Exception) {
            Log.w(TAG, "could not read the word counts", e)
        }
    }

    /** Write the word counts if they changed (called when the keyboard closes). */
    fun flush() {
        if (!seenDirty) return
        seenDirty = false
        val snapshot = synchronized(seen) {
            if (seen.size > 3000) seen.entries.removeAll { it.value <= 1 }   // keep the file small: drop the one-time words
            seen.entries.joinToString("\n") { it.key + "\t" + it.value }
        }
        io.execute {
            try { seenFile.writeText(snapshot) } catch (e: Exception) { Log.w(TAG, "could not save the word counts", e) }
        }
    }

    /** Called for every finished word that was left as typed. */
    fun learn(w: String, mode: Int) {
        if (!ready || w.length < 3 || !w.all { it.isLetter() }) return
        val k = userKey(w)
        if (isKnown(k)) return
        val need = if (mode == Layouts.EN && likelyTypo(k)) 6 else 3
        val n = synchronized(seen) { (seen[k] ?: 0) + 1 }
        if (n >= need) {
            synchronized(seen) { seen.remove(k) }
            teach(k, mode)
        } else synchronized(seen) { seen[k] = n }
        seenDirty = true
    }

    // ---------------------------------------------------------------- loading
    private fun loadAll() {
        try {
            load("en_words.txt", en)
            load("bn_words.txt", bn)
            for (i in en.indices) {
                val w = en[i]
                enSet.add(w)
                byFirstLen.getOrPut(w[0].code * 32 + minOf(w.length, 31)) { ArrayList() }.add(i)
                byFirstLast.getOrPut(w[0].code * 65536 + w.last().code) { ArrayList() }.add(i)
            }
            enAlpha = en.indices.sortedWith(compareBy({ en[it] }, { it })).toIntArray()
            for (i in bn.indices) {
                bnSet.add(bn[i])
                bnSkel.add(skel(bn[i]))
                bnByLen.getOrPut(minOf(bn[i].length, 63)) { ArrayList() }.add(i)
            }
            bnAlpha = bn.indices.sortedWith(compareBy({ bnSkel[it] }, { it })).toIntArray()
            loadSeen()
            loadLearned()
        } catch (t: Throwable) {
            Log.e(TAG, "loading the word lists failed", t)
        }
        ready = true
    }

    private fun load(name: String, out: ArrayList<String>) {
        try {
            ctx.assets.open(name).bufferedReader().useLines { ls ->
                val seenLine = HashSet<String>()
                ls.map { it.trim() }.filter { it.isNotEmpty() && seenLine.add(it) }.forEach { out.add(it) }
            }
        } catch (e: Exception) {
            Log.w(TAG, "could not read $name", e)
        }
    }

    // ---------------------------------------------------------------- small helpers
    private fun isBn(w: String) = w.isNotEmpty() && w[0].code in 0x0980..0x09FF

    private fun cased(w: String, typed: String): String =
        if (typed.isEmpty()) w
        else if (typed.length > 1 && typed.all { it.isUpperCase() }) w.uppercase()
        else if (typed[0].isUpperCase()) w.replaceFirstChar { it.uppercase() }
        else w

    /** Loose phonetic skeleton so "kal" can also suggest কল / কালো etc. (vowel signs dropped, look-alike letters merged). */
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

    private fun sameConsonants(w: String, cons: String): Boolean {
        var j = 0
        for (c in w) {
            if (c in "aeiou") continue
            if (j >= cons.length || c != cons[j]) return false
            j++
        }
        return j == cons.length
    }

    /** First position in [idx] (sorted by [key]) whose key is >= [prefix]. */
    private inline fun lowerBound(idx: IntArray, prefix: String, key: (Int) -> String): Int {
        var lo = 0
        var hi = idx.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (key(idx[mid]) < prefix) lo = mid + 1 else hi = mid
        }
        return lo
    }

    // Damerau-style distance (a swap of two neighbours is one edit), stops early above max.
    // The work arrays are per thread, so the keyboard thread and any other caller never share them.
    private val dWork = object : ThreadLocal<Array<IntArray>>() { override fun initialValue() = Array(3) { IntArray(48) } }

    private fun dist(a: String, b: String, max: Int): Int {
        val n = a.length
        val m = b.length
        if (abs(n - m) > max || n > 44 || m > 44) return max + 1
        val w = dWork.get()!!
        var prev2 = w[0]
        var prev = w[1]
        var cur = w[2]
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

    /** Is this unknown word only one edit away from a real one (so it is probably a typo, not a new word)? */
    private fun likelyTypo(w: String): Boolean {
        if (w.isEmpty() || isBn(w)) return false
        val f = w[0].code * 32
        for (len in maxOf(1, w.length - 1)..minOf(31, w.length + 1)) {
            val b = byFirstLen[f + len] ?: continue
            for (idx in b) if (dist(en[idx], w, 1) <= 1) return true
        }
        return false
    }

    // ---------------------------------------------------------------- questions the keyboard asks
    fun isKnown(word: String): Boolean {
        if (!ready) return true
        val k = userKey(word)
        val s = if (isBn(word)) 1 else 0
        if (s == 1 && bnSet.contains(word)) return true
        if (s == 0 && enSet.contains(k)) return true
        synchronized(learnedLock) { return rights[s].contains(k) || learnedMap[s].containsKey(k) }
    }

    /** What the user's file says this typed word should become (null = nothing to change). */
    fun mapped(word: String, mode: Int): String? {
        if (!ready || word.isEmpty()) return null
        val k = userKey(word)
        val v = synchronized(learnedLock) { learnedMap[slot(mode)][k] } ?: return null
        return if (v == k) null else if (isBn(word)) v else cased(v, word)
    }

    /**
     * Word to put in place of the typed one when Space is pressed (null = leave it).
     * 1. The user's file decides first ("teh = the").
     * 2. English only: an unknown word of 4+ letters that is exactly one edit from a built-in word becomes the most
     *    common such word. Capitalised words in mid-sentence (names) and ALL-CAPS words (acronyms) are left alone:
     *    pass [sentenceStart] = true only when the word starts a sentence, because there a capital means nothing.
     */
    fun correct(word: String, mode: Int, sentenceStart: Boolean = true): String? {
        if (!ready || word.length < 2) return null
        mapped(word, mode)?.let { return it }
        if (mode != Layouts.EN || word.length < 4 || !word.all { it in 'a'..'z' || it in 'A'..'Z' } || isKnown(word)) return null
        if (word.all { it.isUpperCase() }) return null
        if (word[0].isUpperCase() && !sentenceStart) return null
        val lw = word.lowercase()
        val f = lw[0].code * 32
        var best = -1
        for (len in (lw.length - 1)..(lw.length + 1)) {
            val b = byFirstLen[f + minOf(len, 31)] ?: continue
            for (idx in b) if ((best < 0 || idx < best) && dist(en[idx], lw, 1) == 1) best = idx
        }
        return if (best >= 0) cased(en[best], word) else null
    }

    /** Words that start with what you typed: the user's own words first, then the built-in list (most common first). */
    fun suggest(word: String, bangla: Boolean, max: Int = 3): List<String> {
        val out = ArrayList<String>()
        if (!ready || word.isEmpty()) return out
        fun add(w: String) { if (out.size < max && w != word && w !in out) out.add(w) }
        if (bangla) {
            val k = skel(word)
            synchronized(learnedLock) { rightsSorted[1].filter { skel(it).startsWith(k) } }.forEach { add(it) }
            var p = lowerBound(bnAlpha, k) { bnSkel[it] }
            val best = ArrayList<Int>()
            while (p < bnAlpha.size && bnSkel[bnAlpha[p]].startsWith(k)) { best.add(bnAlpha[p]); p++ }
            best.sort()   // lowest word number = most common
            for (i in best) add(bn[i])
        } else {
            val lw = word.lowercase()
            synchronized(learnedLock) {
                val l = rightsSorted[0]
                var lo = 0
                var hi = l.size
                while (lo < hi) { val mid = (lo + hi) ushr 1; if (l[mid] < lw) lo = mid + 1 else hi = mid }
                while (lo < l.size && l[lo].startsWith(lw)) { add(cased(l[lo], word)); lo++ }
            }
            if (lw.length >= 2 && out.isEmpty() && lw.all { it.isLetter() && it !in "aeiou" }) {
                // typed without vowels (bngl): offer the words whose consonants are exactly these (bangla)
                for (w in en) {
                    if (out.size >= max) break
                    if (w.length > lw.length && w[0] == lw[0] && sameConsonants(w, lw)) add(cased(w, word))
                }
            } else {
                var p = lowerBound(enAlpha, lw) { en[it] }
                val best = ArrayList<Int>()
                while (p < enAlpha.size && en[enAlpha[p]].startsWith(lw)) { if (en[enAlpha[p]].length > lw.length) best.add(enAlpha[p]); p++ }
                best.sort()
                for (i in best) add(cased(en[i], word))
            }
        }
        return out
    }

    /** Words one or two edits away: what you probably meant. */
    private fun corrections(word: String, bangla: Boolean): List<String> {
        val res = ArrayList<Pair<String, Int>>()
        val max = if (word.length >= 6) 2 else 1
        if (bangla) {
            for (len in maxOf(1, word.length - max)..minOf(63, word.length + max)) {
                val b = bnByLen[len] ?: continue
                for (i in b) {
                    val dd = dist(bn[i], word, max)
                    if (dd in 1..max) res.add(Pair(bn[i], dd * 100000 + i))
                }
            }
            synchronized(learnedLock) { rightsSorted[1].toList() }.forEach {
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
            synchronized(learnedLock) { rightsSorted[0].toList() }.forEach {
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

    /**
     * A longer list for the "more" arrow of the suggestion bar (Gboard style): completions first, then spelling fixes.
     * Never contains the typed word itself.
     */
    fun more(word: String, bangla: Boolean, mode: Int, max: Int = 10): List<String> {
        if (!ready || word.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>()
        mapped(word, mode)?.let { out.add(it) }
        out.addAll(suggest(word, bangla, max))
        if (out.size < max && word.length >= 2) out.addAll(corrections(word, bangla))
        out.remove(word)
        return out.take(max)
    }

    /** Glide typing: seq = letters of keys the finger passed over. Only words with the same first and last letter are tried. */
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
        synchronized(learnedLock) { rightsSorted[0].toList() }.forEach { consider(it, 0) }
        byFirstLast[f.code * 65536 + l.code]?.forEach { consider(en[it], it + 5) }
        return scored.sortedBy { it.second }.map { it.first }.distinct().take(max)
    }

    // KEEP THIS LAST: properties are initialised top to bottom, and the loader thread uses all of them.
    init {
        val t = Thread { loadAll() }
        t.priority = Thread.MIN_PRIORITY
        t.start()
    }
}

/**
 * Where the learned-words file lives. Working copy: AnyApps/AnyBoard/anyboard_learned.txt (next to the pins file, survives uninstall)
 * when file access is allowed, else the app's own folder. Extra copy: the place the user chose in Settings.
 */
object LearnedFile {
    const val NAME = "anyboard_learned.txt"
    private const val TAG = "AnyBoard.LearnedFile"

    // CHANGE [14 Dec 2026, files folder] WHAT / WHY / WHEN: same as Backup.autoFile: the file is now in AnyApps/AnyBoard/ (OLD: AnyBoard/); a
    // file that is still only in the old place is copied over once, every time the learned-words file is opened.
    private fun shared(): File {
        val root = Environment.getExternalStorageDirectory()
        val f = File(root, "${Backup.SHARED_DIR}/$NAME")
        val old = File(root, "AnyBoard/$NAME")
        if (!f.exists() && old.exists()) try { f.parentFile?.mkdirs(); old.copyTo(f) } catch (e: Exception) { Log.w(TAG, "could not copy the learned file over", e) }
        return f
    }
    private fun own(ctx: Context): File = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, NAME)

    fun file(ctx: Context): File {
        if (Backup.canAuto(ctx)) {
            val f = shared()
            f.parentFile?.mkdirs()
            val o = own(ctx)
            // file access was allowed after words were learned in the app's own folder: move them over once
            if (!f.exists() && o.exists()) try { o.copyTo(f) } catch (e: Exception) { Log.w(TAG, "could not move the file", e) }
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
            Log.w(TAG, "could not restore from the chosen place", e)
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
                Log.w(TAG, "could not write the copy in the chosen place", e)
            }
        }.start()
    }
}
