package org.seniorgenie.app.settings

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import org.seniorgenie.app.R
import org.seniorgenie.app.call.CallSession
import org.seniorgenie.app.human.HoldHelperService

/** Settings: the user's own phone number (for menus that ask for it) and the microphone and the hold helper. */
class SettingsActivity : Activity() {

    private lateinit var phone: EditText
    private lateinit var message: TextView
    private lateinit var micButton: Button
    private lateinit var a11yButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        phone = findViewById(R.id.own_phone_field)
        message = findViewById(R.id.settings_message)
        micButton = findViewById(R.id.mic_button)
        phone.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        phone.setText(AppSettings.ownPhone(this).orEmpty())

        findViewById<Button>(R.id.save_settings_button).setOnClickListener {
            if (AppSettings.setOwnPhone(this, phone.text.toString())) {
                message.setText(R.string.settings_saved)
            } else {
                message.setText(R.string.settings_bad_phone)
            }
        }
        micButton.setOnClickListener { startActivity(Intent(this, MicPermissionActivity::class.java)) }
        a11yButton = findViewById(R.id.a11y_button)
        a11yButton.setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
    }

    override fun onResume() {
        super.onResume()
        micButton.setText(if (CallSession.canUseMicrophone(this)) R.string.mic_on else R.string.mic_off)
        a11yButton.setText(if (HoldHelperService.isEnabled(this)) R.string.a11y_on else R.string.a11y_off)
    }
}
