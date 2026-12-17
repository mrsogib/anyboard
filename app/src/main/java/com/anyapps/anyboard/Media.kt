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
 * recent pictures (at most 10, CREATED in the last 6 hours, see [lifeMinutes]) from ANY folder: screenshots, camera photos,
 * downloads, messenger folders, everything the gallery knows. The owner decides which folders count, in one of two ways
 * (Settings > Pictures in the clipboard, [mode]):
 *   0 = ALL folders EXCEPT the ones on the "leave out" list (the default; an empty list = every folder), or
 *   1 = ONLY the folders on the "show" list (for the owner who has many folders and wants just a few).
 * Both lists are kept, so switching the mode never loses a list. A folder that is not allowed is never read for the tray.
 * Do not narrow this back to screenshots only, and do not add a folder filter of your own.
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

    // ---------------- how long pictures stay ----------------
    // CHANGE [17 Dec 2026, owner request] WHAT: a picture stays in the tray for 6 hours, the same as copied text, and there is no choice
    // any more (before: Settings offered 15 min / 1 hour / 6 hours / 24 hours, default 1 hour). WHY: "just 6 hours is enough" (owner).
    // WHEN: every lookup. Pinned pictures are not affected: they stay until unpinned. The number lives here only, see lifeMinutes().
    private const val LIFE_MINUTES = 360

    /** Minutes a picture stays in the tray: 6 hours (360). The argument is kept so the callers did not have to change. */
    @Suppress("UNUSED_PARAMETER")
    fun lifeMinutes(p: Prefs): Int = LIFE_MINUTES

    // ---------------- which folders (Settings: "Pictures in the clipboard") ----------------
    const val MODE_KEY = "pic_mode"
    private const val SKIP_KEY = "pic_skip"   // the "leave out" list (mode 0)
    private const val ONLY_KEY = "pic_only"   // the "show only" list (mode 1)

    /** 0 = all folders except the listed ones, 1 = only the listed folders. */
    fun mode(p: Prefs): Int = p.i(MODE_KEY, 0).coerceIn(0, 1)

    /** The raw text of the Settings box for a mode: one folder per line. */
    fun listText(p: Prefs, mode: Int): String = p.s(if (mode == 1) ONLY_KEY else SKIP_KEY, "")

    fun setListText(p: Prefs, mode: Int, t: String) { p.put(if (mode == 1) ONLY_KEY else SKIP_KEY, t) }

    /** "DCIM/Camera/", " dcim\camera " -> "dcim/camera" (no slash at the ends, forward slashes, lower case). */
    fun norm(s: String): String = s.trim().replace('\\', '/').trim('/').lowercase()

    fun lines(text: String): List<String> = text.split('\n').map { norm(it) }.filter { it.isNotEmpty() }

    /**
     * Does this folder match ANY line? A line with a slash ("download/whatsapp") matches that folder and everything below it. A line
     * without a slash ("whatsapp images") matches every folder that has a part with that name, wherever it is ("Pictures/WhatsApp Images").
     */
    fun matchesAny(folder: String, list: List<String>): Boolean {
        if (list.isEmpty()) return false
        val f = norm(folder)
        for (s in list) {
            if (!s.contains('/')) {
                if (f.split('/').contains(s)) return true
            } else if (f == s || f.startsWith("$s/") || f.contains("/$s/") || f.endsWith("/$s")) return true
        }
        return false
    }

    /** The folder rule that is in force: [only] = show only the listed folders, else everything except the listed ones. */
    class Filter(val only: Boolean, val list: List<String>) {
        fun allows(folder: String): Boolean = if (only) matchesAny(folder, list) else !matchesAny(folder, list)
    }

    /** The rule of the clipboard tray (what Settings says). Mode 1 with an empty list allows nothing: the box tells the owner to add a folder. */
    fun filter(p: Prefs): Filter = Filter(mode(p) == 1, lines(listText(p, mode(p))))

    /** The rule of the small screenshot chip above the keys: only "leave out" lines count (the chip is for screenshots, whatever the list says). */
    fun chipFilter(p: Prefs): Filter = Filter(false, lines(listText(p, 0)))

    /**
     * "Hide folder" / "Remove folder" in the long-press menu of a picture of the tray. Mode 0: the folder is added to the leave-out list.
     * Mode 1: every line of the show-only list that matches this folder is removed, so the folder stops showing.
     */
    fun hideFolder(p: Prefs, folder: String) {
        val f = norm(folder)
        if (f.isEmpty()) return
        if (mode(p) == 1) {
            val kept = lines(listText(p, 1)).filter { !matchesAny(f, listOf(it)) }
            setListText(p, 1, kept.joinToString("\n"))
        } else {
            val cur = lines(listText(p, 0))
            if (!cur.contains(f)) setListText(p, 0, (cur + f).joinToString("\n"))
        }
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
     * The newest pictures CREATED in the last [minutes] minutes, newest first, at most [limit] (never padded with older ones).
     * [screenshotsOnly] keeps only screenshots (the small chip above the keys); the tray passes false = every folder that [filter]
     * allows. Other folders are never returned. Needs [hasAny]; without it the gallery returns nothing.
     *
     * CHANGE [17 Dec 2026, owner: "old photos are shown, recent screenshots and downloads are not"]
     *  WHAT: a picture counts only if it was added to the gallery in the window AND it is also new in itself: its taken time (camera,
     *        screenshots) OR its file-changed time is inside the window. OLD: only "added to the gallery" was tested.
     *  WHY:  a phone refreshes the "added" time of OLD files whenever the gallery re-scans them (after a restart, an update, a restore,
     *        a card, a sync). Such old pictures looked new and filled the tray, so the really new screenshots and downloads were
     *        pushed out. A re-scanned old picture keeps its old taken / changed time, so it is now rejected.
     *  HOW:  one gallery query (a "rich" one with the extra columns). If a phone refuses a column the query is repeated in a plain
     *        form (only the added-time test). It reads at most 200 rows.
     *
     * CHANGE [17 Dec 2026, owner: "the recent 10 pictures, not a random 10 and not in path order"]
     *  WHAT: the result is the 10 NEWEST pictures, newest first: sorted by the time added, and pictures with the same second (a burst of
     *        screenshots) by their gallery id, newest id first. The folder name / path is never used for the order.
     *  WHY:  with only "time added" as the sort, pictures with the same time came back in no fixed order, so the 10 shown could be
     *        any 10 of that second.
     */
    fun recent(ctx: Context, minutes: Int, limit: Int, screenshotsOnly: Boolean, filter: Filter): List<Pic> {
        val since = System.currentTimeMillis() / 1000 - minutes * 60L
        for (rich in booleanArrayOf(true, false)) {
            try {
                return query(ctx, since, limit, screenshotsOnly, filter, rich)
            } catch (e: Exception) {
                Log.w("AnyBoard", "Media.recent failed (rich=$rich)", e)
            }
        }
        return emptyList()
    }

    @Suppress("DEPRECATION")
    private fun query(ctx: Context, since: Long, limit: Int, screenshotsOnly: Boolean, filter: Filter, rich: Boolean): List<Pic> {
        val out = ArrayList<Pic>()
        val base = ImgMedia.EXTERNAL_CONTENT_URI
        val where = StringBuilder("${ImgMedia.DATE_ADDED} >= ?")
        val args = arrayListOf(since.toString())
        if (rich) {
            // the picture itself is new: taken in the window (milliseconds) OR its file was changed in the window (seconds)
            where.append(" AND (${ImgMedia.DATE_TAKEN} >= ? OR ${ImgMedia.DATE_MODIFIED} >= ?)")
            args.add((since * 1000L).toString())
            args.add(since.toString())
        }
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
        val cols = if (rich) arrayOf(ImgMedia._ID, ImgMedia.DATE_ADDED, folderCol, ImgMedia.ORIENTATION)
                   else arrayOf(ImgMedia._ID, ImgMedia.DATE_ADDED, folderCol)
        val c = ctx.contentResolver.query(base, cols, where.toString(), args.toTypedArray(), "${ImgMedia.DATE_ADDED} DESC, ${ImgMedia._ID} DESC")   // newest first, a tie broken by the newest id
        if (c == null) return out
        c.use {
            var seen = 0
            while (it.moveToNext() && out.size < limit && seen < 200) {
                seen++
                val folder = folderOf(it.getString(2))
                if (!filter.allows(folder)) continue
                val rot = if (rich && !it.isNull(3)) it.getInt(3) else 0
                out.add(Pic(ContentUris.withAppendedId(base, it.getLong(0)).toString(), it.getLong(1), folder, rot))
            }
        }
        return out
    }

    /** A folder that has pictures, and how many. */
    class Folder(val path: String, val count: Int)

    /**
     * NEW [16 Dec 2026] The folders that really contain pictures, biggest first, for the "Choose from the folders that have pictures"
     * button in Settings (so the owner ticks folders instead of typing their names). Reads at most 20000 gallery rows; call it on a
     * background thread. Needs [hasAny].
     */
    @Suppress("DEPRECATION")
    fun folders(ctx: Context): List<Folder> {
        val counts = HashMap<String, Int>()
        try {
            val col = if (Build.VERSION.SDK_INT >= 29) ImgMedia.RELATIVE_PATH else ImgMedia.DATA
            ctx.contentResolver.query(ImgMedia.EXTERNAL_CONTENT_URI, arrayOf(col), null, null, "${ImgMedia.DATE_ADDED} DESC")?.use { c ->
                var n = 0
                while (c.moveToNext() && n < 20000) {
                    n++
                    val f = folderOf(c.getString(0))
                    if (f.isNotEmpty()) counts[f] = (counts[f] ?: 0) + 1
                }
            }
        } catch (e: Exception) { Log.w("AnyBoard", "Media.folders failed", e) }
        return counts.map { Folder(it.key, it.value) }.sortedWith(compareByDescending<Folder> { it.count }.thenBy { it.path.lowercase() })
    }
}
