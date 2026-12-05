package org.seniorgenie.app.call

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.telecom.Call
import android.view.View
import android.widget.Button
import android.widget.TextView
import org.seniorgenie.app.R

/** Minimal call screen: status, script progress, answer / hang up, and the simulate button. */
class InCallActivity : Activity(), CallSession.Listener {

    private lateinit var title: TextView
    private lateinit var status: TextView
    private lateinit var answer: Button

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
        if (call == null) finish()
    }

    companion object {
        fun intent(context: Context): Intent =
            Intent(context, InCallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
