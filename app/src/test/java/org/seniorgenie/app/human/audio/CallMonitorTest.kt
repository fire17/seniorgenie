package org.seniorgenie.app.human.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.seniorgenie.app.human.audio.CallMonitor.AudibleState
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
    fun menuGuardsNonSemanticAudioAndRawConfirmation() {
        val monitor = CallMonitor()
        var time = 0L
        for (source in Provenance.values().filter { it != Provenance.SEMANTIC_ENGINE }) {
            for (signal in listOf(Signal.MUSIC, Signal.SPEECH, Signal.ANNOUNCEMENT,
                Signal.HUMAN_CANDIDATE, Signal.UNKNOWN, Signal.MENU_OBSERVED, Signal.CONFIRM_HUMAN)) {
                assertNull(monitor.feed(time++, signal, source))
                assertEquals(State.MENU, monitor.snapshot.state)
                assertEquals(Phase.MENU, monitor.snapshot.phase)
                assertNull(monitor.snapshot.audibleState)
            }
        }
        assertNull(monitor.feed(time, Signal.CONFIRM_HUMAN, Provenance.SEMANTIC_ENGINE))
        assertEquals(State.MENU, monitor.snapshot.state)
        assertNull(monitor.snapshot.audibleState)
    }

    private val passiveLabels = listOf(
        Signal.UNKNOWN to AudibleState.UNKNOWN,
        Signal.MENU_OBSERVED to AudibleState.MENU,
        Signal.MUSIC to AudibleState.MUSIC,
        Signal.SPEECH to AudibleState.SPEECH,
        Signal.ANNOUNCEMENT to AudibleState.ANNOUNCEMENT,
        Signal.HUMAN_CANDIDATE to AudibleState.HUMAN_CANDIDATE,
    )

    @Test
    fun everySemanticMenuLabelEmitsOnlyAnAudibleChange() {
        val monitor = CallMonitor()
        var time = 0L
        for ((signal, audible) in passiveLabels) {
            val emission = monitor.feed(time, signal, Provenance.SEMANTIC_ENGINE)
            assertNotNull(emission)
            assertEquals(State.MENU, emission?.state)
            assertEquals(Phase.MENU, emission?.phase)
            assertEquals(audible, emission?.audibleState)
            assertEquals(time, emission?.changedAtMs)
            assertNull(monitor.feed(++time, signal, Provenance.SEMANTIC_ENGINE))
            assertEquals(emission, monitor.snapshot)
            time++
        }
    }

    @Test
    fun noObservationAndExplicitUnknownAreDistinctEvenWhenMenuStateDoesNotChange() {
        val monitor = CallMonitor(5)
        assertNull(monitor.snapshot.audibleState)
        val unknown = monitor.feed(5, Signal.UNKNOWN, Provenance.SEMANTIC_ENGINE)
        assertNotNull(unknown)
        assertEquals(State.MENU, unknown?.state)
        assertEquals(AudibleState.UNKNOWN, unknown?.audibleState)
        assertEquals(5L, unknown?.changedAtMs)
        assertNull(monitor.feed(6, Signal.UNKNOWN, Provenance.SEMANTIC_ENGINE))
        assertEquals(unknown, monitor.snapshot)
        val music = monitor.feed(7, Signal.MUSIC, Provenance.SEMANTIC_ENGINE)
        assertEquals(State.MENU, music?.state)
        assertEquals(AudibleState.MUSIC, music?.audibleState)
        assertEquals(7L, music?.changedAtMs)
    }

    @Test
    fun menuDuplicateAndIneligibleInputsAdvanceWatermarkWithoutEmission() {
        val monitor = CallMonitor()
        val music = monitor.feed(10, Signal.MUSIC, Provenance.SEMANTIC_ENGINE)
        assertNotNull(music)
        assertNull(monitor.feed(20, Signal.MUSIC, Provenance.SEMANTIC_ENGINE))
        assertNull(monitor.feed(19, Signal.SPEECH, Provenance.SEMANTIC_ENGINE))
        assertNull(monitor.feed(20, Signal.MENU_OBSERVED, Provenance.SEMANTIC_ENGINE))
        assertEquals(music, monitor.snapshot)
        assertNull(monitor.feed(30, Signal.ANNOUNCEMENT, Provenance.LOCAL_ACOUSTIC))
        assertNull(monitor.feed(29, Signal.UNKNOWN, Provenance.SEMANTIC_ENGINE))
        assertNull(monitor.feed(30, Signal.UNKNOWN, Provenance.SEMANTIC_ENGINE))
        assertEquals(music, monitor.snapshot)
        assertEquals(AudibleState.SPEECH,
            monitor.feed(31, Signal.SPEECH, Provenance.SEMANTIC_ENGINE)?.audibleState)
    }

    @Test
    fun repeatedMenuHumanCandidatesNeverConfirmOrGainControl() {
        val monitor = CallMonitor()
        repeat(100) { index ->
            monitor.feed(index.toLong(), Signal.HUMAN_CANDIDATE, Provenance.SEMANTIC_ENGINE)
            assertEquals(State.MENU, monitor.snapshot.state)
            assertEquals(Phase.MENU, monitor.snapshot.phase)
            assertEquals(AudibleState.HUMAN_CANDIDATE, monitor.snapshot.audibleState)
        }
        val candidate = monitor.snapshot
        var time = 100L
        for (signal in listOf(Signal.CONFIRM_HUMAN, Signal.ENTER_MENU, Signal.ENTER_HOLD, Signal.END)) {
            assertNull(monitor.feed(time++, signal, Provenance.SEMANTIC_ENGINE))
            assertEquals(candidate, monitor.snapshot)
        }
    }

    @Test
    fun phaseControlsClearAudibleOnlyOnActualTransitionAndRepeatsAdvanceWatermark() {
        for (source in listOf(Provenance.MANUAL, Provenance.SYSTEM)) {
            val monitor = CallMonitor()
            val menu = monitor.feed(1, Signal.MENU_OBSERVED, Provenance.SEMANTIC_ENGINE)
            assertNotNull(menu)
            assertNull(monitor.feed(10, Signal.ENTER_MENU, source))
            assertNull(monitor.feed(9, Signal.MUSIC, Provenance.SEMANTIC_ENGINE))
            assertNull(monitor.feed(10, Signal.SPEECH, Provenance.SEMANTIC_ENGINE))
            assertEquals(menu, monitor.snapshot)
            val hold = monitor.feed(11, Signal.ENTER_HOLD, source)
            assertEquals(State.UNKNOWN, hold?.state)
            assertEquals(Phase.HOLD, hold?.phase)
            assertNull(hold?.audibleState)
            assertEquals(11L, hold?.changedAtMs)
            val music = monitor.feed(12, Signal.MUSIC)
            assertNotNull(music)
            assertNull(monitor.feed(20, Signal.ENTER_HOLD, source))
            assertNull(monitor.feed(19, Signal.UNKNOWN, Provenance.SEMANTIC_ENGINE))
            assertNull(monitor.feed(20, Signal.SPEECH, Provenance.SEMANTIC_ENGINE))
            assertEquals(music, monitor.snapshot)
            val backToMenu = monitor.feed(21, Signal.ENTER_MENU, source)
            assertEquals(State.MENU, backToMenu?.state)
            assertEquals(Phase.MENU, backToMenu?.phase)
            assertNull(backToMenu?.audibleState)
            assertEquals(21L, backToMenu?.changedAtMs)
        }
    }

    @Test
    fun resetClearsMenuObservationEmitsAndRejectsOldSessionLabels() {
        val monitor = CallMonitor()
        monitor.feed(10, Signal.UNKNOWN, Provenance.SEMANTIC_ENGINE)
        val oldSession = monitor.snapshot.sessionId
        val reset = monitor.reset(2)
        assertNotNull(reset)
        assertEquals(State.MENU, reset?.state)
        assertEquals(Phase.MENU, reset?.phase)
        assertNull(reset?.audibleState)
        assertEquals(2L, reset?.changedAtMs)
        assertEquals(oldSession + 1, monitor.snapshot.sessionId)
        assertNull(monitor.feed(1000, Signal.MUSIC, Provenance.SEMANTIC_ENGINE, oldSession))
        assertNull(monitor.feed(1, Signal.SPEECH, Provenance.SEMANTIC_ENGINE))
        assertEquals(reset, monitor.snapshot)
        assertEquals(AudibleState.MUSIC,
            monitor.feed(2, Signal.MUSIC, Provenance.SEMANTIC_ENGINE)?.audibleState)
    }

    @Test
    fun endClearsMenuObservationAndRejectsLaterLabelsUntilReset() {
        val monitor = CallMonitor()
        monitor.feed(1, Signal.HUMAN_CANDIDATE, Provenance.SEMANTIC_ENGINE)
        val ended = monitor.feed(2, Signal.END, Provenance.SYSTEM)
        assertEquals(State.ENDED, ended?.state)
        assertNull(ended?.audibleState)
        assertEquals(2L, ended?.changedAtMs)
        for ((index, label) in passiveLabels.withIndex()) {
            assertNull(monitor.feed(index + 3L, label.first, Provenance.SEMANTIC_ENGINE))
            assertEquals(ended, monitor.snapshot)
        }
        assertNotNull(monitor.reset())
        assertNull(monitor.snapshot.audibleState)
        assertEquals(AudibleState.UNKNOWN,
            monitor.feed(0, Signal.UNKNOWN, Provenance.SEMANTIC_ENGINE)?.audibleState)
    }

    @Test
    fun manualConfirmationClearsAudibleAndLatchesBothFieldsUntilEndOrReset() {
        for (endBeforeReset in listOf(false, true)) {
            val monitor = holding()
            monitor.feed(1, Signal.HUMAN_CANDIDATE, Provenance.SEMANTIC_ENGINE)
            val confirmed = monitor.feed(2, Signal.CONFIRM_HUMAN, Provenance.MANUAL)
            assertEquals(State.HUMAN_CONFIRMED, confirmed?.state)
            assertNull(confirmed?.audibleState)
            assertEquals(2L, confirmed?.changedAtMs)
            var time = 3L
            for (signal in Signal.values().filter { it != Signal.END }) {
                for (source in Provenance.values()) {
                    assertNull(monitor.feed(time++, signal, source))
                    assertEquals(confirmed, monitor.snapshot)
                }
            }
            for (source in listOf(Provenance.LOCAL_ACOUSTIC, Provenance.SEMANTIC_ENGINE)) {
                assertNull(monitor.feed(time++, Signal.END, source))
                assertEquals(confirmed, monitor.snapshot)
            }
            if (endBeforeReset) {
                val ended = monitor.feed(time, Signal.END, Provenance.MANUAL)
                assertEquals(State.ENDED, ended?.state)
                assertNull(ended?.audibleState)
            }
            assertNotNull(monitor.reset())
            assertNull(monitor.snapshot.audibleState)
            assertEquals(AudibleState.SPEECH,
                monitor.feed(0, Signal.SPEECH, Provenance.SEMANTIC_ENGINE)?.audibleState)
        }
    }

    @Test
    fun holdPreservesStateMappingAndTracksEligibleAudibleLabels() {
        val monitor = holding()
        val labels = listOf(
            Triple(Signal.MUSIC, AudibleState.MUSIC, State.HOLD_MUSIC),
            Triple(Signal.ANNOUNCEMENT, AudibleState.ANNOUNCEMENT, State.HOLD_ANNOUNCEMENT),
            Triple(Signal.SPEECH, AudibleState.SPEECH, State.SPEECH_UNCONFIRMED),
            Triple(Signal.HUMAN_CANDIDATE, AudibleState.HUMAN_CANDIDATE, State.SPEECH_UNCONFIRMED),
            Triple(Signal.MENU_OBSERVED, AudibleState.MENU, State.SPEECH_UNCONFIRMED),
            Triple(Signal.UNKNOWN, AudibleState.UNKNOWN, State.UNKNOWN),
        )
        var time = 1L
        for ((signal, audible, state) in labels) {
            val emission = monitor.feed(time, signal, Provenance.SEMANTIC_ENGINE)
            assertNotNull(emission)
            assertEquals(Phase.HOLD, emission?.phase)
            assertEquals(state, emission?.state)
            assertEquals(audible, emission?.audibleState)
            assertEquals(time, emission?.changedAtMs)
            assertNull(monitor.feed(++time, signal, Provenance.SEMANTIC_ENGINE))
            assertEquals(emission, monitor.snapshot)
            time++
        }
        val before = monitor.snapshot
        for (signal in listOf(Signal.ANNOUNCEMENT, Signal.HUMAN_CANDIDATE, Signal.MENU_OBSERVED)) {
            assertNull(monitor.feed(time++, signal))
            assertEquals(before, monitor.snapshot)
        }
        for ((signal, audible, state) in listOf(labels[0], labels[2], labels[5])) {
            val emission = monitor.feed(time++, signal)
            assertNotNull(emission)
            assertEquals(state, emission?.state)
            assertEquals(audible, emission?.audibleState)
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
