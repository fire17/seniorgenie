package org.seniorgenie.app.script

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ServiceParserTest {

    private fun service(steps: String, extra: String = "") = """
        {"id": "demo", "name": "Demo", "number": "199", "status": "unverified"$extra,
         "steps": $steps}
    """.trimIndent()

    @Test
    fun parsesAllStepTypes() {
        val def = ServiceParser.parse(
            service(
                """[{"type":"wait","seconds":1.5},{"type":"press","keys":"12#"},
                   {"type":"input","field":"id_number","label":"ID number","then":"#"}]"""
            )
        )
        assertEquals("demo", def.id)
        assertEquals(VerificationStatus.UNVERIFIED, def.status)
        assertEquals(
            listOf(Step.Wait(1500), Step.Press("12#"), Step.Input("id_number", "ID number", "#")),
            def.steps,
        )
        assertEquals(listOf("id_number"), def.inputs.map { it.field })
        assertTrue(def.displayName.contains("UNVERIFIED"))
    }

    @Test
    fun bundledBezeqAssetMatchesExpectedScript() {
        val file = listOf(
            File("src/main/assets/services/bezeq.json"),
            File("app/src/main/assets/services/bezeq.json"),
        ).first { it.exists() }
        val def = ServiceParser.parse(file.readText())
        assertEquals("199", def.number)
        assertEquals(VerificationStatus.UNVERIFIED, def.status)
        assertEquals(
            listOf(
                Step.Wait(6000),
                Step.Press("1"),
                Step.Input("id_number", "ID number", "#"),
                Step.Press("2"),
                Step.Press("0"),
            ),
            def.steps,
        )
    }

    @Test
    fun rejectsUnknownStepType() {
        assertThrows(ScriptException::class.java) {
            ServiceParser.parse(service("""[{"type":"dance"}]"""))
        }
    }

    @Test
    fun rejectsInvalidDtmfKeys() {
        assertThrows(ScriptException::class.java) {
            ServiceParser.parse(service("""[{"type":"press","keys":"1a"}]"""))
        }
        assertThrows(ScriptException::class.java) {
            ServiceParser.parse(service("""[{"type":"input","field":"x","label":"X","then":"!"}]"""))
        }
    }

    @Test
    fun rejectsBadWaits() {
        assertThrows(ScriptException::class.java) {
            ServiceParser.parse(service("""[{"type":"wait","seconds":-1}]"""))
        }
        assertThrows(ScriptException::class.java) {
            ServiceParser.parse(service("""[{"type":"wait","seconds":"6"}]"""))
        }
        assertThrows(ScriptException::class.java) {
            ServiceParser.parse(service("""[{"type":"wait","seconds":9999}]"""))
        }
    }

    @Test
    fun rejectsMissingFieldsAndEmptySteps() {
        assertThrows(ScriptException::class.java) { ServiceParser.parse(service("[]")) }
        assertThrows(ScriptException::class.java) {
            ServiceParser.parse("""{"id":"demo","name":"Demo","status":"unverified","steps":[]}""")
        }
        assertThrows(ScriptException::class.java) {
            ServiceParser.parse(service("""[{"type":"wait","seconds":1}]""").replace("unverified", "maybe"))
        }
    }

    @Test
    fun rejectsMalformedJson() {
        assertThrows(ScriptException::class.java) { ServiceParser.parse("{") }
        assertThrows(ScriptException::class.java) { ServiceParser.parse("""{"id":"a",}""") }
        assertThrows(ScriptException::class.java) { ServiceParser.parse("[] trailing") }
        assertThrows(ScriptException::class.java) { ServiceParser.parse("""{"a":1,"a":2}""") }
    }

    @Test
    fun miniJsonHandlesEscapesAndLiterals() {
        val parsed = MiniJson.parse("""{"s":"a\"bA\n","t":true,"f":false,"n":null,"x":[1,-2.5e1]}""")
        assertEquals(
            mapOf("s" to "a\"bA\n", "t" to true, "f" to false, "n" to null, "x" to listOf(1.0, -25.0)),
            parsed,
        )
    }

    @Test
    fun parsesSpecialInputFields() {
        val def = ServiceParser.parse(
            service(
                """[{"type":"input","field":"id_number","label":"ID number","then":"#"},
                   {"type":"input","field":"own_phone","label":"Phone number","then":"#"},
                   {"type":"input","field":"sms_code","label":"SMS code","then":"*"}]"""
            )
        )
        val (id, phone, sms) = def.steps.map { it as Step.Input }
        assertEquals(Step.Input.Source.TYPED_BEFORE_CALL, id.source)
        assertEquals(Step.Input.Source.SAVED_SETTING, phone.source)
        assertEquals(Step.Input.Source.DURING_CALL, sms.source)
        assertEquals("*", sms.then)
        // Only the ID number is typed on the main screen.
        assertEquals(listOf("id_number"), def.inputs.map { it.field })
        assertTrue(def.needsOwnPhone)
    }

    @Test
    fun specialFieldsWithoutThenAreAllowed() {
        val def = ServiceParser.parse(service("""[{"type":"input","field":"sms_code","label":"Code"}]"""))
        assertEquals(listOf(Step.Input("sms_code", "Code", "")), def.steps)
        assertEquals(emptyList<Step.Input>(), def.inputs)
        assertEquals(false, def.needsOwnPhone)
    }

    @Test
    fun rejectsBadSpecialInputs() {
        assertThrows(ScriptException::class.java) {
            ServiceParser.parse(service("""[{"type":"input","field":"sms_code","then":"#"}]""")) // no label
        }
        assertThrows(ScriptException::class.java) {
            ServiceParser.parse(service("""[{"type":"input","field":"Own-Phone","label":"P"}]"""))
        }
    }
}
