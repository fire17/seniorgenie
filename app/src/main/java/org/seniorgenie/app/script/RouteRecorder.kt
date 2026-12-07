package org.seniorgenie.app.script

/**
 * Records what a user does during a "learn" call, with the time since the call
 * connected, and turns it into script steps.
 *
 * Example: keys at 6.2 s ("1"), 14.9 s ("2") and 15.3 s ("3") become
 * Wait 6 s, Press "1", Wait 8.5 s, Press "23".
 *
 * Private values (an ID number, an SMS code) are recorded with [recordInput]:
 * only the field name is kept, never the digits that were sent. Keys pressed
 * quickly after a private value (often "#") become that input's "then" keys.
 */
class RouteRecorder(
    /** A key pressed within this time of the previous key joins the same Press step. */
    private val mergeWithinMillis: Long = 1500,
    /** Waits are rounded to the nearest multiple of this. */
    private val roundToMillis: Long = 500,
) {
    private sealed class Event(val startMillis: Long, val endMillis: Long) {
        class Key(val key: Char, at: Long) : Event(at, at)
        class Input(val input: Step.Input, start: Long, end: Long) : Event(start, end)
    }

    private val events = mutableListOf<Event>()

    val isEmpty: Boolean
        get() = events.isEmpty()

    private val lastEnd: Long
        get() = events.lastOrNull()?.endMillis ?: 0L

    /** [atMillis] is the time since the call connected; it must not go backwards. */
    fun record(key: Char, atMillis: Long) {
        require(key in DTMF_KEYS) { "Not a phone key: $key" }
        require(atMillis >= lastEnd) { "Times must not go backwards" }
        events += Event.Key(key, atMillis)
    }

    /**
     * A value from [field] was sent. [startMillis] is when the user started
     * (the wait before it is measured to here); [endMillis] is when the digits
     * were sent (the next wait is measured from here). Typing time is not a wait.
     */
    fun recordInput(field: String, label: String, startMillis: Long, endMillis: Long) {
        require(startMillis >= lastEnd && endMillis >= startMillis) { "Times must not go backwards" }
        events += Event.Input(Step.Input(field, label, ""), startMillis, endMillis)
    }

    /**
     * The recorded route as steps. [endMillis] (when the user tapped "Wait here
     * for a person") is used only when nothing was recorded, so the result is never empty.
     */
    fun toSteps(endMillis: Long): List<Step> {
        if (events.isEmpty()) return listOf(Step.Wait(roundWait(endMillis).coerceAtLeast(roundToMillis)))
        val steps = mutableListOf<Step>()
        val keys = StringBuilder()
        var input: Step.Input? = null // the last step, while keys may still join its "then"
        var previous = 0L

        fun flush() {
            input?.let { steps += it.copy(then = keys.toString()) }
            if (input == null && keys.isNotEmpty()) steps += Step.Press(keys.toString())
            input = null
            keys.setLength(0)
        }

        for (e in events) {
            val gap = e.startMillis - previous
            val joins = e is Event.Key && (keys.isNotEmpty() || input != null) && gap <= mergeWithinMillis
            if (!joins) {
                flush()
                val wait = roundWait(gap)
                if (wait > 0) steps += Step.Wait(wait)
            }
            when (e) {
                is Event.Key -> keys.append(e.key)
                is Event.Input -> input = e.input
            }
            previous = e.endMillis
        }
        flush()
        return steps
    }

    private fun roundWait(millis: Long): Long {
        val rounded = (millis + roundToMillis / 2) / roundToMillis * roundToMillis
        return rounded.coerceAtMost((ServiceParser.MAX_WAIT_SECONDS * 1000).toLong())
    }

    private companion object {
        const val DTMF_KEYS = "0123456789*#"
    }
}
