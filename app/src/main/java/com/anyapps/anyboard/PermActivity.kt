package com.anyapps.anyboard

import android.Manifest
import android.app.Activity
import android.os.Build
import android.os.Bundle

/** Invisible screen that asks for the microphone or photo permission, then closes. */
class PermActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val p = if (intent.getStringExtra("kind") == "mic") arrayOf(Manifest.permission.RECORD_AUDIO)
        else arrayOf(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
        if (Build.VERSION.SDK_INT >= 23) requestPermissions(p, 1) else finish()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        finish()
    }
}
