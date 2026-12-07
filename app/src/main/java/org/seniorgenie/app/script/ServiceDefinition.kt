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
     * Send a value the user provides (e.g. an ID number), followed by [then]
     * (often "#"). The value itself never appears in the script. Where the value
     * comes from depends on [field]; see [source].
     */
    data class Input(val field: String, val label: String, val then: String) : Step() {

        /** Where the value comes from. */
        enum class Source {
            /** Typed on the main screen before the call; kept in memory only. */
            TYPED_BEFORE_CALL,

            /** The user's own phone number, saved once in Settings. */
            SAVED_SETTING,

            /** A one-time code (e.g. from an SMS), typed into a dialog during the call. */
            DURING_CALL,
        }

        val source: Source
            get() = when (this.field) {
                OWN_PHONE -> Source.SAVED_SETTING
                SMS_CODE -> Source.DURING_CALL
                else -> Source.TYPED_BEFORE_CALL
            }

        companion object {
            const val ID_NUMBER = "id_number"
            const val OWN_PHONE = "own_phone"
            const val SMS_CODE = "sms_code"
        }
    }
}

/** A phone service the app knows how to navigate. Loaded from bundled assets or the user's saved services. */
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
        get() = steps.filterIsInstance<Step.Input>()
            .filter { it.source == Step.Input.Source.TYPED_BEFORE_CALL }
            .distinctBy { it.field }

    /** True if the script sends the phone number saved in Settings. */
    val needsOwnPhone: Boolean
        get() = steps.any { it is Step.Input && it.source == Step.Input.Source.SAVED_SETTING }

    val displayName: String
        get() = if (status == VerificationStatus.UNVERIFIED) "$name ($number, UNVERIFIED)" else "$name ($number)"
}
