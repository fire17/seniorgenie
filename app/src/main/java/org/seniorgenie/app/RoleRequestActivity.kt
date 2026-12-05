package org.seniorgenie.app

import android.app.Activity
import android.app.role.RoleManager
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView

/**
 * Explains, in plain words, why SeniorGenie wants to be the phone app,
 * then asks the system for the default dialer role.
 */
class RoleRequestActivity : Activity() {

    private lateinit var result: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_role_request)
        result = findViewById(R.id.role_result)
        findViewById<Button>(R.id.role_allow_button).setOnClickListener { requestRole() }
        findViewById<Button>(R.id.role_not_now_button).setOnClickListener { finish() }
    }

    private fun requestRole() {
        val rm = getSystemService(RoleManager::class.java)
        if (rm == null || !rm.isRoleAvailable(RoleManager.ROLE_DIALER)) {
            result.setText(R.string.role_unavailable)
            return
        }
        if (rm.isRoleHeld(RoleManager.ROLE_DIALER)) {
            setResult(RESULT_OK)
            finish()
            return
        }
        @Suppress("DEPRECATION")
        startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_DIALER), REQUEST_ROLE)
    }

    @Deprecated("Framework Activity API; fine for this small app")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_ROLE) return
        if (DialerRole.isHeld(this)) {
            setResult(RESULT_OK)
            finish()
        } else {
            // Some phones stop showing the prompt after it was declined twice.
            result.setText(R.string.role_declined)
            findViewById<Button>(R.id.role_allow_button).apply {
                setText(R.string.role_open_settings)
                setOnClickListener { startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) }
            }
        }
    }

    private companion object {
        const val REQUEST_ROLE = 1
    }
}
