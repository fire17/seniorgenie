package org.seniorgenie.app.script

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ServiceWriterTest {

    @Test
    fun writesTheBundledFormat() {
        val file = listOf(
            File("src/main/assets/services/bezeq.json"),
            File("app/src/main/assets/services/bezeq.json"),
        ).first { it.exists() }
        val bundled = ServiceParser.parse(file.readText())
        val json = ServiceWriter.toJson(bundled)
        assertEquals(bundled, ServiceParser.parse(json))
        assertTrue(json.contains("{ \"type\": \"wait\", \"seconds\": 6 }"))
        assertTrue(json.contains("\"status\": \"unverified\""))
    }

    @Test
    fun fractionalWaitsKeepTheirHalfSecond() {
        val def = ServiceDefinition("user_x", "X", "199", VerificationStatus.UNVERIFIED, "", listOf(Step.Wait(8_500)))
        assertTrue(ServiceWriter.toJson(def).contains("\"seconds\": 8.5"))
        assertEquals(def, ServiceParser.parse(ServiceWriter.toJson(def)))
    }

    @Test
    fun quotesControlCharacters() {
        assertEquals("\"a\\\"b\\\\c\\n\\u0001\"", ServiceWriter.quote("a\"b\\c\n\u0001"))
    }

    @Test
    fun newIdsAreValidAndUnique() {
        assertEquals("user_service", ServiceWriter.newId("שירות", emptySet()))
        assertEquals("user_tv_2", ServiceWriter.newId("TV", setOf("user_tv")))
        assertEquals("user_tv_3", ServiceWriter.newId("tv!", setOf("user_tv", "user_tv_2")))
        val long = ServiceWriter.newId("A very long service name that goes on", emptySet())
        assertTrue(long, ServiceParser.isValidId(long))
        assertTrue(long.length <= 32)
    }
}
