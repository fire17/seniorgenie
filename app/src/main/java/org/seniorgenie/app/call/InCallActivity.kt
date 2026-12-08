package org.seniorgenie.app.call

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.telecom.Call
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.seniorgenie.app.R
import org.seniorgenie.app.human.audio.CallMonitor
import org.seniorgenie.app.human.audio.MicLevels

/**
 * Minimal call screen: status, script progress, answer / hang up, and the
 * simulate button. When the script needs a code (e.g. from an SMS), it asks
 * for it here in a dialog; the code is sent and then forgotten.
 *
 * Diagnostic build: while listening it shows the mic source, any mic
 * failure, the current sound class and the level meter. After the call it
 * stays open with the listening log (memory only) and a Copy button.
 */
class InCallActivity : Activity(), CallSession.Listener {

    private lateinit var title: TextView
    private lateinit var status: TextView
    private lateinit var monitorStatus: TextView
    private var shownMonitorStatus: Pair<CallMonitor.State, CallMonitor.AudibleState?>? = null
    private lateinit var answer: Button
    private lateinit var hangup: Button
    private lateinit var simulate: Button
    private lateinit var close: Button
    private lateinit var micStatus: TextView
    private lateinit var meterBox: View
    private lateinit var meterClass: TextView
    private lateinit var meterBar: ProgressBar
    private lateinit var meterLevel: TextView
    private lateinit var logLabel: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var logText: TextView
    private lateinit var copyLog: Button
    private var shownLogVersion = -1
    private var defaultStatusColor = 0
    private var askDialog: AlertDialog? = null
    private var shownAsk: CallSession.Ask? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_in_call)
        title = findViewById(R.id.call_title)
        status = findViewById(R.id.call_status)
        monitorStatus = findViewById(R.id.monitor_status)
        answer = findViewById(R.id.answer_button)
        hangup = findViewById(R.id.hangup_button)
        simulate = findViewById(R.id.simulate_button)
        close = findViewById(R.id.close_button)
        micStatus = findViewById(R.id.mic_status)
        meterBox = findViewById(R.id.meter_box)
        meterClass = findViewById(R.id.meter_class)
        meterBar = findViewById(R.id.meter_bar)
        meterLevel = findViewById(R.id.meter_level)
        logLabel = findViewById(R.id.log_label)
        logScroll = findViewById(R.id.log_scroll)
        logText = findViewById(R.id.log_text)
        copyLog = findViewById(R.id.copy_log_button)
        defaultStatusColor = micStatus.currentTextColor
        answer.setOnClickListener { CallSession.answer() }
        hangup.setOnClickListener { CallSession.hangUp() }
        simulate.setOnClickListener { CallSession.simulateHumanAnswered(this) }
        close.setOnClickListener { finish() }
        copyLog.setOnClickListener { copyLog() }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        shownLogVersion = -1
    }

    override fun onStart() {
        super.onStart()
        CallSession.addListener(this)
        onSessionChanged()
    }

    override fun onStop() {
        CallSession.removeListener(this)
        // The dialog is shown again (same question) when the screen comes back.
        askDialog?.dismiss()
        askDialog = null
        shownAsk = null
        super.onStop()
    }

    override fun onSessionChanged() {
        val call = CallSession.call
        title.text = CallSession.serviceName
            ?: call?.details?.handle?.schemeSpecificPart
            ?: getString(R.string.in_call_title)
        status.text = CallSession.status
        val monitor = CallSession.monitorSnapshot
        val monitorStatusKey = monitor.state to monitor.audibleState
        if (monitorStatusKey != shownMonitorStatus) {
            shownMonitorStatus = monitorStatusKey
            monitorStatus.setText(when (monitor.state) {
                CallMonitor.State.MENU -> when (monitor.audibleState) {
                    null -> R.string.monitor_menu
                    CallMonitor.AudibleState.MENU -> R.string.monitor_menu_reported
                    CallMonitor.AudibleState.MUSIC -> R.string.monitor_menu_music
                    CallMonitor.AudibleState.SPEECH -> R.string.monitor_menu_speech
                    CallMonitor.AudibleState.ANNOUNCEMENT -> R.string.monitor_menu_announcement
                    CallMonitor.AudibleState.HUMAN_CANDIDATE -> R.string.monitor_menu_person
                    CallMonitor.AudibleState.UNKNOWN -> R.string.monitor_menu_unknown
                }
                CallMonitor.State.HOLD_MUSIC -> R.string.monitor_music
                CallMonitor.State.HOLD_ANNOUNCEMENT -> R.string.monitor_announcement
                CallMonitor.State.SPEECH_UNCONFIRMED -> R.string.monitor_speech
                CallMonitor.State.HUMAN_CONFIRMED -> R.string.monitor_confirmed
                CallMonitor.State.UNKNOWN -> R.string.monitor_unknown
                CallMonitor.State.ENDED -> R.string.monitor_ended
            })
        }
        answer.visibility =
            if (call != null && CallSession.stateOf(call) == Call.STATE_RINGING) View.VISIBLE else View.GONE
        val ask = CallSession.pendingAsk
        if (ask != null && ask !== shownAsk) showAsk(ask)
        if (ask == null && askDialog != null) {
            askDialog?.dismiss()
            askDialog = null
            shownAsk = null
        }
        showDiagnostics()
        val ended = call == null
        hangup.visibility = if (ended) View.GONE else View.VISIBLE
        simulate.visibility = if (ended) View.GONE else View.VISIBLE
        close.visibility = if (ended) View.VISIBLE else View.GONE
        // Keep the screen open after the call when there is a listening log to read.
        if (ended && !CallSession.hasLog()) finish()
    }

    private fun showDiagnostics() {
        val mic = CallSession.micStatus
        micStatus.visibility = if (mic == null) View.GONE else View.VISIBLE
        micStatus.text = mic
        micStatus.setTextColor(if (CallSession.micProblem) getColor(R.color.hangup) else defaultStatusColor)

        val m = CallSession.meter
        if (CallSession.listening && m != null) {
            meterBox.visibility = View.VISIBLE
            meterClass.text = m.soundClass?.let { getString(R.string.meter_class, it.name) }
                ?: getString(R.string.meter_waiting)
            meterBar.progress = MicLevels.barPercent(m.db)
            meterLevel.text = getString(R.string.meter_level, m.source, MicLevels.format(m.db), MicLevels.format(m.peakDb))
        } else {
            meterBox.visibility = View.GONE
        }

        val hasLog = CallSession.hasLog()
        logLabel.visibility = if (hasLog) View.VISIBLE else View.GONE
        copyLog.visibility = if (hasLog) View.VISIBLE else View.GONE
        if (CallSession.logVersion != shownLogVersion) {
            shownLogVersion = CallSession.logVersion
            logText.text = CallSession.logText()
            logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun copyLog() {
        val text = CallSession.logText()
        if (text.isEmpty()) return
        val cm = getSystemService(ClipboardManager::class.java) ?: return
        cm.setPrimaryClip(ClipData.newPlainText(getString(R.string.listening_log), text))
        Toast.makeText(this, R.string.log_copied, Toast.LENGTH_SHORT).show()
    }

    private fun showAsk(ask: CallSession.Ask) {
        askDialog?.dismiss()
        shownAsk = ask
        val box = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            isSaveEnabled = false
            gravity = Gravity.CENTER
            textSize = 28f
        }
        askDialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.ask_title, ask.label))
            .setMessage(R.string.ask_body)
            .setView(box)
            .setCancelable(false)
            .setPositiveButton(R.string.send) { _, _ -> CallSession.answerAsk(ask, box.text.toString().trim()) }
            .setNegativeButton(R.string.ask_stop) { _, _ -> CallSession.answerAsk(ask, "") }
            .show()
    }

    companion object {
        fun intent(context: Context): Intent =
            Intent(context, InCallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
