package org.seniorgenie.app.human.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.seniorgenie.app.human.audio.CallMonitor.Phase
import org.seniorgenie.app.human.audio.CallMonitor.Provenance
import org.seniorgenie.app.human.audio.CallMonitor.Signal
import org.seniorgenie.app.human.audio.CallMonitor.State

class CallMonitorTest {

    private fun CallMonitor.feed(
        atMs: Long,
        signal: Signal,
        provenance: Provenance = Provenance.LOCAL_ACOUSTIC,
        sessionId: Long = snapshot.sessionId,
    ) = accept(CallMonitor.Observation(sessionId, atMs, provenance, signal))

    private fun holding(): CallMonitor = CallMonitor().apply {
        feed(0, Signal.ENTER_HOLD, Provenance.MANUAL)
    }

    @Test
    fun menuGuardsAudioAndUnconfirmedSemanticClaims() {
        val monitor = CallMonitor()
        var time = 0L
        for (source in Provenance.values()) {
            for (signal in listOf(Signal.MUSIC, Signal.SPEECH, Signal.ANNOUNCEMENT,
                Signal.HUMAN_CANDIDATE, Signal.UNKNOWN, Signal.CONFIRM_HUMAN)) {
                assertNull(monitor.feed(time++, signal, source))
                assertEquals(State.MENU, monitor.snapshot.state)
                assertEquals(Phase.MENU, monitor.snapshot.phase)
            }
        }
    }

    @Test
    fun acousticAndSemanticSourcesCannotChangePhaseOrEnd() {
        val monitor = CallMonitor()
        var time = 0L
        for (source in listOf(Provenance.LOCAL_ACOUSTIC, Provenance.SEMANTIC_ENGINE)) {
            assertNull(monitor.feed(time++, Signal.ENTER_HOLD, source))
            assertNull(monitor.feed(time++, Signal.END, source))
        }
        assertEquals(State.MENU, monitor.snapshot.state)
        assertEquals(State.UNKNOWN, monitor.feed(time++, Signal.ENTER_HOLD, Provenance.MANUAL)?.state)
        for (source in listOf(Provenance.LOCAL_ACOUSTIC, Provenance.SEMANTIC_ENGINE)) {
            assertNull(monitor.feed(time++, Signal.ENTER_MENU, source))
        }
        assertEquals(Phase.HOLD, monitor.snapshot.phase)
        assertEquals(State.MENU, monitor.feed(time, Signal.ENTER_MENU, Provenance.MANUAL)?.state)
    }

    @Test
    fun systemLifecycleControlsNeverConfirmHuman() {
        val monitor = CallMonitor()
        assertNotNull(monitor.feed(0, Signal.ENTER_HOLD, Provenance.SYSTEM))
        assertNull(monitor.feed(1, Signal.CONFIRM_HUMAN, Provenance.SYSTEM))
        assertEquals(State.UNKNOWN, monitor.snapshot.state)
        assertNotNull(monitor.feed(2, Signal.ENTER_MENU, Provenance.SYSTEM))
        assertEquals(Phase.MENU, monitor.snapshot.phase)
        assertEquals(State.ENDED, monitor.feed(3, Signal.END, Provenance.SYSTEM)?.state)
    }

    @Test
    fun sustainedLocalSpeechIncludingIvrAndAdsNeverConfirms() {
        val monitor = holding()
        monitor.feed(1, Signal.MUSIC)
        repeat(1_000) { index ->
            monitor.feed(index + 2L, Signal.SPEECH)
            assertEquals(State.SPEECH_UNCONFIRMED, monitor.snapshot.state)
        }
        assertNull(monitor.feed(1002, Signal.CONFIRM_HUMAN))
        assertNull(monitor.feed(1003, Signal.HUMAN_CANDIDATE))
        assertNull(monitor.feed(1004, Signal.ANNOUNCEMENT))
        assertEquals(State.SPEECH_UNCONFIRMED, monitor.snapshot.state)
    }

