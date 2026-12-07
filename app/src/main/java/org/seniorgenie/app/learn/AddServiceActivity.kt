package org.seniorgenie.app.learn

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.telecom.TelecomManager
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import org.seniorgenie.app.DialerRole
import org.seniorgenie.app.R
import org.seniorgenie.app.RoleRequestActivity
import org.seniorgenie.app.call.CallSession
import org.seniorgenie.app.script.ServiceParser

/** "Add a service": a name and a number, then "Learn by calling". */
class AddServiceActivity : Activity() {

    private lateinit var name: EditText
    private lateinit var number: EditText
    private lateinit var message: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_add_service)
        name = findViewById(R.id.add_name)
        number = findViewById(R.id.add_number)
        message = findViewById(R.id.add_message)
        findViewById<Button>(R.id.learn_button).setOnClickListener { learn() }
    }

    private fun learn() {
        val n = name.text.toString().trim()
        val num = number.text.toString().filter { it != ' ' && it != '-' }
        when {
            n.isEmpty() || n.length > MAX_NAME -> return message.setText(R.string.add_bad_name)
            !ServiceParser.isValidNumber(num) -> return message.setText(R.string.add_bad_number)
        }
        if (!DialerRole.isHeld(this)) {
            startActivity(Intent(this, RoleRequestActivity::class.java))
            return
        }
        if (checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CALL_PHONE), REQUEST_CALL)
            return
        }
        CallSession.prepareLearning(num, n)
        try {
            getSystemService(TelecomManager::class.java).placeCall(Uri.fromParts("tel", num, null), Bundle())
            // The learn screen opens from the InCallService once Telecom adds the call.
            finish()
        } catch (e: SecurityException) {
            CallSession.clearPending()
            message.setText(R.string.need_call_permission)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CALL) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) learn()
            else message.setText(R.string.need_call_permission)
        }
    }

    private companion object {
        const val REQUEST_CALL = 4
        const val MAX_NAME = 40
    }
}
