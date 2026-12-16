package com.anyapps.anyboard

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.MediaStore.Images.Media as ImgMedia   // a Java class cannot be put in a val, so it gets a short name here
import android.util.Log

/**
 * NEW [16 Dec 2026]  Photo access and the "recent pictures" lookup of the clipboard plate, for Android 6 (API 23) up to the newest.
 *
 * OWNER REQUIREMENT [R13] + [R18] (README, "Protected requirements"): the picture tray of the clipboard plate shows the most
 * recent pictures (at most 10, from the last N minutes, see [lifeMinutes]) from ANY folder: screenshots, camera photos,
 * downloads, messenger folders, everything the gallery knows. The owner can leave a folder out on purpose ([addSkip], Settings
 * "Pictures in the clipboard"); a folder that is left out is never read for the tray. Do not narrow this back to screenshots
 * only and do not add a folder filter of your own.
 *
 * Why a separate object: the keyboard (AnyBoardService), the Settings screen and the permission screen (PermActivity) all need the
 * same answers, and the permission names differ per Android version:
 *   Android 6 - 12 (API 23-32)  READ_EXTERNAL_STORAGE
 *   Android 13     (API 33)     READ_MEDIA_IMAGES
 *   Android 14+    (API 34+)    READ_MEDIA_IMAGES, and the user may choose "selected photos only", which gives the app
 *                               READ_MEDIA_VISUAL_USER_SELECTED instead: then the gallery shows the app ONLY the photos the
 *                               user picked, so "any folder" cannot work until the user allows all photos ([isPartial]).
 */
object Media {
    /** One picture found in the gallery: its content:// address, the time it was added (seconds since 1970), its folder, its turn in degrees. */
    class Pic(val uri: String, val added: Long, val folder: String, val rotation: Int)

