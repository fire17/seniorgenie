package org.seniorgenie.app.call

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.telecom.Call
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import org.seniorgenie.app.R

/**
 * Minimal call screen: status, script progress, answer / hang up, and the
 * simulate button. When the script needs a code (e.g. from an SMS), it asks
 * for it here in a dialog; the code is sent and then forgotten.
 */
class InCallActivity : Activity(), CallSession.Listener {

    private lateinit var title: TextView
    private lateinit var status: TextView
    private lateinit var answer: Button
    private var askDialog: AlertDialog? = null
    private var shownAsk: CallSession.Ask? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_in_call)
        title = findViewById(R.id.call_title)
        status = findViewById(R.id.call_status)
        answer = findViewById(R.id.answer_button)
        answer.setOnClickListener { CallSession.answer() }
        findViewById<Button>(R.id.hangup_button).setOnClickListener { CallSession.hangUp() }
        findViewById<Button>(R.id.simulate_button).setOnClickListener { CallSession.simulateHumanAnswered(this) }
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
        answer.visibility =
            if (call != null && CallSession.stateOf(call) == Call.STATE_RINGING) View.VISIBLE else View.GONE
        val ask = CallSession.pendingAsk
        if (ask != null && ask !== shownAsk) showAsk(ask)
        if (ask == null && askDialog != null) {
            askDialog?.dismiss()
            askDialog = null
            shownAsk = null
        }
        if (call == null) finish()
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
