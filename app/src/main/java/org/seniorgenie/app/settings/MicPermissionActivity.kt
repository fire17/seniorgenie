package org.seniorgenie.app.settings

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import org.seniorgenie.app.R

/** Explains in plain words why SeniorGenie wants the microphone, then asks for it. */
class MicPermissionActivity : Activity() {

    private lateinit var result: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_mic_permission)
        result = findViewById(R.id.mic_result)
        findViewById<Button>(R.id.mic_allow_button).setOnClickListener { request() }
        findViewById<Button>(R.id.mic_not_now_button).setOnClickListener { finish() }
    }

    private fun granted() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun request() {
        if (granted()) {
            finish()
            return
        }
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MIC)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_MIC) return
        if (granted()) {
            setResult(RESULT_OK)
            finish()
        } else if (!shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
            // "Don't ask again": only the app info page can change it now.
            result.setText(R.string.mic_blocked)
            findViewById<Button>(R.id.mic_allow_button).apply {
                setText(R.string.role_open_app_info)
                setOnClickListener {
                    startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                            .setData(Uri.fromParts("package", packageName, null))
                    )
                }
            }
        } else {
            result.setText(R.string.mic_declined)
        }
    }

    private companion object {
        const val REQUEST_MIC = 3
    }
}
