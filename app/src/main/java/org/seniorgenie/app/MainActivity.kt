package org.seniorgenie.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.telecom.TelecomManager
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import org.seniorgenie.app.call.CallSession
import org.seniorgenie.app.script.ScriptException
import org.seniorgenie.app.script.ScriptPlanner
import org.seniorgenie.app.script.ServiceDefinition
import org.seniorgenie.app.script.ServiceRepository
import org.seniorgenie.app.script.Step
import org.seniorgenie.app.script.VerificationStatus

/**
 * Main screen: pick a service, type the requested number (e.g. an ID number),
 * press Start. The typed value lives only in this screen's memory and in the
 * in-memory call plan; it is never saved, logged or sent anywhere.
 */
class MainActivity : Activity() {

    private lateinit var services: List<ServiceDefinition>
    private lateinit var spinner: Spinner
    private lateinit var notes: TextView
    private lateinit var inputLabel: TextView
    private lateinit var inputField: EditText
    private lateinit var message: TextView
    private lateinit var roleBanner: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        spinner = findViewById(R.id.service_spinner)
        notes = findViewById(R.id.service_notes)
        inputLabel = findViewById(R.id.input_label)
        inputField = findViewById(R.id.input_field)
        message = findViewById(R.id.message)
        roleBanner = findViewById(R.id.role_banner)

        // Keep the typed number out of saved instance state and autofill.
        inputField.isSaveEnabled = false
        inputField.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO

        services = ServiceRepository.loadAll(this)
        spinner.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            services.map { it.displayName },
        )
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) =
                showService(services[position])

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        if (services.isEmpty()) message.setText(R.string.no_services)

        roleBanner.setOnClickListener { startActivity(Intent(this, RoleRequestActivity::class.java)) }
        findViewById<Button>(R.id.start_button).setOnClickListener { start() }
        findViewById<Button>(R.id.simulate_button).setOnClickListener { CallSession.simulateHumanAnswered(this) }
    }

    override fun onResume() {
        super.onResume()
        roleBanner.visibility = if (DialerRole.isHeld(this)) View.GONE else View.VISIBLE
    }

    override fun onStop() {
        super.onStop()
        // Do not keep the typed number around once the screen is left.
        if (isFinishing) inputField.text.clear()
    }

    private fun selected(): ServiceDefinition? = services.getOrNull(spinner.selectedItemPosition)

    private fun firstInput(service: ServiceDefinition): Step.Input? = service.inputs.firstOrNull()

    private fun showService(service: ServiceDefinition) {
        val warn = if (service.status == VerificationStatus.UNVERIFIED) getString(R.string.unverified_warning) + "\n" else ""
        notes.text = warn + service.notes
        val input = firstInput(service)
        inputLabel.visibility = if (input == null) View.GONE else View.VISIBLE
        inputField.visibility = inputLabel.visibility
        inputLabel.text = input?.label ?: ""
        inputField.text.clear()
        message.text = ""
    }

    private fun start() {
        val service = selected() ?: return
        if (!DialerRole.isHeld(this)) {
            startActivity(Intent(this, RoleRequestActivity::class.java))
            return
        }
        if (checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CALL_PHONE), REQUEST_CALL)
            return
        }
        if (service.inputs.size > 1) {
            message.setText(R.string.too_many_inputs)
            return
        }
        val values = firstInput(service)?.let { mapOf(it.field to inputField.text.toString()) } ?: emptyMap()
        val plan = try {
            ScriptPlanner.plan(service.steps, values)
        } catch (e: ScriptException) {
            message.text = e.message
            return
        }

        CallSession.prepare(service.number, service.name, plan)
        try {
            getSystemService(TelecomManager::class.java)
                .placeCall(Uri.fromParts("tel", service.number, null), Bundle())
            // The call screen opens from the InCallService once Telecom adds the call.
            message.text = getString(R.string.calling, service.name)
        } catch (e: SecurityException) {
            CallSession.clearPending()
            message.setText(R.string.need_call_permission)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CALL) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) start()
            else message.setText(R.string.need_call_permission)
        }
    }

    private companion object {
        const val REQUEST_CALL = 2
    }
}
