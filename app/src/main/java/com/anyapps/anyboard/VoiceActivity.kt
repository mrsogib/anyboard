package com.anyapps.anyboard

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.widget.Toast

/** Fallback voice typing: opens Google's speech input and types the result through the keyboard. */
class VoiceActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        try {
            i.setPackage("com.google.android.googlequicksearchbox")
            startActivityForResult(i, 1)
        } catch (e: Exception) {
            try {
                i.setPackage(null)
                startActivityForResult(i, 1)
            } catch (x: Exception) {
                Toast.makeText(this, "Google voice typing is not available on this phone", Toast.LENGTH_LONG).show()
                finish()
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val t = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (resultCode == RESULT_OK && !t.isNullOrEmpty()) AnyBoardService.instance?.commitVoice(t)
        finish()
    }
}
