package com.anyapps.anyboard

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * One plain-text file with every pinned text (exactly as it is) and the full path + file name of every pinned picture.
 * It is rewritten each time something is pinned or unpinned, so it can bring the pins back after a reinstall.
 *
 *   >>> TEXT <time>
 *   the text, any number of lines
 *   >>> IMAGE <time> <path of the picture file>
 */
object Backup {
    private const val MAGIC = "ANYBOARD-PINS 1"
    private const val MARK = ">>> "

    /** Shared-storage copy (survives uninstall). Needs file access. */
    fun autoFile(): File = File(Environment.getExternalStorageDirectory(), "AnyBoard/anyboard_pins.txt")

    private fun localFile(ctx: Context): File = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "anyboard_pins.txt")

    fun canAuto(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else ctx.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    /** the file the user chose in Settings (any folder), if any */
    private fun chosenUri(ctx: Context): Uri? = Prefs(ctx).s("backup_uri", "").takeIf { it.isNotEmpty() }?.let { Uri.parse(it) }

    /** the extra copy of the learned-words file the user chose in Settings (one file, any folder), if any */
    private fun learnedUri(ctx: Context): Uri? = Prefs(ctx).s("learned_uri", "").takeIf { it.isNotEmpty() }?.let { Uri.parse(it) }

    fun hasLearnedCopy(ctx: Context): Boolean = learnedUri(ctx) != null

    /**
     * learned.txt normally lives in AnyBoard/dictionary (shared storage, so it survives an uninstall once file access is allowed).
     * This writes one more copy into the place the user chose. Called after every change, on a background thread.
     */
    fun mirrorLearned(ctx: Context, f: File) {
        val u = learnedUri(ctx) ?: return
        try {
            if (!f.exists()) return
            val os = try { ctx.contentResolver.openOutputStream(u, "wt") } catch (e: Exception) { ctx.contentResolver.openOutputStream(u, "w") }
            os?.use { out -> f.inputStream().use { it.copyTo(out) } }
        } catch (e: Exception) {
        }
    }

    /** Fresh install: if learned.txt is missing, the copy in the chosen place (when it is set up again) brings it back. */
    fun restoreLearned(ctx: Context, f: File) {
        if (f.exists()) return
        val u = learnedUri(ctx) ?: return
        try {
            val t = ctx.contentResolver.openInputStream(u)?.use { it.bufferedReader(Charsets.UTF_8).readText() } ?: return
            if (t.isNotBlank()) f.writeText(t)
        } catch (e: Exception) {
        }
    }

    /** Writes the pins file to every place that is set up. Returns a short description of where it went. */
    fun sync(ctx: Context): String? {
        if (!Prefs(ctx).b("restored", false)) restoreOnce(ctx)   // a pending restore is tried first, so the file never stays stuck waiting for it
        val clips = Store.read(ctx)
        // Until the old pins file has been read once (restoreOnce), the shared / chosen files are never overwritten:
        // a fresh install has no pins yet and would replace the saved ones with an empty list.
        val safe = Prefs(ctx).b("restored", false)
        var where: String? = null
        if (safe && canAuto(ctx)) try {
            val f = autoFile()
            f.parentFile?.mkdirs()
            f.outputStream().use { write(clips, it) }
            where = f.absolutePath
        } catch (e: Exception) {
        }
        if (safe) chosenUri(ctx)?.let { u ->
            try {
                val os = try { ctx.contentResolver.openOutputStream(u, "wt") } catch (e: Exception) { ctx.contentResolver.openOutputStream(u, "w") }
                os?.use { write(clips, it) }
                where = where ?: u.toString()
            } catch (e: Exception) {
            }
        }
        if (where == null) try {
            val f = localFile(ctx)
            f.outputStream().use { write(clips, it) }
            where = f.absolutePath
        } catch (e: Exception) {
        }
        return where
    }

    fun write(clips: List<Clip>, out: OutputStream) {
        val w = out.bufferedWriter(Charsets.UTF_8)
        w.write(MAGIC); w.newLine()
        w.write("# Pinned texts are saved exactly as they are. Pinned pictures only list where the picture file is."); w.newLine()
        clips.filter { it.pin }.forEach { c ->
            if (c.kind == 0) {
                w.write(MARK + "TEXT " + c.ts); w.newLine()
                // a text line that itself starts with ">>>" gets one extra leading space (removed again when reading)
                c.data.split("\n").forEach { l -> w.write(if (l.trimStart(' ').startsWith(">>>")) " $l" else l); w.newLine() }
            } else {
                w.write(MARK + "IMAGE " + c.ts + " " + c.data); w.newLine()
            }
        }
        w.flush()
    }

    fun read(ctx: Context, inp: InputStream): String {
        val clips = Store.read(ctx)
        var texts = 0
        var imgs = 0
        // split on \n only (not on \r), so a text that contains \r\n is restored exactly as it was saved
        val lines = inp.bufferedReader(Charsets.UTF_8).readText().split("\n").toMutableList()
        if (lines.isNotEmpty() && lines.last().isEmpty()) lines.removeAt(lines.size - 1)   // the newline after the last line
        if (lines.isEmpty()) return "The file is empty"
        val head = lines[0].trimStart('\uFEFF').trimEnd('\r')
        if (!head.startsWith("ANYBOARD-")) return "This is not an AnyBoard pins file"
        var ts = 0L
        var body: ArrayList<String>? = null
        fun finishText() {
            val b = body ?: return
            val t = b.joinToString("\n")
            body = null
            if (t.isBlank()) return
            val old = clips.firstOrNull { it.kind == 0 && (it.data == t || it.data.trim() == t.trim()) }
            if (old == null) { clips.add(Clip(ts, true, 0, t)); texts++ } else old.pin = true   // the item that is already there takes the pin
        }
        for (i in 1 until lines.size) {
            val line = lines[i]
            if (line.startsWith(MARK)) {
                finishText()
                val p = line.substring(MARK.length).trimEnd('\r').split(' ', limit = 3)
                if (p[0] == "TEXT") { ts = p.getOrNull(1)?.toLongOrNull() ?: System.currentTimeMillis(); body = ArrayList() }
                else if (p[0] == "IMAGE" && p.size == 3) {
                    val old = clips.firstOrNull { it.kind == 1 && it.data == p[2] }
                    if (old == null) {
                        clips.add(Clip(p[1].toLongOrNull() ?: System.currentTimeMillis(), true, 1, p[2]))
                        imgs++
                    } else old.pin = true
                }
            } else {
                body?.add(if (line.startsWith(" ") && line.trimStart(' ').startsWith(">>>")) line.substring(1) else line)
            }
        }
        finishText()
        Store.write(ctx, clips)
        return "Restored $texts pinned texts and $imgs pinned picture links"
    }

    /** After a fresh install: take the pins back from the saved file once, before anything can overwrite it. */
    fun restoreOnce(ctx: Context) {
        val p = Prefs(ctx)
        if (p.b("restored", false)) return
        var done = false
        if (canAuto(ctx)) {
            val f = autoFile()
            if (f.exists()) { try { f.inputStream().use { read(ctx, it) }; done = true } catch (e: Exception) { } } else done = true
        }
        chosenUri(ctx)?.let { u -> try { ctx.contentResolver.openInputStream(u)?.use { read(ctx, it) }; done = true } catch (e: Exception) { } }
        if (done) p.put("restored", true)
    }
}
