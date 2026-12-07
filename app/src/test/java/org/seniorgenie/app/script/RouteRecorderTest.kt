package org.seniorgenie.app.script

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class RouteRecorderTest {

    @Test
    fun gapsTurnIntoRoundedWaitsAndFastPressesMerge() {
        val r = RouteRecorder()
        r.record('1', 6_200)
        r.record('2', 14_900)
        r.record('3', 15_300) // 0.4 s later: same step
        r.record('#', 16_100) // 0.8 s later: same step
        r.record('0', 21_000)
        assertEquals(
            listOf(
                Step.Wait(6_000),
                Step.Press("1"),
                Step.Wait(8_500),
                Step.Press("23#"),
                Step.Wait(5_000),
                Step.Press("0"),
            ),
            r.toSteps(30_000),
        )
    }

    @Test
    fun mergeLimitIsInclusive() {
        val r = RouteRecorder(mergeWithinMillis = 1_000)
        r.record('1', 2_000)
        r.record('2', 3_000) // exactly 1 s: merged
        r.record('3', 4_001) // just over: new step
        assertEquals(
            listOf(Step.Wait(2_000), Step.Press("12"), Step.Wait(1_000), Step.Press("3")),
            r.toSteps(5_000),
        )
    }

    @Test
    fun tinyFirstGapHasNoWaitStep() {
        val r = RouteRecorder()
        r.record('5', 100)
        assertEquals(listOf(Step.Press("5")), r.toSteps(1_000))
    }

    @Test
    fun noKeysGivesASingleWait() {
        assertEquals(listOf(Step.Wait(12_500)), RouteRecorder().toSteps(12_400))
        assertEquals(listOf(Step.Wait(500)), RouteRecorder().toSteps(0))
    }

    @Test
    fun longWaitsAreCapped() {
        val r = RouteRecorder()
        r.record('1', 3_600_000)
        assertEquals(Step.Wait((ServiceParser.MAX_WAIT_SECONDS * 1000).toLong()), r.toSteps(3_600_000).first())
    }

    @Test
    fun privateInputsKeepOnlyTheFieldAndSkipTypingTime() {
        val r = RouteRecorder()
        r.record('1', 5_000)
        r.recordInput(Step.Input.ID_NUMBER, "ID number", 9_000, 25_000) // 16 s of typing
        r.record('#', 25_400) // right after the digits: becomes the input's "then"
        r.recordInput(Step.Input.SMS_CODE, "Code", 40_000, 70_000)
        assertEquals(
            listOf(
                Step.Wait(5_000),
                Step.Press("1"),
                Step.Wait(4_000),
                Step.Input("id_number", "ID number", "#"),
                Step.Wait(14_500),
                Step.Input("sms_code", "Code", ""),
            ),
            r.toSteps(80_000),
        )
    }

    @Test
    fun slowKeyAfterInputIsItsOwnStep() {
        val r = RouteRecorder()
        r.recordInput(Step.Input.SMS_CODE, "Code", 0, 10_000)
        r.record('1', 13_000)
        assertEquals(
            listOf(Step.Input("sms_code", "Code", ""), Step.Wait(3_000), Step.Press("1")),
            r.toSteps(20_000),
        )
    }

    @Test
    fun rejectsBadKeysAndTimeGoingBackwards() {
        val r = RouteRecorder()
        assertThrows(IllegalArgumentException::class.java) { r.record('A', 1_000) }
        r.record('1', 5_000)
        assertThrows(IllegalArgumentException::class.java) { r.record('2', 4_000) }
        assertThrows(IllegalArgumentException::class.java) { r.recordInput("id_number", "ID", 6_000, 5_500) }
    }

    @Test
    fun recordedRouteSurvivesSaveAndLoad() {
        val r = RouteRecorder()
        r.record('1', 6_200)
        r.recordInput(Step.Input.OWN_PHONE, "Phone number", 9_000, 12_000)
        r.record('#', 12_300)
        r.record('2', 17_700)
        val def = ServiceDefinition(
            id = ServiceWriter.newId("My \"Bank\" line", emptySet()),
            name = "My \"Bank\" line",
            number = "*1234",
            status = VerificationStatus.UNVERIFIED,
            notes = "Recorded\non this phone",
            steps = r.toSteps(20_000),
        )
        val json = ServiceWriter.toJson(def)
        assertEquals(def, ServiceParser.parse(json))
        assertEquals("user_my_bank_line", def.id)
    }
}
