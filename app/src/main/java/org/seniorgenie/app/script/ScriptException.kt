package org.seniorgenie.app.script

/** Thrown for malformed service files, invalid steps, or invalid user input. */
class ScriptException(message: String) : IllegalArgumentException(message)
