package org.seniorgenie.app.script

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptRunnerTest {

    /** Records everything the runner does, in order, without real sleeping. */
    private class Recorder : DtmfSink, Sleeper {
        val events = mutableListOf<String>()
        var onSleep: (() -> Unit)? = null

        override fun startTone(key: Char) {
            events += "start:$key"
        }

        override fun stopTone() {
            events += "stop"
        }

        override fun sleep(millis: Long) {
            events += "sleep:$millis"
            onSleep?.invoke()
        }

        fun keys() = events.filter { it.startsWith("start:") }.joinToString("") { it.removePrefix("start:") }
    }

    private val bezeqSteps = listOf(
        Step.Wait(6000),
        Step.Press("1"),
        Step.Input("id_number", "ID number", "#"),
        Step.Press("2"),
        Step.Press("0"),
    )

    @Test
    fun planExpandsInputAndKeepsValueOutOfLabels() {
        val plan = ScriptPlanner.plan(bezeqSteps, mapOf("id_number" to " 012345678 "))
        assertEquals(5, plan.size)
        assertEquals(listOf(Action.Pause(6000)), plan[0].actions)
        val input = plan[2]
        assertEquals("Entering ID number then #", input.label)
        assertEquals(10, input.actions.size)
        assertTrue(input.actions.take(9).all { it is Action.Key && it.fromUserInput })
        assertEquals(Action.Key('#', fromUserInput = false), input.actions.last())
        assertTrue(plan.none { it.label.contains("012345678") })
    }

    @Test
    fun planRejectsMissingOrNonDigitInput() {
        assertThrows(ScriptException::class.java) { ScriptPlanner.plan(bezeqSteps, emptyMap()) }
        assertThrows(ScriptException::class.java) { ScriptPlanner.plan(bezeqSteps, mapOf("id_number" to "12a4")) }
        assertThrows(ScriptException::class.java) {
            ScriptPlanner.plan(bezeqSteps, mapOf("id_number" to "1".repeat(ScriptPlanner.MAX_INPUT_LENGTH + 1)))
        }
    }

    @Test
    fun runnerSendsKeysInOrderWithTonePauses() {
        val rec = Recorder()
        val runner = ScriptRunner(rec, rec, DtmfTiming(toneMillis = 150, gapMillis = 300))
        val labels = mutableListOf<String>()
        var finished: ScriptRunner.Result? = null

        val result = runner.run(
            ScriptPlanner.plan(bezeqSteps, mapOf("id_number" to "42")),
            object : ScriptRunner.Listener {
                override fun onStepStarted(index: Int, total: Int, label: String) {
                    labels += "$index/$total $label"
                }

                override fun onFinished(result: ScriptRunner.Result) {
                    finished = result
                }
            },
        )

        assertEquals(ScriptRunner.Result.COMPLETED, result)
        assertEquals(ScriptRunner.Result.COMPLETED, finished)
        assertEquals("142#20", rec.keys())
        assertEquals("sleep:6000", rec.events.first())
        // Each key: start, tone-length sleep, stop, gap sleep.
        assertEquals(listOf("start:1", "sleep:150", "stop", "sleep:300"), rec.events.subList(1, 5))
        assertEquals(
            listOf("0/5 Waiting 6 s", "1/5 Pressing 1", "2/5 Entering ID number then #", "3/5 Pressing 2", "4/5 Pressing 0"),
            labels,
        )
    }

    @Test
    fun cancelStopsBeforeRemainingSteps() {
        val rec = Recorder()
        val runner = ScriptRunner(rec, rec)
        rec.onSleep = { if (rec.events.count { it.startsWith("start:") } == 1) runner.cancel() }

        val result = runner.run(ScriptPlanner.plan(bezeqSteps, mapOf("id_number" to "42")))

        assertEquals(ScriptRunner.Result.CANCELLED, result)
        assertEquals("1", rec.keys())
        assertEquals("stop", rec.events.last { it == "stop" || it.startsWith("start:") })
    }

    @Test
    fun interruptionAlwaysStopsTheToneAndCancels() {
        val rec = Recorder()
        rec.onSleep = { if (rec.events.last() == "sleep:200") throw InterruptedException() }
        val runner = ScriptRunner(rec, rec)

        val result = runner.run(listOf(PlannedStep("Pressing 9", listOf(Action.Key('9')))))

        assertEquals(ScriptRunner.Result.CANCELLED, result)
        assertEquals(listOf("start:9", "sleep:200", "stop"), rec.events)
        assertTrue(Thread.interrupted()) // clears the flag for other tests
        assertFalse(Thread.currentThread().isInterrupted)
    }
}
