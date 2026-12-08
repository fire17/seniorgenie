package org.seniorgenie.app.call

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import org.seniorgenie.app.human.HoldHelperService
import org.seniorgenie.app.human.HumanAnsweredActivity
import org.seniorgenie.app.human.HumanDetector
import org.seniorgenie.app.human.ListeningLog
import org.seniorgenie.app.human.ManualHumanDetector
import org.seniorgenie.app.human.MicHoldListener
import org.seniorgenie.app.human.audio.CallMonitor
import org.seniorgenie.app.human.audio.SoundClass
import org.seniorgenie.app.learn.LearnCallActivity
import org.seniorgenie.app.script.PlannedStep
import org.seniorgenie.app.script.Prompter
import org.seniorgenie.app.script.RouteRecorder
import org.seniorgenie.app.script.ScriptRunner
import org.seniorgenie.app.script.Step
import java.util.concurrent.CompletableFuture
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

    /** A value the running script is waiting for (e.g. an SMS code). Answer with [answerAsk]. */
    class Ask(val label: String) {
        internal val answer = CompletableFuture<String>()
    }

    /** What a finished "learn" call produced. */
    class LearnedRoute(val name: String, val number: String, val steps: List<Step>)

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

    /** Set while the script waits for the user to type a value. */
    var pendingAsk: Ask? = null
        private set

    /** True while the microphone listens for a person. */
    var listening = false
        private set

    private var pending: Pending? = null
    private var attachedPlan: List<PlannedStep>? = null
    private var runner: ScriptRunner? = null
    private var runnerThread: Thread? = null
    private var appContext: Context? = null
    private var inCallService: InCallService? = null
    private var routeBeforeSpeaker: Int? = null

    // Learn mode.
    var learning = false
        private set
    private var learnName: String? = null
    private var learnNumber: String? = null
    private var recorder: RouteRecorder? = null
    private var connectedAt: Long? = null

    /** Used when the microphone is not allowed: only the "Simulate" button triggers the alert. */
    private val manualDetector = ManualHumanDetector()
    private var micDetector: MicHoldListener? = null

    // Diagnostics (memory only, no audio): meter, mic status and the listening log.
    private const val LOG_LINES = 60

    /** Latest meter reading while listening, or null. */
    var meter: MicHoldListener.Reading? = null
        private set

    /** Mic source / failure line shown under the status, or null. */
    var micStatus: String? = null
        private set

    /** True when [micStatus] describes a failure. */
    var micProblem = false
        private set

    private val listeningLog = ListeningLog(LOG_LINES)

    /** Increases whenever the listening log changes. */
    var logVersion = 0
        private set

    fun logText(): String = listeningLog.text()

    fun hasLog(): Boolean = !listeningLog.isEmpty()

    private val callMonitor = CallMonitor()
    val monitorSnapshot: CallMonitor.Snapshot get() = callMonitor.snapshot

    /** Read on main before starting external work; null when there is no live session. */
    val monitorSessionId: Long?
        get() = if (call != null && monitorSnapshot.state != CallMonitor.State.ENDED) {
            monitorSnapshot.sessionId
        } else null

    private var monitorStartedAtMs = 0L
    private var monitorSourceAtMs = 0L
    private var monitorAcceptedAtMs = 0L
    private var semanticAtMs: Long? = null
    private var listeningToken: Any? = null

    val semanticObservations = SemanticObservationSink { sessionId, atMs, signal ->
        main.post {
            if (sessionId != monitorSessionId || atMs < monitorStartedAtMs ||
                atMs > SystemClock.elapsedRealtime() || atMs < monitorSourceAtMs ||
                semanticAtMs?.let { atMs <= it } == true) return@post
            semanticAtMs = atMs
            val observation = when (signal) {
                SemanticSignal.MUSIC -> CallMonitor.Signal.MUSIC
                SemanticSignal.SPEECH -> CallMonitor.Signal.SPEECH
                SemanticSignal.ANNOUNCEMENT -> CallMonitor.Signal.ANNOUNCEMENT
                SemanticSignal.HUMAN_CANDIDATE -> CallMonitor.Signal.HUMAN_CANDIDATE
                SemanticSignal.UNKNOWN -> CallMonitor.Signal.UNKNOWN
                SemanticSignal.MENU -> CallMonitor.Signal.MENU_OBSERVED
            }
            observe(observation, CallMonitor.Provenance.SEMANTIC_ENGINE, atMs)
        }
    }

    /** Main-thread adapter: preserve stale rejection while advancing same-ms timestamps. */
    private fun observe(
        signal: CallMonitor.Signal,
        provenance: CallMonitor.Provenance = CallMonitor.Provenance.SYSTEM,
        atMs: Long = SystemClock.elapsedRealtime(),
    ) {
        val sessionId = monitorSessionId ?: return
        if (atMs < monitorStartedAtMs || atMs < monitorSourceAtMs) return
        monitorSourceAtMs = atMs
        monitorAcceptedAtMs = maxOf(atMs, monitorAcceptedAtMs + 1)
        if (callMonitor.accept(CallMonitor.Observation(sessionId, monitorAcceptedAtMs, provenance, signal)) != null) {
            notifyChanged()
        }
    }

    private fun validListeningSession(sessionId: Long, token: Any) =
        sessionId == monitorSessionId && listeningToken === token

    private fun micMonitor(sessionId: Long, token: Any) = object : MicHoldListener.Monitor {
        override fun onStatus(text: String, problem: Boolean) {
            val atMs = SystemClock.elapsedRealtime()
            main.post {
                if (!validListeningSession(sessionId, token)) return@post
                micStatus = text
                micProblem = problem
                if (problem) observe(CallMonitor.Signal.UNKNOWN, CallMonitor.Provenance.LOCAL_ACOUSTIC, atMs)
                notifyChanged()
            }
        }

        override fun onMeter(reading: MicHoldListener.Reading) {
            main.post {
                if (!validListeningSession(sessionId, token)) return@post
                meter = reading
                notifyChanged()
            }
        }

        override fun onSoundClassified(sound: SoundClass) {
            val atMs = SystemClock.elapsedRealtime()
            main.post {
                if (!validListeningSession(sessionId, token)) return@post
                val signal = when (sound) {
                    SoundClass.MUSIC -> CallMonitor.Signal.MUSIC
                    SoundClass.SPEECH -> CallMonitor.Signal.SPEECH
                    SoundClass.SILENCE, SoundClass.TONE -> CallMonitor.Signal.UNKNOWN
                }
                observe(signal, CallMonitor.Provenance.LOCAL_ACOUSTIC, atMs)
            }
        }

        override fun onLog(line: String) {
            main.post {
                if (validListeningSession(sessionId, token)) addLog(line)
            }
        }
    }

    private fun addLog(line: String) {
        listeningLog.add(line)
        logVersion++
        notifyChanged()
    }

    private fun clearDiagnostics() {
        listeningLog.clear()
        logVersion++
        meter = null
        micStatus = null
        micProblem = false
    }

    private var lastDetails: String? = null

    private val clock = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)

    private fun stamp(text: String) = "${clock.format(java.util.Date())} $text"

    /** Keys of [extras], plus values for audio-codec keys only. */
    private fun extrasSummary(extras: android.os.Bundle?): String {
        if (extras == null || extras.isEmpty) return "{}"
        return extras.keySet().sorted().joinToString(",", "{", "}") { key ->
            @Suppress("DEPRECATION")
            if (key.contains("CODEC", ignoreCase = true)) "$key=${extras.get(key)}" else key
        }
    }

    private class Pending(val number: String, val serviceName: String, val plan: List<PlannedStep>, val learn: Boolean)

    fun addListener(l: Listener) {
        listeners += l
    }

    fun removeListener(l: Listener) {
        listeners -= l
    }

    private fun notifyChanged() = listeners.forEach { it.onSessionChanged() }

    /** Called by the main screen just before it places the call. */
    fun prepare(number: String, serviceName: String, plan: List<PlannedStep>) {
        pending = Pending(number, serviceName, plan, learn = false)
    }

    /** Called by the "Add a service" screen just before it places a learn call. */
    fun prepareLearning(number: String, serviceName: String) {
        pending = Pending(number, serviceName, emptyList(), learn = true)
    }

    fun clearPending() {
        pending = null
    }

    private val callCallback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            if (call == this@CallSession.call) addLog(stamp("call state ${describe(state)}"))
            onCallStateChanged(call, state)
        }

        // Experiment: does anything in the call change when a person picks up?
        // Only event names and extra keys are logged, never numbers.
        override fun onConnectionEvent(call: Call, event: String, extras: android.os.Bundle?) {
            if (call == this@CallSession.call) addLog(stamp("call event $event ${extrasSummary(extras)}"))
        }

        override fun onDetailsChanged(call: Call, details: Call.Details) {
            if (call != this@CallSession.call) return
            val summary = "caps=${details.callCapabilities} props=${details.callProperties} ${extrasSummary(details.extras)}"
            if (summary != lastDetails) {
                lastDetails = summary
                addLog(stamp("call details $summary"))
            }
        }
    }

    fun onCallAdded(context: Context, newCall: Call) {
        appContext = context.applicationContext
        if (context is InCallService) inCallService = context
        if (call != null && call != newCall) {
            // Second call (e.g. call waiting): show it, but never run a script on it.
            context.startActivity(InCallActivity.intent(context))
            return
        }
        if (call === newCall) return
        stopHumanDetection(restoreRoute = false)
        call = newCall
        monitorStartedAtMs = SystemClock.elapsedRealtime()
        monitorSourceAtMs = monitorStartedAtMs
        monitorAcceptedAtMs = monitorStartedAtMs
        semanticAtMs = null
        callMonitor.reset(monitorStartedAtMs)
        newCall.registerCallback(callCallback, main)
        connectedAt = null
        lastDetails = null
        clearDiagnostics()

        val p = pending
        pending = null
        val dialed = newCall.details.handle?.schemeSpecificPart
        val matches = p != null &&
            newCall.details.callDirection == Call.Details.DIRECTION_OUTGOING &&
            dialed != null && normalize(dialed) == normalize(p.number)
        if (matches && p!!.learn) {
            learning = true
            learnName = p.serviceName
            learnNumber = p.number
            recorder = RouteRecorder()
            serviceName = p.serviceName
            status = "Calling ${p.serviceName}..."
        } else if (matches) {
            attachedPlan = p!!.plan
            serviceName = p.serviceName
            status = "Calling ${p.serviceName}..."
        } else {
            attachedPlan = null
            serviceName = null
            status = describe(stateOf(newCall))
        }
        context.startActivity(if (learning) LearnCallActivity.intent(context) else InCallActivity.intent(context))
        onCallStateChanged(newCall, stateOf(newCall))
    }

    fun onCallRemoved(removed: Call) {
        removed.unregisterCallback(callCallback)
        if (removed != call) return
        observe(CallMonitor.Signal.END)
        stopScript()
        stopHumanDetection(restoreRoute = false)
        endLearning()
        call = null
        attachedPlan = null
        serviceName = null
        connectedAt = null
        status = "Call ended"
        notifyChanged()
    }

    private fun onCallStateChanged(c: Call, state: Int) {
        if (c != call) return
        if (state == Call.STATE_ACTIVE && connectedAt == null) connectedAt = SystemClock.elapsedRealtime()
        val plan = attachedPlan
        if (state == Call.STATE_ACTIVE && plan != null && runner == null) {
            attachedPlan = null // run once
            startScript(c, plan)
        } else if (state == Call.STATE_DISCONNECTED) {
            observe(CallMonitor.Signal.END)
            stopScript()
            stopHumanDetection(restoreRoute = false)
        }
        if (!scriptRunning && !listening) status = describe(state)
        notifyChanged()
    }

    private fun startScript(c: Call, plan: List<PlannedStep>) {
        val sessionId = monitorSessionId ?: return
        val r = ScriptRunner(CallDtmfSink(c), prompter = Prompter { label -> askUser(label, sessionId) })
        runner = r
        scriptRunning = true
        val listener = object : ScriptRunner.Listener {
            override fun onStepStarted(index: Int, total: Int, label: String) {
                main.post {
                    if (runner !== r) return@post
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
                    pendingAsk = null
                    if (result == ScriptRunner.Result.COMPLETED) {
                        startHumanDetection()
                    } else {
                        status = "Menu stopped. You can press keys yourself or hang up."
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
        pendingAsk?.answer?.complete("")
        pendingAsk = null
        runner = null
        runnerThread = null
        scriptRunning = false
    }

    /** Runs on the script thread: shows the question on the call screen and blocks for the answer. */
    private fun askUser(label: String, sessionId: Long): String? {
        val ask = Ask(label)
        main.post {
            if (sessionId != monitorSessionId || !scriptRunning) {
                ask.answer.complete("")
                return@post
            }
            pendingAsk = ask
            appContext?.let { it.startActivity(InCallActivity.intent(it)) }
            notifyChanged()
        }
        return ask.answer.get().ifEmpty { null }
    }

    /** Called by the call screen's dialog. An empty [value] means "cancel". */
    fun answerAsk(ask: Ask, value: String) {
        if (pendingAsk === ask) pendingAsk = null
        ask.answer.complete(value)
        notifyChanged()
    }

    // Human detection.

    fun canUseMicrophone(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Only call after the last menu key was sent: recorded menu prompts sound like speech too. */
    private fun startHumanDetection() {
        val sessionId = monitorSessionId ?: return
        stopHumanDetection(restoreRoute = true)
        observe(CallMonitor.Signal.ENTER_HOLD)
        val token = Any()
        listeningToken = token
        val ctx = appContext
        val onDetected = HumanDetector.Listener { _ ->
            val atMs = SystemClock.elapsedRealtime()
            main.post {
                if (validListeningSession(sessionId, token)) onHumanDetected(atMs)
            }
        }
        if (ctx != null && canUseMicrophone(ctx) && call != null) {
            switchToSpeaker()
            listening = true
            status = "Menu done. Listening on speaker for a person..."
            micStatus = "Mic: starting..."
            micProblem = false
            val helper = HoldHelperService.isEnabled(ctx)
            addLog("hold helper: ${if (helper) "on" else "off"}${if (HoldHelperService.running) " (running)" else ""}")
            val mic = MicHoldListener(micMonitor(sessionId, token), unprocessedSupported(ctx), helperOn = helper)
            micDetector = mic
            mic.start(onDetected)
        } else {
            status = "Menu done. Waiting on hold. Tap the button when a person answers."
            micStatus = if (ctx != null && !canUseMicrophone(ctx)) "Mic: not allowed (manual button only)" else null
            micProblem = micStatus != null
            micStatus?.let { addLog(it) }
            manualDetector.start(onDetected)
        }
    }

    private fun onHumanDetected(atMs: Long) {
        if (monitorSessionId == null) return
        // Preserve the existing heuristic alert, but never treat it as human confirmation.
        observe(CallMonitor.Signal.SPEECH, CallMonitor.Provenance.LOCAL_ACOUSTIC, atMs)
        stopHumanDetection(restoreRoute = true)
        showHumanAlert(HumanAnsweredActivity.AlertKind.POSSIBLE_UNCONFIRMED)
    }

    private fun unprocessedSupported(ctx: Context): Boolean {
        val am = ctx.getSystemService(AudioManager::class.java) ?: return false
        return am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
    }

    private fun stopHumanDetection(restoreRoute: Boolean) {
        listeningToken = null
        manualDetector.stop()
        micDetector?.stop()
        micDetector = null
        meter = null
        if (listening && restoreRoute) restoreAudioRoute()
        listening = false
        routeBeforeSpeaker = null
    }

    /** Android apps cannot read call audio, so play the call on the speaker and listen with the microphone. */
    @Suppress("DEPRECATION")
    private fun switchToSpeaker() {
        val svc = inCallService ?: return
        routeBeforeSpeaker = svc.callAudioState?.route
        svc.setAudioRoute(CallAudioState.ROUTE_SPEAKER)
    }

    @Suppress("DEPRECATION")
    private fun restoreAudioRoute() {
        val svc = inCallService ?: return
        val previous = routeBeforeSpeaker
        svc.setAudioRoute(
            if (previous == null || previous == CallAudioState.ROUTE_SPEAKER) CallAudioState.ROUTE_WIRED_OR_EARPIECE
            else previous
        )
    }

    /** Explicit caller confirmation during an active call; otherwise an alert-only demo. */
    fun simulateHumanAnswered(context: Context) {
        if (appContext == null) appContext = context.applicationContext
        val current = call
        if (current == null) {
            // Standalone alert demo only: do not alter monitor state or create history.
            showHumanAlert(HumanAnsweredActivity.AlertKind.DEMO)
            return
        }
        if (stateOf(current) != Call.STATE_ACTIVE || monitorSessionId == null) return
        stopScript()
        endLearning()
        observe(CallMonitor.Signal.ENTER_HOLD, CallMonitor.Provenance.MANUAL)
        observe(CallMonitor.Signal.CONFIRM_HUMAN, CallMonitor.Provenance.MANUAL)
        stopHumanDetection(restoreRoute = true)
        showHumanAlert(HumanAnsweredActivity.AlertKind.USER_CONFIRMED)
    }

    private fun showHumanAlert(kind: HumanAnsweredActivity.AlertKind) {
        val ctx = appContext ?: return
        status = ctx.getString(kind.titleRes)
        notifyChanged()
        ctx.startActivity(HumanAnsweredActivity.intent(ctx, kind))
    }

    // Learn mode.

    /** Keys can be recorded once the call has connected. */
    val learnReady: Boolean
        get() = learning && connectedAt != null && call != null

    /** Sends [key] on the call. When [record] is true, it is also added to the route being learned. */
    fun sendLearnKey(key: Char, record: Boolean) {
        val c = call ?: return
        val start = connectedAt ?: return
        if (record) recorder?.record(key, SystemClock.elapsedRealtime() - start)
        main.removeCallbacks(stopTone)
        c.playDtmfTone(key)
        main.postDelayed(stopTone, 200)
    }

    private val stopTone = Runnable { call?.stopDtmfTone() }

    /** Milliseconds since the learn call connected, or null. */
    fun learnElapsed(): Long? = connectedAt?.let { SystemClock.elapsedRealtime() - it }

    /** Records that the user typed a private value (sent, but its digits not stored). */
    fun recordLearnInput(field: String, label: String, startMillis: Long, endMillis: Long) {
        recorder?.recordInput(field, label, startMillis, endMillis)
    }

    /**
     * The user tapped "Wait here for a person". Returns the learned route and
     * switches this call to normal hold waiting, or null if not learning.
     */
    fun finishLearning(): LearnedRoute? {
        val rec = recorder ?: return null
        val end = learnElapsed() ?: return null
        val route = LearnedRoute(learnName.orEmpty(), learnNumber.orEmpty(), rec.toSteps(end))
        endLearning()
        startHumanDetection()
        notifyChanged()
        return route
    }

    private fun endLearning() {
        learning = false
        learnName = null
        learnNumber = null
        recorder = null
    }

    fun hangUp() {
        call?.disconnect()
    }

    fun answer() {
        call?.answer(0) // VideoProfile.STATE_AUDIO_ONLY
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
