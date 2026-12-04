package com.anyapps.anyboard

import android.content.Context
import java.io.File

/** kind 0 = text (data = the text), kind 1 = image (data = file name in the pins folder or a screenshot uri). */
class Clip(val ts: Long, var pin: Boolean, val kind: Int, val data: String)

object Store {
    fun pinDir(ctx: Context): File {
        val d = File(ctx.filesDir, "pins")
        if (!d.exists()) d.mkdirs()
        return d
    }

    fun read(p: Prefs): ArrayList<Clip> {
        val out = ArrayList<Clip>()
        p.s("clips2", "").split('\u0001').forEach { line ->
            val q = line.split('\u0002')
            if (q.size == 4) {
                val ts = q[0].toLongOrNull()
                if (ts != null) out.add(Clip(ts, q[1] == "1", q[2].toIntOrNull() ?: 0, q[3]))
            }
        }
        return out
    }

    fun write(p: Prefs, list: List<Clip>) {
        p.put("clips2", list.joinToString("\u0001") {
            "${it.ts}\u0002${if (it.pin) 1 else 0}\u0002${it.kind}\u0002${it.data.replace('\u0001', ' ').replace('\u0002', ' ')}"
        })
    }
}
