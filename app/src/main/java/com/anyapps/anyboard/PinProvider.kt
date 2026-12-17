package com.anyapps.anyboard

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Base64
import java.io.File
import java.io.FileNotFoundException

/** Lets other apps read a linked image file when the keyboard inserts it. The last part of the uri is the file path in base64. */
class PinProvider : ContentProvider() {
    override fun onCreate() = true
    override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor? = null

    private fun fileOf(uri: Uri): File {
        val seg = uri.lastPathSegment ?: throw FileNotFoundException()
        val path = String(Base64.decode(seg, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING), Charsets.UTF_8)
        val f = File(path)
        if (!f.exists() || !f.canRead()) throw FileNotFoundException()
        return f
    }

    override fun getType(uri: Uri): String? = try {
        val n = fileOf(uri).name.lowercase()
        when {
            n.endsWith(".png") -> "image/png"
            n.endsWith(".webp") -> "image/webp"
            n.endsWith(".gif") -> "image/gif"
            else -> "image/jpeg"
        }
    } catch (e: Exception) {
        "image/jpeg"
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int = 0
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? =
        ParcelFileDescriptor.open(fileOf(uri), ParcelFileDescriptor.MODE_READ_ONLY)
}