    @Test
    fun repeatedAnnouncementsAndMusicEmitOnlyOnChange() {
        val monitor = holding()
        val emissions = mutableListOf<State>()
        fun feed(time: Long, signal: Signal, source: Provenance = Provenance.LOCAL_ACOUSTIC) {
            monitor.feed(time, signal, source)?.let { emissions += it.state }
        }
        feed(1, Signal.MUSIC)
        feed(2, Signal.MUSIC)
        feed(3, Signal.ANNOUNCEMENT, Provenance.SEMANTIC_ENGINE)
        feed(4, Signal.ANNOUNCEMENT, Provenance.SEMANTIC_ENGINE)
        feed(5, Signal.ANNOUNCEMENT, Provenance.SEMANTIC_ENGINE)
        assertEquals(3L, monitor.snapshot.changedAtMs)
        feed(6, Signal.MUSIC)
        feed(7, Signal.SPEECH)
        feed(8, Signal.SPEECH)
        feed(9, Signal.UNKNOWN)
        feed(10, Signal.UNKNOWN)
        assertEquals(listOf(State.HOLD_MUSIC, State.HOLD_ANNOUNCEMENT,
            State.HOLD_MUSIC, State.SPEECH_UNCONFIRMED, State.UNKNOWN), emissions)
        assertEquals(9L, monitor.snapshot.changedAtMs)
    }

    @Test
    fun evenRepeatedSemanticHumanClaimsRemainTentative() {
        val monitor = holding()
        repeat(100) { index ->
            monitor.feed(index + 1L, Signal.HUMAN_CANDIDATE, Provenance.SEMANTIC_ENGINE)
            assertEquals(State.SPEECH_UNCONFIRMED, monitor.snapshot.state)
        }
        assertNull(monitor.feed(101, Signal.CONFIRM_HUMAN, Provenance.SEMANTIC_ENGINE))
        assertEquals(State.SPEECH_UNCONFIRMED, monitor.snapshot.state)
        assertEquals(State.HOLD_ANNOUNCEMENT,
            monitor.feed(102, Signal.ANNOUNCEMENT, Provenance.SEMANTIC_ENGINE)?.state)
    }

    @Test
    fun explicitCallerConfirmationIsImmediateAndLatched() {
        val monitor = holding()
        // No speech-duration threshold, prior hold music or model claim is required.
        val emission = monitor.feed(1, Signal.CONFIRM_HUMAN, Provenance.MANUAL)
        assertNotNull(emission)
        assertEquals(State.HUMAN_CONFIRMED, emission?.state)
        assertEquals(1L, emission?.changedAtMs)
        var time = 2L
        for (signal in Signal.values().filter { it != Signal.END }) {
            for (source in Provenance.values()) {
                assertNull(monitor.feed(time++, signal, source))
                assertEquals(emission, monitor.snapshot)
            }
        }
        assertEquals(State.ENDED, monitor.feed(time, Signal.END, Provenance.MANUAL)?.state)
    }

    @Test
    fun staleAndEqualTimeInputsCannotOverrideEvenAfterDuplicates() {
        val monitor = holding()
        monitor.feed(10, Signal.MUSIC)
        assertNull(monitor.feed(20, Signal.MUSIC))
        assertNull(monitor.feed(19, Signal.CONFIRM_HUMAN, Provenance.MANUAL))
        assertNull(monitor.feed(20, Signal.END, Provenance.MANUAL))
        assertEquals(State.HOLD_MUSIC, monitor.snapshot.state)
        assertEquals(10L, monitor.snapshot.changedAtMs)
        assertEquals(State.SPEECH_UNCONFIRMED, monitor.feed(21, Signal.SPEECH)?.state)
    }

    @Test
    fun ineligibleInputsStillAdvanceWatermark() {
        val monitor = holding()
        assertNull(monitor.feed(10, Signal.CONFIRM_HUMAN, Provenance.SEMANTIC_ENGINE))
        assertNull(monitor.feed(9, Signal.CONFIRM_HUMAN, Provenance.MANUAL))
        assertEquals(State.UNKNOWN, monitor.snapshot.state)
        assertNotNull(monitor.feed(11, Signal.CONFIRM_HUMAN, Provenance.MANUAL))
    }

