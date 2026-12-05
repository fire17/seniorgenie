package org.seniorgenie.app.call

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telecom.Call
import org.seniorgenie.app.human.HumanAnsweredActivity
import org.seniorgenie.app.human.HumanDetector
import org.seniorgenie.app.human.ManualHumanDetector
import org.seniorgenie.app.script.PlannedStep
import org.seniorgenie.app.script.ScriptRunner
import java.util.concurrent.CopyOnWriteArraySet

/**
 * In-memory state shared by the screens and the InCallService.
 *
 * Nothing here is written to disk. The planned script (which contains the
 * digits the user typed) is dropped as soon as the call ends or a new one is
 * prepared. All public methods are called on the main thread.
 */
object CallSession {

    fun interface Listener {
        fun onSessionChanged()
    }

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<Listener>()

    var call: Call? = null
        private set
    var serviceName: String? = null
        private set
    var status: String = ""
        private set
    var scriptRunning = false
        private set

    private var pending: Pending? = null
    private var attachedPlan: List<PlannedStep>? = null
    private var runner: ScriptRunner? = null
    private var runnerThread: Thread? = null
    private var appContext: Context? = null

    /** Replace with a real implementation (audio analysis) later. */
    val humanDetector: HumanDetector = ManualHumanDetector()

    private class Pending(val number: String, val serviceName: String, val plan: List<PlannedStep>)

    fun addListener(l: Listener) {
        listeners += l
    }

    fun removeListener(l: Listener) {
        listeners -= l
    }

    private fun notifyChanged() = listeners.forEach { it.onSessionChanged() }

    /** Called by the main screen just before it places the call. */
    fun prepare(number: String, serviceName: String, plan: List<PlannedStep>) {
        pending = Pending(number, serviceName, plan)
    }

    fun clearPending() {
        pending = null
    }

    private val callCallback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            onCallStateChanged(call, state)
        }
    }

    fun onCallAdded(context: Context, newCall: Call) {
        appContext = context.applicationContext
        if (call != null && call != newCall) {
            // Second call (e.g. call waiting): show it, but never run a script on it.
            context.startActivity(InCallActivity.intent(context))
            return
        }
        call = newCall
        newCall.registerCallback(callCallback)

        val p = pending
        pending = null
        val dialed = newCall.details.handle?.schemeSpecificPart
        if (p != null &&
            newCall.details.callDirection == Call.Details.DIRECTION_OUTGOING &&
            dialed != null && normalize(dialed) == normalize(p.number)
        ) {
            attachedPlan = p.plan
            serviceName = p.serviceName
            status = "Calling ${p.serviceName}..."
        } else {
            attachedPlan = null
            serviceName = null
            status = describe(stateOf(newCall))
        }
        context.startActivity(InCallActivity.intent(context))
        onCallStateChanged(newCall, stateOf(newCall))
    }

    fun onCallRemoved(removed: Call) {
        removed.unregisterCallback(callCallback)
        if (removed != call) return
        stopScript()
        humanDetector.stop()
        call = null
        attachedPlan = null
        serviceName = null
        status = "Call ended"
        notifyChanged()
    }

    private fun onCallStateChanged(c: Call, state: Int) {
        if (c != call) return
        val plan = attachedPlan
        if (state == Call.STATE_ACTIVE && plan != null && runner == null) {
            attachedPlan = null // run once
            startScript(c, plan)
        } else if (state == Call.STATE_DISCONNECTED) {
            stopScript()
        }
        if (!scriptRunning) status = describe(state)
        notifyChanged()
    }

    private fun startScript(c: Call, plan: List<PlannedStep>) {
        val r = ScriptRunner(CallDtmfSink(c))
        runner = r
        scriptRunning = true
        val listener = object : ScriptRunner.Listener {
            override fun onStepStarted(index: Int, total: Int, label: String) {
                main.post {
                    status = "Step ${index + 1} of $total: $label"
                    notifyChanged()
                }
            }

            override fun onFinished(result: ScriptRunner.Result) {
                main.post {
                    // Ignore results from a runner that was already replaced or stopped.
                    if (runner !== r) return@post
                    scriptRunning = false
                    runner = null
                    runnerThread = null
                    if (result == ScriptRunner.Result.COMPLETED) {
                        status = "Menu done. Waiting on hold for a person..."
                        startHumanDetection()
                    }
                    notifyChanged()
                }
            }
        }
        runnerThread = Thread({ r.run(plan, listener) }, "dtmf-script").apply { start() }
    }

    private fun stopScript() {
        runner?.cancel()
        runnerThread?.interrupt()
        runner = null
        runnerThread = null
        scriptRunning = false
    }

    private fun startHumanDetection() {
        humanDetector.start { _ -> main.post { showHumanAlert() } }
    }

    /** Called by the "Simulate: a person answered" button until real detection exists. */
    fun simulateHumanAnswered(context: Context) {
        if (appContext == null) appContext = context.applicationContext
        val d = humanDetector
        if (d is ManualHumanDetector && d.isRunning) d.trigger() else showHumanAlert()
    }

    private fun showHumanAlert() {
        val ctx = appContext ?: return
        status = "A person answered!"
        notifyChanged()
        ctx.startActivity(
            Intent(ctx, HumanAnsweredActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    fun hangUp() {
        call?.disconnect()
    }

    fun answer() {
        call?.answer(0 /* VideoProfile.STATE_AUDIO_ONLY */)
    }

    /** Call.Details.getState() is API 31+; Call.getState() works on API 29/30. */
    @Suppress("DEPRECATION")
    fun stateOf(c: Call): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) c.details.state else c.state

    private fun normalize(number: String) = number.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }

    fun describe(state: Int): String = when (state) {
        Call.STATE_NEW, Call.STATE_CONNECTING, Call.STATE_DIALING -> "Dialing..."
        Call.STATE_RINGING -> "Incoming call"
        Call.STATE_ACTIVE -> "Connected"
        Call.STATE_HOLDING -> "On hold"
        Call.STATE_SELECT_PHONE_ACCOUNT -> "Choose a SIM"
        Call.STATE_DISCONNECTING -> "Hanging up..."
        Call.STATE_DISCONNECTED -> "Call ended"
        else -> "Call state $state"
    }
}
