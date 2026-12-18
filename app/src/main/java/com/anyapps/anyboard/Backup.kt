package com.anyapps.anyboard

import android.util.Log
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.util.Base64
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
    // CHANGE [14 Dec 2026, files folder] WHAT: the shared files now live in  <phone storage>/AnyApps/AnyBoard/  (OLD: <phone storage>/AnyBoard/).
    // WHY:  the owner moved the AnyBoard folder into a common folder "AnyApps" that holds the files of every app of the AnyApps
    //       family; the app must read and write where the files really are now.
    // WHEN: every time the pins file is written or read. If the file is not in the new place but still in the old one, it is copied
    //       over once (the old one is left alone), so nothing is lost for someone who did not move it.
    const val SHARED_DIR = "AnyApps/AnyBoard"
    // CHANGE [18 Dec 2026, owner request: "fix the deprecation warnings"] Environment.getExternalStorageDirectory() is deprecated since API 29, but it is the
    //  only way to reach the visible folder AnyApps/AnyBoard/ (the owner's own files, needs "all files access" on Android 11+; without it the app's own folder
    //  is used). Its replacement (app-specific folders, MediaStore) cannot serve a folder the owner reads and edits by hand, so the call stays and the warning is silenced.
    @Suppress("DEPRECATION")
    fun autoFile(): File {
        val root = Environment.getExternalStorageDirectory()
        val f = File(root, "$SHARED_DIR/anyboard_pins.txt")
        val old = File(root, "AnyBoard/anyboard_pins.txt")
        if (!f.exists() && old.exists()) try { f.parentFile?.mkdirs(); old.copyTo(f) } catch (e: Exception) { Log.w("AnyBoard", "could not copy the pins file over", e) }
        return f
    }

    private fun localFile(ctx: Context): File = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "anyboard_pins.txt")

    fun canAuto(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else ctx.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    // OWNER CHOICE [15 Dec 2026]: the extra saving "in a place I choose" is gone: the chosenUri() address, its write in sync() and its read in
    // restoreOnce() were deleted (not commented out). The pins file is kept in AnyApps/AnyBoard/ (all files access) or, without it, in
    // the app's own folder. The old preference "backup_uri", if it still exists on a phone, is never read.

    /** Writes the pins file to the place that is set up. Returns a short description of where it went. */
    @Synchronized
    fun sync(ctx: Context): String? {
        if (!Prefs(ctx).b("restored", false)) restoreOnce(ctx)   // a pending restore is tried first, so the file never stays stuck waiting for it
        val clips = Store.read(ctx)
        // SAFETY GATE, intentional: until the old pins file has been read once (restoreOnce), the shared file is never
        // overwritten. A fresh install has no pins yet and would otherwise replace the saved ones with an empty list.
        val safe = Prefs(ctx).b("restored", false)
        var where: String? = null
        if (safe && canAuto(ctx)) try {
            val f = autoFile()
            f.parentFile?.mkdirs()
            f.outputStream().use { write(clips, it) }
            where = f.absolutePath
        } catch (e: Exception) { Log.w("AnyBoard", "sync failed", e) }
        if (where == null) try {
            val f = localFile(ctx)
            f.outputStream().use { write(clips, it) }
            where = f.absolutePath
        } catch (e: Exception) { Log.w("AnyBoard", "sync failed", e) }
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
        if (head.startsWith("ANYBOARD-BACKUP")) return readLegacy(ctx, lines)
        if (!head.startsWith("ANYBOARD-")) return "This is not an Any Board pins file"
        var ts = 0L
        var body: ArrayList<String>? = null
        fun finishText() {
            val b = body ?: return
            val t = b.joinToString("\n")
            body = null
            if (t.isBlank()) return
            val nt = Store.normText(t)
            val old = clips.firstOrNull { it.kind == 0 && Store.normText(it.data) == nt }   // the original keeps its place and gets the pin
            if (old == null) { clips.add(Clip(ts, true, 0, t)); texts++ } else old.pin = true
        }
        for (i in 1 until lines.size) {
            val line = lines[i]
            if (line.startsWith(MARK)) {
                finishText()
                val p = line.substring(MARK.length).trimEnd('\r').split(' ', limit = 3)
                if (p[0] == "TEXT") { ts = p.getOrNull(1)?.toLongOrNull() ?: System.currentTimeMillis(); body = ArrayList() }
                else if (p[0] == "IMAGE" && p.size == 3) {
                    if (clips.none { it.kind == 1 && it.data == p[2] }) {
                        clips.add(Clip(p[1].toLongOrNull() ?: System.currentTimeMillis(), true, 1, p[2]))
                        imgs++
                    }
                }
            } else {
                body?.add(if (line.startsWith(" ") && line.trimStart(' ').startsWith(">>>")) line.substring(1) else line)
            }
        }
        finishText()
        Store.dedupe(clips)
        Store.write(ctx, clips)
        return "Restored $texts pinned texts and $imgs pinned picture links"
    }

    /**
     * The first version of the backup file ("ANYBOARD-BACKUP 2"): a  W <word> <count>  line per learned word (ignored: it
     * held typos) and a  T <base64 text>  line per saved text. The texts are decoded and come back pinned, as plain text.
     */
    private fun readLegacy(ctx: Context, lines: List<String>): String {
        val clips = Store.read(ctx)
        var texts = 0
        var t0 = System.currentTimeMillis()
        for (l in lines) {
            if (!l.startsWith("T\t")) continue
            var b = l.substring(2).trim()
            if (b.length % 4 == 1) b = b.dropLast(1)   // a cut-off file: drop the broken last character
            val t = try { String(Base64.decode(b, Base64.DEFAULT), Charsets.UTF_8) } catch (e: Exception) { continue }
            if (t.isBlank()) continue
            val nt = Store.normText(t)
            val old = clips.firstOrNull { it.kind == 0 && Store.normText(it.data) == nt }
            if (old == null) { clips.add(Clip(t0--, true, 0, t)); texts++ } else old.pin = true
        }
        Store.dedupe(clips)
        Store.write(ctx, clips)
        return "Restored $texts pinned texts from an old backup file"
    }

    /** After a fresh install: take the pins back from the saved file once, before anything can overwrite it. */
    fun restoreOnce(ctx: Context) {
        val p = Prefs(ctx)
        if (p.b("restored", false)) return
        var done = false
        if (canAuto(ctx)) {
            val f = autoFile()
            if (f.exists()) { try { f.inputStream().use { read(ctx, it) }; done = true } catch (e: Exception) { Log.w("AnyBoard", "restoreOnce failed", e) } } else done = true
        }
        if (done) p.put("restored", true)
    }
}
