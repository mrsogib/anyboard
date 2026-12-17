package com.anyapps.anyboard

import android.app.Activity
import android.os.Bundle

/**
 * Invisible screen that asks for the photo permission (recent pictures in the clipboard), then closes.
 *
 * CHANGE [16 Dec 2026, Android 6 - latest] WHAT: it asks for what the running Android version needs, in ONE request (Media.wanted()):
 *   Android 6-12 READ_EXTERNAL_STORAGE; 13 READ_MEDIA_IMAGES; 14+ READ_MEDIA_IMAGES + READ_MEDIA_VISUAL_USER_SELECTED (this second
 *   name is what makes Android 14+ offer "allow all / select photos"; without it the choice is all or nothing).
 * WHY:  the owner wants recent pictures from ANY folder (README R18); that needs "all photos", and on Android 14+ the dialog must be
 *       asked the new way. (OLD: one permission name; the old "if SDK >= 23 request, else finish" test is gone: minSdk is 23.)
 * WHEN: when the user taps "Tap to allow recent pictures here" on the clipboard plate or the button in Settings.
 */
class PermActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        requestPermissions(Media.wanted(), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        finish()
    }
}
