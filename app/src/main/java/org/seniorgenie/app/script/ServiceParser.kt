package org.seniorgenie.app.script

/**
 * Parses and validates a service file. Example:
 *
 * {
 *   "id": "bezeq", "name": "Bezeq billing", "number": "199", "status": "unverified",
 *   "steps": [
 *     {"type": "wait", "seconds": 6},
 *     {"type": "press", "keys": "1"},
 *     {"type": "input", "field": "id_number", "label": "ID number", "then": "#"}
 *   ]
 * }
 *
 * Special input fields: "own_phone" sends the number saved in Settings, and
 * "sms_code" asks the user to type a code during the call. Any other field is
 * typed on the main screen before the call.
 */
object ServiceParser {

    const val MAX_WAIT_SECONDS = 600.0
    private val DTMF_KEYS = Regex("^[0-9*#]+$")
    private val PHONE_NUMBER = Regex("^\\+?[0-9*#]{2,20}$")
    private val IDENTIFIER = Regex("^[a-z][a-z0-9_]{0,31}$")

    fun isValidNumber(number: String): Boolean = PHONE_NUMBER.matches(number)

    fun isValidId(id: String): Boolean = IDENTIFIER.matches(id)

    fun parse(json: String): ServiceDefinition {
        val root = MiniJson.parse(json) as? Map<*, *>
            ?: throw ScriptException("Service file must be a JSON object")

        val id = root.requireString("id")
        if (!IDENTIFIER.matches(id)) throw ScriptException("Invalid id \"$id\"")
        val name = root.requireString("name")
        val number = root.requireString("number")
        if (!PHONE_NUMBER.matches(number)) throw ScriptException("Invalid number for service \"$id\"")
        val status = VerificationStatus.parse(root.requireString("status"))
        val notes = root.optionalString("notes") ?: ""

        val rawSteps = root["steps"] as? List<*>
            ?: throw ScriptException("\"steps\" must be an array")
        if (rawSteps.isEmpty()) throw ScriptException("\"steps\" must not be empty")
        val steps = rawSteps.mapIndexed { index, raw -> parseStep(index, raw) }

        return ServiceDefinition(id, name, number, status, notes, steps)
    }

    private fun parseStep(index: Int, raw: Any?): Step {
        val obj = raw as? Map<*, *> ?: throw ScriptException("Step $index must be an object")
        return when (val type = obj.requireString("type", index)) {
            "wait" -> {
                val seconds = obj["seconds"] as? Double
                    ?: throw ScriptException("Step $index: \"seconds\" must be a number")
                if (seconds < 0 || seconds > MAX_WAIT_SECONDS || seconds.isNaN()) {
                    throw ScriptException("Step $index: wait must be between 0 and $MAX_WAIT_SECONDS seconds")
                }
                Step.Wait(Math.round(seconds * 1000))
            }
            "press" -> {
                val keys = obj.requireString("keys", index)
                if (!DTMF_KEYS.matches(keys)) throw ScriptException("Step $index: invalid keys \"$keys\"")
                Step.Press(keys)
            }
            "input" -> {
                val field = obj.requireString("field", index)
                if (!IDENTIFIER.matches(field)) throw ScriptException("Step $index: invalid field \"$field\"")
                val label = obj.requireString("label", index)
                val then = obj.optionalString("then") ?: ""
                if (then.isNotEmpty() && !DTMF_KEYS.matches(then)) {
                    throw ScriptException("Step $index: invalid \"then\" keys \"$then\"")
                }
                Step.Input(field, label, then)
            }
            else -> throw ScriptException("Step $index: unknown type \"$type\"")
        }
    }

    private fun Map<*, *>.requireString(key: String, step: Int? = null): String {
        val value = this[key] as? String
        if (value.isNullOrBlank()) {
            val where = if (step == null) "" else "Step $step: "
            throw ScriptException("$where\"$key\" must be a non-empty string")
        }
        return value
    }

    private fun Map<*, *>.optionalString(key: String): String? {
        val value = this[key] ?: return null
        return value as? String ?: throw ScriptException("\"$key\" must be a string")
    }
}
