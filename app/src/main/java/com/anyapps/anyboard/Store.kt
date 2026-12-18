package com.anyapps.anyboard

import android.util.Log
import android.content.Context
import android.util.Base64
import java.io.File

/**
 * kind 0 = text (data = the text, any length)
 * kind 1 = image (data = absolute path of the image file; the app only links to it, it never copies it)
 */
class Clip(val ts: Long, var pin: Boolean, val kind: Int, val data: String)

object Store {
    private fun file(ctx: Context) = File(ctx.filesDir, "clips.dat")

    /** a text counts as the same text when only \r\n / \n or spaces at its ends differ */
    fun normText(t: String): String = t.replace("\r\n", "\n").replace('\r', '\n').trim()

    private fun key(c: Clip): String = if (c.kind == 0) "t" + normText(c.data) else "i" + c.data

    /**
     * Every item exactly once. If the same text / picture is there more than once, the newest copy is kept
     * and it gets the pin if any copy had it (a pin never creates a second visible item). True if something was removed.
     */
    fun dedupe(list: MutableList<Clip>): Boolean {
        val best = HashMap<String, Clip>()
        val pinned = HashSet<String>()
        for (c in list) {
            val k = key(c)
            if (c.pin) pinned.add(k)
            val b = best[k]
            if (b == null || c.ts > b.ts) best[k] = c
        }
        if (best.size == list.size) return false
        val it = list.iterator()
        while (it.hasNext()) { val c = it.next(); if (best[key(c)] !== c) it.remove() }
        for (c in list) if (key(c) in pinned) c.pin = true
        return true
    }

    @Synchronized
    fun read(ctx: Context): ArrayList<Clip> {
        val out = ArrayList<Clip>()
        try {
            val f = file(ctx)
            if (f.exists()) f.forEachLine { line ->
                val q = line.split('\t')
                if (q.size == 4) {
                    val ts = q[0].toLongOrNull()
                    if (ts != null) {
                        val d = String(Base64.decode(q[3], Base64.NO_WRAP), Charsets.UTF_8)
                        out.add(Clip(ts, q[1] == "1", q[2].toIntOrNull() ?: 0, d))
                    }
                }
            }
        } catch (e: Exception) { Log.w("AnyBoard", "read failed", e) }
        dedupe(out)
        return out
    }

    // one writer at a time, and the new list goes to a temp file first, so the backup thread never reads a half-written file
    /** Returns false when the list could not be saved (the previous file is then still intact, it is only replaced at the end). */
    @Synchronized
    fun write(ctx: Context, list: List<Clip>): Boolean {
        try {
            val tmp = File(ctx.filesDir, "clips.dat.tmp")
            tmp.bufferedWriter(Charsets.UTF_8).use { w ->
                list.forEach {
                    w.write("${it.ts}\t${if (it.pin) 1 else 0}\t${it.kind}\t" + Base64.encodeToString(it.data.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
                    w.newLine()
                }
            }
            if (!tmp.renameTo(file(ctx))) { file(ctx).delete(); tmp.renameTo(file(ctx)) }
            return true
        } catch (e: Exception) {
            android.util.Log.w("AnyBoard.Store", "could not save the clipboard list", e)
            return false
        }
    }
}
