package org.seniorgenie.app.learn

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.seniorgenie.app.R
import org.seniorgenie.app.call.CallSession
import org.seniorgenie.app.call.InCallActivity
import org.seniorgenie.app.script.ScriptPlanner
import org.seniorgenie.app.script.ServiceDefinition
import org.seniorgenie.app.script.ServiceRepository
import org.seniorgenie.app.script.ServiceWriter
import org.seniorgenie.app.script.Step
import org.seniorgenie.app.script.VerificationStatus
import org.seniorgenie.app.settings.AppSettings

/**
 * "Learn by calling": an on-screen keypad for the call. Every key is sent as a
 * tone and recorded with the time since the call connected. "Wait here for a
 * person" saves the route as a new, unverified service.
 */
class LearnCallActivity : Activity(), CallSession.Listener {

    private lateinit var title: TextView
    private lateinit var status: TextView
    private val keyButtons = mutableListOf<Button>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_learn_call)
        title = findViewById(R.id.learn_title)
        status = findViewById(R.id.learn_status)
        buildKeypad(findViewById(R.id.keypad))
        findViewById<Button>(R.id.private_button).setOnClickListener { choosePrivateValue() }
        findViewById<Button>(R.id.done_button).setOnClickListener { finishLearning() }
        findViewById<Button>(R.id.hangup_button).setOnClickListener { CallSession.hangUp() }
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
        if (CallSession.call == null) {
            finish()
            return
        }
        if (!CallSession.learning) {
            startActivity(InCallActivity.intent(this))
            finish()
            return
        }
        title.text = CallSession.serviceName
        val ready = CallSession.learnReady
        status.text = if (ready) getString(R.string.learn_ready) else CallSession.status
        keyButtons.forEach { it.isEnabled = ready }
    }

    private fun buildKeypad(keypad: LinearLayout) {
        for (row in listOf("123", "456", "789", "*0#")) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (key in row) {
                val b = Button(this).apply {
                    text = key.toString()
                    textSize = 28f
                    minHeight = (64 * resources.displayMetrics.density).toInt()
                    setOnClickListener { CallSession.sendLearnKey(key, record = true) }
                }
                keyButtons += b
                line.addView(b, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
            keypad.addView(line)
        }
    }

    /** Private values are sent, but only the kind of value is saved in the route. */
    private fun choosePrivateValue() {
        if (!CallSession.learnReady) return
        val startedAt = CallSession.learnElapsed() ?: return
        val kinds = arrayOf(
            getString(R.string.private_id_number),
            getString(R.string.private_own_phone),
            getString(R.string.private_sms_code),
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.private_title)
            .setItems(kinds) { _, which ->
                when (which) {
                    0 -> typeValue(Step.Input.ID_NUMBER, kinds[0], startedAt)
                    1 -> {
                        val own = AppSettings.ownPhone(this)
                        if (own == null) {
                            Toast.makeText(this, R.string.need_own_phone, Toast.LENGTH_LONG).show()
                        } else {
                            send(Step.Input.OWN_PHONE, kinds[1], own, startedAt)
                        }
                    }
                    else -> typeValue(Step.Input.SMS_CODE, kinds[2], startedAt)
                }
            }
            .show()
    }

    private fun typeValue(field: String, label: String, startedAt: Long) {
        val box = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            isSaveEnabled = false
            gravity = Gravity.CENTER
            textSize = 26f
        }
        AlertDialog.Builder(this)
            .setTitle(label)
            .setView(box)
            .setPositiveButton(R.string.send) { _, _ ->
                val value = box.text.toString().trim()
                if (value.isNotEmpty() && ScriptPlanner.isValidValue(value)) send(field, label, value, startedAt)
                else Toast.makeText(this, R.string.digits_only, Toast.LENGTH_LONG).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Sends [value] key by key (not recorded), then records the input step. */
    private fun send(field: String, label: String, value: String, startedAt: Long) {
        value.forEachIndexed { i, key ->
            window.decorView.postDelayed({ CallSession.sendLearnKey(key, record = false) }, i * KEY_SPACING_MS)
        }
        val sentAt = (CallSession.learnElapsed() ?: startedAt) + value.length * KEY_SPACING_MS
        CallSession.recordLearnInput(field, label, startedAt, sentAt)
        // Wait for the digits to go out before anything else is recorded.
        keyButtons.forEach { it.isEnabled = false }
        window.decorView.postDelayed({ onSessionChanged() }, value.length * KEY_SPACING_MS)
    }

    private fun finishLearning() {
        val route = CallSession.finishLearning() ?: return
        val taken = ServiceRepository.loadAll(this).map { it.id }.toSet()
        val def = ServiceDefinition(
            id = ServiceWriter.newId(route.name, taken),
            name = route.name,
            number = route.number,
            status = VerificationStatus.UNVERIFIED,
            notes = getString(R.string.learned_notes),
            steps = route.steps,
        )
        try {
            ServiceRepository.saveUser(this, def)
            Toast.makeText(this, getString(R.string.learn_saved, def.name), Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, R.string.learn_save_failed, Toast.LENGTH_LONG).show()
        }
        startActivity(InCallActivity.intent(this))
        finish()
    }

    companion object {
        private const val KEY_SPACING_MS = 450L

        fun intent(context: Context): Intent =
            Intent(context, LearnCallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
