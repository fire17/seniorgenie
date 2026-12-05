package org.seniorgenie.app.script

/** A low-level thing the runner does: wait, or send one DTMF key. */
sealed class Action {
    data class Pause(val millis: Long) : Action()

    /** [fromUserInput] marks keys that came from what the user typed; never log them. */
    data class Key(val key: Char, val fromUserInput: Boolean = false) : Action()
}

/** One script step turned into concrete actions, with a label safe to show on screen. */
data class PlannedStep(val label: String, val actions: List<Action>)

/** Turns a script plus the user's typed values into concrete actions. */
object ScriptPlanner {

    const val MAX_INPUT_LENGTH = 32
    private val DIGITS = Regex("^[0-9]+$")

    /**
     * @param inputs field -> value typed by the user. Values are validated
     * (digits only) and never copied into labels.
     */
    fun plan(steps: List<Step>, inputs: Map<String, String>): List<PlannedStep> = steps.map { step ->
        when (step) {
            is Step.Wait -> PlannedStep(
                "Waiting ${formatSeconds(step.millis)}",
                listOf(Action.Pause(step.millis)),
            )
            is Step.Press -> PlannedStep(
                "Pressing ${step.keys}",
                step.keys.map { Action.Key(it) },
            )
            is Step.Input -> {
                val value = inputs[step.field]?.trim().orEmpty()
                validateInput(step, value)
                val suffix = if (step.then.isEmpty()) "" else " then ${step.then}"
                PlannedStep(
                    "Entering ${step.label}$suffix",
                    value.map { Action.Key(it, fromUserInput = true) } + step.then.map { Action.Key(it) },
                )
            }
        }
    }

    fun validateInput(step: Step.Input, value: String) {
        when {
            value.isEmpty() -> throw ScriptException("Please enter the ${step.label}.")
            value.length > MAX_INPUT_LENGTH -> throw ScriptException("The ${step.label} is too long.")
            !DIGITS.matches(value) -> throw ScriptException("The ${step.label} may contain digits only.")
        }
    }

    private fun formatSeconds(millis: Long): String =
        if (millis % 1000 == 0L) "${millis / 1000} s" else String.format(java.util.Locale.ROOT, "%.1f s", millis / 1000.0)
}
