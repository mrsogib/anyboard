package com.anyapps.anyboard

import android.content.Context
import android.util.Base64
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/** One plain-text file: learned words, pinned texts and pinned images (base64). */
object Backup {
    private const val MAGIC = "ANYBOARD-BACKUP 1"

    fun write(ctx: Context, out: OutputStream) {
        val w = out.bufferedWriter(Charsets.UTF_8)
        w.write(MAGIC); w.newLine()
        Dict.get(ctx).exportWords().forEach { (k, v) -> w.write("W\t$k\t$v"); w.newLine() }
        Store.read(Prefs(ctx)).filter { it.pin }.forEach { c ->
            if (c.kind == 0) {
                w.write("T\t" + Base64.encodeToString(c.data.toByteArray(Charsets.UTF_8), Base64.NO_WRAP) + "\t" + c.ts)
                w.newLine()
            } else {
                val f = File(Store.pinDir(ctx), c.data)
                if (f.exists()) {
                    w.write("I\t" + Base64.encodeToString(f.readBytes(), Base64.NO_WRAP) + "\t" + c.ts)
                    w.newLine()
                }
            }
        }
        w.flush()
    }

    fun read(ctx: Context, inp: InputStream): String {
        val prefs = Prefs(ctx)
        val dict = Dict.get(ctx)
        val clips = Store.read(prefs)
        var words = 0
        var texts = 0
        var imgs = 0
        var n = 0
        val r = inp.bufferedReader(Charsets.UTF_8)
        val head = r.readLine() ?: return "The file is empty"
        if (!head.startsWith("ANYBOARD-BACKUP")) return "This is not an AnyBoard backup file"
        r.forEachLine { line ->
            val p = line.split('\t')
            try {
                when (p[0]) {
                    "W" -> if (p.size >= 3) { dict.importWord(p[1], p[2].toIntOrNull() ?: 1); words++ }
                    "T" -> if (p.size >= 3) {
                        val t = String(Base64.decode(p[1], Base64.NO_WRAP), Charsets.UTF_8)
                        val old = clips.firstOrNull { it.kind == 0 && it.data == t }
                        if (old == null) { clips.add(Clip(p[2].toLongOrNull() ?: System.currentTimeMillis(), true, 0, t)); texts++ }
                        else old.pin = true
                    }
                    "I" -> if (p.size >= 3) {
                        val name = "r" + System.currentTimeMillis() + "_" + (n++) + ".jpg"
                        File(Store.pinDir(ctx), name).writeBytes(Base64.decode(p[1], Base64.NO_WRAP))
                        clips.add(Clip(p[2].toLongOrNull() ?: System.currentTimeMillis(), true, 1, name))
                        imgs++
                    }
                    else -> {}
                }
            } catch (e: Exception) {
            }
        }
        Store.write(prefs, clips)
        dict.save()
        return "Restored $words words, $texts pinned texts and $imgs pinned images"
    }
}