    @Test
    fun terminalStateIgnoresEveryInputUntilReset() {
        val monitor = holding()
        assertEquals(State.ENDED, monitor.feed(1, Signal.END, Provenance.MANUAL)?.state)
        val ended = monitor.snapshot
        var time = 2L
        for (signal in Signal.values()) {
            for (source in Provenance.values()) {
                assertNull(monitor.feed(time++, signal, source))
                assertEquals(ended, monitor.snapshot)
            }
        }
        assertEquals(State.MENU, monitor.reset()?.state)
        assertEquals(Phase.MENU, monitor.snapshot.phase)
        assertEquals(ended.sessionId + 1, monitor.snapshot.sessionId)
        assertEquals(State.UNKNOWN, monitor.feed(0, Signal.ENTER_HOLD, Provenance.MANUAL)?.state)
    }

    @Test
    fun resetRejectsOldSessionAndClearsClockAndConfirmation() {
        val monitor = holding()
        monitor.feed(100, Signal.CONFIRM_HUMAN, Provenance.MANUAL)
        val oldSession = monitor.snapshot.sessionId
        monitor.reset(5)
        val fresh = monitor.snapshot
        assertNull(monitor.feed(1000, Signal.END, Provenance.MANUAL, oldSession))
        assertNull(monitor.feed(4, Signal.ENTER_HOLD, Provenance.MANUAL))
        assertEquals(fresh, monitor.snapshot)
        assertNotNull(monitor.feed(5, Signal.ENTER_HOLD, Provenance.MANUAL))
        assertNotNull(monitor.feed(6, Signal.MUSIC))
    }

    @Test
    fun resetFromMenuStillCreatesNewSessionWithoutSameStateEmission() {
        val monitor = CallMonitor(10)
        assertNull(monitor.feed(9, Signal.ENTER_HOLD, Provenance.MANUAL))
        assertNull(monitor.reset(2))
        assertEquals(1L, monitor.snapshot.sessionId)
        assertEquals(2L, monitor.snapshot.changedAtMs)
        assertNotNull(monitor.feed(2, Signal.ENTER_HOLD, Provenance.MANUAL))
        assertNull(monitor.feed(3, Signal.ENTER_HOLD, Provenance.MANUAL))
        assertEquals(2L, monitor.snapshot.changedAtMs)
    }

    @Test
    fun negativeTimestampsAreRejectedWithoutMutation() {
        fun rejects(block: () -> Unit) {
            var rejected = false
            try {
                block()
            } catch (_: IllegalArgumentException) {
                rejected = true
            }
            assertTrue(rejected)
        }
        rejects { CallMonitor(-1) }
        rejects { CallMonitor.Observation(0, -1, Provenance.MANUAL, Signal.END) }
        val monitor = holding()
        val before = monitor.snapshot
        rejects { monitor.reset(-1) }
        assertEquals(before, monitor.snapshot)
    }

    @Test
    fun identicalObservationSequencesProduceIdenticalEmissions() {
        val observations = listOf(
            CallMonitor.Observation(0, 0, Provenance.MANUAL, Signal.ENTER_HOLD),
            CallMonitor.Observation(0, 1, Provenance.LOCAL_ACOUSTIC, Signal.MUSIC),
            CallMonitor.Observation(0, 2, Provenance.SEMANTIC_ENGINE, Signal.HUMAN_CANDIDATE),
            CallMonitor.Observation(0, 3, Provenance.MANUAL, Signal.CONFIRM_HUMAN),
            CallMonitor.Observation(0, 4, Provenance.MANUAL, Signal.END),
        )
        val first = CallMonitor()
        val second = CallMonitor()
        assertEquals(observations.mapNotNull(first::accept), observations.mapNotNull(second::accept))
        assertEquals(first.snapshot, second.snapshot)
    }
}
