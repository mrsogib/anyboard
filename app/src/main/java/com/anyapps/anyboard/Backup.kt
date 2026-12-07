package com.anyapps.anyboard

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.util.Base64
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/** One plain-text file: learned words, pinned texts and links to pinned image files. */
object Backup {
    private const val MAGIC = "ANYBOARD-BACKUP 2"

    fun autoFile(): File = File(Environment.getExternalStorageDirectory(), "AnyBoard/anyboard_backup.txt")

    /** True once the user has allowed file access, so the app can save and restore the file by itself. */
    fun canAuto(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else ctx.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    fun ready(ctx: Context) = Dict.get(ctx).isReady()

    fun writeAuto(ctx: Context): Boolean {
        if (!canAuto(ctx) || !ready(ctx)) return false
        return try {
            val f = autoFile()
            f.parentFile?.mkdirs()
            f.outputStream().use { write(ctx, it) }
            true
        } catch (e: Exception) {
            false
        }
    }

    fun restoreAuto(ctx: Context): String? {
        if (!canAuto(ctx)) return null
        val f = autoFile()
        if (!f.exists()) return null
        return try { f.inputStream().use { read(ctx, it) } } catch (e: Exception) { null }
    }

    /** Merge the saved file once after a fresh install, before anything can overwrite it. */
    fun restoreOnce(ctx: Context) {
        val p = Prefs(ctx)
        if (p.b("restored", false) || !canAuto(ctx)) return
        restoreAuto(ctx)
        p.put("restored", true)
    }

    fun write(ctx: Context, out: OutputStream) {
        val w = out.bufferedWriter(Charsets.UTF_8)
        w.write(MAGIC); w.newLine()
        Dict.get(ctx).exportWords().forEach { (k, v) -> w.write("W\t$k\t$v"); w.newLine() }
        Store.read(ctx).filter { it.pin }.forEach { c ->
            if (c.kind == 0) {
                w.write("T\t" + Base64.encodeToString(c.data.toByteArray(Charsets.UTF_8), Base64.NO_WRAP) + "\t" + c.ts)
            } else {
                w.write("I\t" + c.data + "\t" + c.ts)
            }
            w.newLine()
        }
        w.flush()
    }

    fun read(ctx: Context, inp: InputStream): String {
        val dict = Dict.get(ctx)
        val clips = Store.read(ctx)
        var words = 0
        var texts = 0
        var imgs = 0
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
                        if (clips.none { it.kind == 1 && it.data == p[1] }) {
                            clips.add(Clip(p[2].toLongOrNull() ?: System.currentTimeMillis(), true, 1, p[1]))
                            imgs++
                        }
                    }
                    else -> {}
                }
            } catch (e: Exception) {
            }
        }
        Store.write(ctx, clips)
        dict.save()
        return "Restored $words words, $texts pinned texts and $imgs pinned image links"
    }
}
