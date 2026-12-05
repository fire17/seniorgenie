package org.seniorgenie.app.human

import android.app.Activity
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
import org.seniorgenie.app.R
import org.seniorgenie.app.call.InCallActivity

/**
 * Full-screen "A person answered!" alert with vibration and the default ringtone.
 * Shows over the lock screen. Stops as soon as the user taps a button.
 *
 * TODO (real detection): when triggered while the app is in the background,
 * post a high-priority notification with a full-screen intent instead of
 * starting this activity directly.
 */
class HumanAnsweredActivity : Activity() {

    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        setContentView(R.layout.activity_human_answered)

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
}
