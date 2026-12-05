package org.seniorgenie.app.script

/** Whether a phone menu script has been confirmed against the real service. */
enum class VerificationStatus {
    VERIFIED,
    UNVERIFIED;

    companion object {
        fun parse(raw: String): VerificationStatus = when (raw.lowercase()) {
            "verified" -> VERIFIED
            "unverified" -> UNVERIFIED
            else -> throw ScriptException("Unknown status \"$raw\" (use \"verified\" or \"unverified\")")
        }
    }
}

/** One step of a phone-menu script. */
sealed class Step {
    /** Do nothing for [millis] (e.g. let the greeting play). */
    data class Wait(val millis: Long) : Step()

    /** Send these DTMF keys, one after another. */
    data class Press(val keys: String) : Step()

    /**
     * Send a value the user typed (e.g. an ID number), followed by [then]
     * (often "#"). The value itself never appears in the script.
     */
    data class Input(val field: String, val label: String, val then: String) : Step()
}

/** A phone service the app knows how to navigate. Loaded from the JSON files in assets/services. */
data class ServiceDefinition(
    val id: String,
    val name: String,
    val number: String,
    val status: VerificationStatus,
    val notes: String,
    val steps: List<Step>,
) {
    /** The values the user must type before starting, in script order, de-duplicated by field. */
    val inputs: List<Step.Input>
        get() = steps.filterIsInstance<Step.Input>().distinctBy { it.field }

    val displayName: String
        get() = if (status == VerificationStatus.UNVERIFIED) "$name ($number, UNVERIFIED)" else "$name ($number)"
}