    /** The permissions to ask for, by Android version. Ask for all of them in one request. */
    fun wanted(): Array<String> = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    private fun granted(ctx: Context, p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    /** All photos may be read. */
    fun hasFull(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 33) granted(ctx, Manifest.permission.READ_MEDIA_IMAGES)
        else granted(ctx, Manifest.permission.READ_EXTERNAL_STORAGE)

    /** Android 14+: the user chose "selected photos only" (the keyboard sees only the photos that were picked). */
    fun isPartial(ctx: Context): Boolean =
        Build.VERSION.SDK_INT >= 34 && !hasFull(ctx) && granted(ctx, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)

    /** Some photo access (all or selected). */
    fun hasAny(ctx: Context): Boolean = hasFull(ctx) || isPartial(ctx)

    // ---------------- how long pictures stay (Settings: "Pictures in the clipboard") ----------------
    private val LIFE_MINUTES = intArrayOf(15, 60, 360, 1440)
    const val LIFE_KEY = "pic_life"
    const val LIFE_DEFAULT = 1   // 60 minutes: the owner's earlier rule (14 Dec 2026)

    /** Minutes a picture stays in the tray (15 / 60 / 360 / 1440). */
    fun lifeMinutes(p: Prefs): Int = LIFE_MINUTES[p.i(LIFE_KEY, LIFE_DEFAULT).coerceIn(0, LIFE_MINUTES.size - 1)]

    // ---------------- folders the owner left out ----------------
    private const val SKIP_KEY = "pic_skip"

    /** The raw text of the Settings box: one folder per line. */
    fun skipText(p: Prefs): String = p.s(SKIP_KEY, "")

    fun setSkipText(p: Prefs, t: String) { p.put(SKIP_KEY, t) }

    /** "DCIM/Camera/", " dcim\camera " -> "dcim/camera" (no slash at the ends, forward slashes, lower case). */
    fun norm(s: String): String = s.trim().replace('\\', '/').trim('/').lowercase()

    fun skipList(p: Prefs): List<String> = skipText(p).split('\n').map { norm(it) }.filter { it.isNotEmpty() }

    /**
     * Is this folder left out? A line with a slash ("download/whatsapp") matches that folder and everything below it. A line without
     * a slash ("whatsapp images") matches every folder that has a part with that name, wherever it is ("Pictures/WhatsApp Images").
     */
    fun isSkipped(folder: String, skip: List<String>): Boolean {
        if (skip.isEmpty()) return false
        val f = norm(folder)
        for (s in skip) {
            if (!s.contains('/')) {
                if (f.split('/').contains(s)) return true
            } else if (f == s || f.startsWith("$s/") || f.contains("/$s/") || f.endsWith("/$s")) return true
        }
        return false
    }

    /** Add a folder to the left-out list (used by "Hide this folder" in the picture tray). */
    fun addSkip(p: Prefs, folder: String) {
        val f = norm(folder)
        if (f.isEmpty() || skipList(p).contains(f)) return
        val cur = skipText(p).trimEnd('\n', ' ')
        setSkipText(p, if (cur.isEmpty()) f else "$cur\n$f")
    }

    // ---------------- the lookup ----------------
    // The start of a file path that is only the name of the storage: /storage/emulated/0/, /sdcard/, an SD card, ...
    private val ROOT = Regex("^/(?:storage/(?:emulated/\\d+|[^/]+)|sdcard\\d*|mnt/sdcard|mnt/shell/emulated/\\d+|data/media/\\d+)/?")

    /** Android 10+ gives the folder directly (RELATIVE_PATH, "DCIM/Camera/"); before that it is the folder part of the file path. */
    private fun folderOf(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        if (Build.VERSION.SDK_INT >= 29) return raw.trim('/')
        return raw.substringBeforeLast('/', "").replaceFirst(ROOT, "").trim('/')
    }

    /**
     * The newest pictures of the last [minutes] minutes, newest first, at most [limit]. [screenshotsOnly] keeps only screenshots
     * (the small chip above the keys); the tray passes false = every folder. Folders in [skip] are never returned.
     * Needs [hasAny]; without it the gallery returns nothing (or throws, which is caught).
     * It reads at most 200 rows, so a folder that was left out can never make this slow.
     */
    @Suppress("DEPRECATION")
    fun recent(ctx: Context, minutes: Int, limit: Int, screenshotsOnly: Boolean, skip: List<String>): List<Pic> {
        val out = ArrayList<Pic>()
        try {
            val base = ImgMedia.EXTERNAL_CONTENT_URI
            val since = System.currentTimeMillis() / 1000 - minutes * 60L
            val where = StringBuilder("${ImgMedia.DATE_ADDED} >= ?")
            val args = arrayListOf(since.toString())
            if (screenshotsOnly) {
                where.append(" AND (${ImgMedia.DISPLAY_NAME} LIKE ?")
                args.add("screenshot%")
                if (Build.VERSION.SDK_INT >= 29) {
                    where.append(" OR ${ImgMedia.RELATIVE_PATH} LIKE ?")
                    args.add("%Screenshots/%")
                }
                where.append(")")
            }
            // column 2 = the folder (RELATIVE_PATH from Android 10, the file path before), column 3 = how far the photo is turned
            val folderCol = if (Build.VERSION.SDK_INT >= 29) ImgMedia.RELATIVE_PATH else ImgMedia.DATA
            val cols = arrayOf(ImgMedia._ID, ImgMedia.DATE_ADDED, folderCol, ImgMedia.ORIENTATION)
            ctx.contentResolver.query(base, cols, where.toString(), args.toTypedArray(), "${ImgMedia.DATE_ADDED} DESC")?.use { c ->
                var seen = 0
                while (c.moveToNext() && out.size < limit && seen < 200) {
                    seen++
                    val folder = folderOf(c.getString(2))
                    if (isSkipped(folder, skip)) continue
                    val rot = if (c.isNull(3)) 0 else c.getInt(3)
                    out.add(Pic(ContentUris.withAppendedId(base, c.getLong(0)).toString(), c.getLong(1), folder, rot))
                }
            }
        } catch (e: Exception) { Log.w("AnyBoard", "Media.recent failed", e) }
        return out
    }
}
