package org.seniorgenie.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.telecom.TelecomManager
import android.widget.Button
import android.widget.EditText
import android.widget.Toast

/**
 * Plain keypad screen required for a default dialer (handles DIAL / VIEW / CALL tel: intents).
 * The number is only pre-filled; a call is placed only when the user taps "Call".
 */
class DialActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_dial)
        val number = findViewById<EditText>(R.id.dial_number)
        intent?.data?.takeIf { it.scheme == "tel" }?.schemeSpecificPart?.let { number.setText(it) }

        findViewById<Button>(R.id.dial_call_button).setOnClickListener {
            val n = number.text.toString().trim()
            if (n.isEmpty()) return@setOnClickListener
            placeCall(n)
        }
    }

    private fun placeCall(number: String) {
        if (checkSelfPermission(android.Manifest.permission.CALL_PHONE) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, R.string.need_call_permission, Toast.LENGTH_LONG).show()
            startActivity(Intent(this, MainActivity::class.java))
            return
        }
        try {
            getSystemService(TelecomManager::class.java)
                .placeCall(Uri.fromParts("tel", number, null), Bundle())
        } catch (e: SecurityException) {
            Toast.makeText(this, R.string.need_call_permission, Toast.LENGTH_LONG).show()
        }
    }
}
