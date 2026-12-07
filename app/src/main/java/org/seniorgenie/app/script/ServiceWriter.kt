package org.seniorgenie.app.script

import java.util.Locale

/** Writes a [ServiceDefinition] as JSON in the same format [ServiceParser] reads. */
object ServiceWriter {

    fun toJson(def: ServiceDefinition): String {
        val sb = StringBuilder("{\n")
        sb.append("  \"id\": ").append(quote(def.id)).append(",\n")
        sb.append("  \"name\": ").append(quote(def.name)).append(",\n")
        sb.append("  \"number\": ").append(quote(def.number)).append(",\n")
        sb.append("  \"status\": ").append(quote(def.status.name.lowercase(Locale.ROOT))).append(",\n")
        sb.append("  \"notes\": ").append(quote(def.notes)).append(",\n")
        sb.append("  \"steps\": [\n")
        def.steps.forEachIndexed { i, step ->
            sb.append("    ").append(stepJson(step))
            sb.append(if (i < def.steps.size - 1) ",\n" else "\n")
        }
        sb.append("  ]\n}\n")
        return sb.toString()
    }

    private fun stepJson(step: Step): String = when (step) {
        is Step.Wait -> "{ \"type\": \"wait\", \"seconds\": ${seconds(step.millis)} }"
        is Step.Press -> "{ \"type\": \"press\", \"keys\": ${quote(step.keys)} }"
        is Step.Input -> {
            val then = if (step.then.isEmpty()) "" else ", \"then\": ${quote(step.then)}"
            "{ \"type\": \"input\", \"field\": ${quote(step.field)}, \"label\": ${quote(step.label)}$then }"
        }
    }

    private fun seconds(millis: Long): String =
        if (millis % 1000 == 0L) (millis / 1000).toString() else (millis / 1000.0).toString()

    fun quote(s: String): String {
        val sb = StringBuilder("\"")
        for (c in s) {
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c < ' ' -> sb.append(String.format(Locale.ROOT, "\\u%04x", c.code))
                else -> sb.append(c)
            }
        }
        return sb.append('"').toString()
    }

    /**
     * A file-safe id for a new user service, e.g. "user_my_bank". Non-Latin names
     * fall back to "user_service". Adds "_2", "_3", ... if the id is taken.
     */
    fun newId(name: String, taken: Set<String>): String {
        val slug = name.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(20)
            .trimEnd('_')
        val base = "user_" + slug.ifEmpty { "service" }
        if (base !in taken) return base
        var n = 2
        while ("${base}_$n" in taken) n++
        return "${base}_$n"
    }
}
