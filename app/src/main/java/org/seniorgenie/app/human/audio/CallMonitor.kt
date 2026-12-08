package org.seniorgenie.app.human.audio

/**
 * Silent, deterministic monitoring core. No audio, text, digits, clocks or provider calls.
 * Call from one thread; Android capture, scheduling and notifications belong to a future adapter.
 * This does not use or change HumanAnswerDetector's speech-duration heuristics.
 */
class CallMonitor(startedAtMs: Long = 0L) {

    enum class Phase { MENU, HOLD }
    enum class State {
        MENU, HOLD_MUSIC, HOLD_ANNOUNCEMENT, SPEECH_UNCONFIRMED, HUMAN_CONFIRMED, UNKNOWN, ENDED,
    }
    enum class Provenance { LOCAL_ACOUSTIC, SEMANTIC_ENGINE, MANUAL, SYSTEM }

    enum class Signal {
        MUSIC,
        SPEECH,
        /** A semantic/manual label, not something inferred from local speech duration. */
        ANNOUNCEMENT,
        /** A future engine's claim is still only a candidate, never confirmation. */
        HUMAN_CANDIDATE,
        UNKNOWN,
        /** Controls accept MANUAL/SYSTEM; CONFIRM_HUMAN accepts MANUAL only. */
        ENTER_MENU, ENTER_HOLD, CONFIRM_HUMAN, END,
    }

    data class Observation(
        val sessionId: Long,
        /** Nonnegative monotonic time, in the same clock domain as session start. */
        val atMs: Long,
        val provenance: Provenance,
        val signal: Signal,
    ) {
        init {
            require(atMs >= 0) { "Negative observation timestamp" }
        }
    }

    data class Snapshot(
        val sessionId: Long,
        val phase: Phase,
        val state: State,
        /** Time of the last state transition, not the most recent duplicate observation. */
        val changedAtMs: Long,
    )

    init {
        require(startedAtMs >= 0) { "Negative session timestamp" }
    }

    var snapshot = Snapshot(0L, Phase.MENU, State.MENU, startedAtMs)
        private set

    // A fresh session accepts an observation exactly at its start time. Thereafter times
    // must strictly increase, including observations which do not change the state.
    private var lastObservedAtMs: Long? = null
    private var sessionStartedAtMs = startedAtMs

    /**
     * Returns an emission only when state changes. Wrong-session, stale, equal-time and
     * post-END inputs do nothing. Every otherwise fresh observation advances the watermark,
     * even if its source/phase is ineligible; adapters must serialize a common clock.
     * Equal-time conflicting inputs are first-wins; no reordering or buffering is attempted.
     *
     * MENU cannot infer HOLD or a human from audio. The caller explicitly enters HOLD.
     * Only MANUAL CONFIRM_HUMAN in HOLD confirms, immediately, without a duration threshold
     * or a prior model claim. It means the caller independently verified a live person;
     * adapters must never translate a model claim or local speech into this signal.
     * Confirmation is latched until END/reset, so later acoustic windows cannot revoke it.
     */
    fun accept(observation: Observation): Snapshot? {
        if (snapshot.state == State.ENDED || observation.sessionId != snapshot.sessionId) return null
        if (observation.atMs < sessionStartedAtMs) return null
        val previousTime = lastObservedAtMs
        if (previousTime != null && observation.atMs <= previousTime) return null
        lastObservedAtMs = observation.atMs

        val manual = observation.provenance == Provenance.MANUAL
        val control = manual || observation.provenance == Provenance.SYSTEM
        val nextState = when (observation.signal) {
            Signal.END -> if (control) State.ENDED else snapshot.state
            else -> {
                if (snapshot.state == State.HUMAN_CONFIRMED) return null
                when (observation.signal) {
                    Signal.ENTER_MENU -> {
                        if (!control) return null
                        return transition(Phase.MENU, State.MENU, observation.atMs)
                    }
                    Signal.ENTER_HOLD -> {
                        if (!control || snapshot.phase == Phase.HOLD) return null
                        return transition(Phase.HOLD, State.UNKNOWN, observation.atMs)
                    }
                    Signal.CONFIRM_HUMAN ->
                        if (manual && snapshot.phase == Phase.HOLD) State.HUMAN_CONFIRMED else snapshot.state
                    else -> {
                        if (snapshot.phase == Phase.MENU) return null
                        when (observation.signal) {
                            Signal.MUSIC -> State.HOLD_MUSIC
                            Signal.SPEECH -> State.SPEECH_UNCONFIRMED
                            Signal.HUMAN_CANDIDATE ->
                                if (observation.provenance != Provenance.LOCAL_ACOUSTIC) {
                                    State.SPEECH_UNCONFIRMED
                                } else snapshot.state
                            Signal.ANNOUNCEMENT ->
                                if (observation.provenance != Provenance.LOCAL_ACOUSTIC) {
                                    State.HOLD_ANNOUNCEMENT
                                } else snapshot.state
                            Signal.UNKNOWN -> State.UNKNOWN
                            else -> snapshot.state
                        }
                    }
                }
            }
        }
        return transition(snapshot.phase, nextState, observation.atMs)
    }

    /**
     * Starts a new MENU session with a new token, even if the state was already MENU.
     * Old-session observations cannot affect it. The new clock may restart at zero.
     * Like accept, returns null if state did not change; read snapshot for the new token.
     */
    fun reset(startedAtMs: Long = 0L): Snapshot? {
        require(startedAtMs >= 0) { "Negative session timestamp" }
        val previousState = snapshot.state
        snapshot = Snapshot(Math.addExact(snapshot.sessionId, 1L), Phase.MENU, State.MENU, startedAtMs)
        sessionStartedAtMs = startedAtMs
        lastObservedAtMs = null
        return snapshot.takeIf { previousState != it.state }
    }

    private fun transition(phase: Phase, state: State, atMs: Long): Snapshot? {
        if (snapshot.state == state) return null
        snapshot = Snapshot(snapshot.sessionId, phase, state, atMs)
        return snapshot
    }
}
