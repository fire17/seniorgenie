package org.seniorgenie.app.human

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import org.seniorgenie.app.R
import org.seniorgenie.app.call.InCallActivity

/**
 * Full-screen call-check alert with an explicit kind, vibration and the default ringtone.
 * Shows over the lock screen. Stops as soon as the user taps a button.
 *
 * TODO (real detection): when triggered while the app is in the background,
 * post a high-priority notification with a full-screen intent instead of
 * starting this activity directly.
 */
class HumanAnsweredActivity : Activity() {

    enum class AlertKind(val titleRes: Int, val bodyRes: Int) {
        POSSIBLE_UNCONFIRMED(R.string.human_title, R.string.human_body),
        USER_CONFIRMED(R.string.human_confirmed_title, R.string.human_confirmed_body),
        DEMO(R.string.human_demo_title, R.string.human_demo_body),
    }

    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        setContentView(R.layout.activity_human_answered)
        showAlertKind(intent)

        findViewById<Button>(R.id.go_to_call_button).setOnClickListener {
            stopAlert()
            startActivity(InCallActivity.intent(this))
            finish()
        }
        findViewById<Button>(R.id.dismiss_button).setOnClickListener {
            stopAlert()
            finish()
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        showAlertKind(intent)
    }

    private fun showAlertKind(intent: Intent?) {
        val value = intent?.getStringExtra(EXTRA_ALERT_KIND)
        val kind = AlertKind.entries.firstOrNull { it.name == value }
            ?: AlertKind.POSSIBLE_UNCONFIRMED
        findViewById<TextView>(R.id.human_alert_title).setText(kind.titleRes)
        findViewById<TextView>(R.id.human_alert_body).setText(kind.bodyRes)
    }

    override fun onStart() {
        super.onStart()
        startAlert()
    }

    override fun onStop() {
        stopAlert()
        super.onStop()
    }

    private fun startAlert() {
        val v = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Vibrator::class.java)
        }
        vibrator = v
        if (v?.hasVibrator() == true) {
            v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 400), 0))
        }

        val uri = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        ringtone = RingtoneManager.getRingtone(this, uri)?.apply {
            audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            isLooping = true
            play()
        }
    }

    private fun stopAlert() {
        ringtone?.stop()
        ringtone = null
        vibrator?.cancel()
        vibrator = null
    }

    companion object {
        private const val EXTRA_ALERT_KIND = "org.seniorgenie.app.human.ALERT_KIND"

        fun intent(context: Context, kind: AlertKind): Intent =
            Intent(context, HumanAnsweredActivity::class.java)
                .putExtra(EXTRA_ALERT_KIND, kind.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
