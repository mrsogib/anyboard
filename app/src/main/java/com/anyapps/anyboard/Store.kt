package com.anyapps.anyboard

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
        } catch (e: Exception) {
        }
        return out
    }

    /**
     * One entry per text and per picture file. When the same thing is there twice, the newest one stays and takes over the pin
     * of the other, so a pinned item never shows up a second time.
     */
    fun dedupe(list: List<Clip>): ArrayList<Clip> {
        val out = ArrayList<Clip>()
        val seen = HashMap<String, Clip>()
        for (c in list) {
            val key = (if (c.kind == 1) "i:" else "t:") + (if (c.kind == 1) c.data else c.data.trim())
            val first = seen[key]
            if (first == null) { seen[key] = c; out.add(c) }
            else {
                if (c.pin) first.pin = true
            }
        }
        return out
    }

    // one writer at a time, and the new list goes to a temp file first, so the backup thread never reads a half-written file
    @Synchronized
    fun write(ctx: Context, list: List<Clip>) {
        try {
            val tmp = File(ctx.filesDir, "clips.dat.tmp")
            tmp.bufferedWriter(Charsets.UTF_8).use { w ->
                list.forEach {
                    w.write("${it.ts}\t${if (it.pin) 1 else 0}\t${it.kind}\t" + Base64.encodeToString(it.data.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
                    w.newLine()
                }
            }
            if (!tmp.renameTo(file(ctx))) { file(ctx).delete(); tmp.renameTo(file(ctx)) }
        } catch (e: Exception) {
        }
    }
}
