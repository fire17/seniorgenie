package org.seniorgenie.app.settings

import android.content.Context
import org.seniorgenie.app.script.ScriptPlanner

/**
 * Small values the user saves once, in private app storage (SharedPreferences).
 * App backup is disabled, so they stay on this phone.
 */
object AppSettings {
    private const val PREFS = "settings"
    private const val OWN_PHONE = "own_phone"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The user's own phone number (digits only), or null if not set. */
    fun ownPhone(context: Context): String? =
        prefs(context).getString(OWN_PHONE, null)?.takeIf { it.isNotEmpty() }

    /** Saves the number (spaces and dashes removed). Returns false if it is not a valid number. */
    fun setOwnPhone(context: Context, raw: String): Boolean {
        val digits = raw.filter { it.isDigit() }
        if (raw.any { !it.isDigit() && it != ' ' && it != '-' }) return false
        if (digits.isEmpty()) {
            prefs(context).edit().remove(OWN_PHONE).apply()
            return true
        }
        if (!ScriptPlanner.isValidValue(digits)) return false
        prefs(context).edit().putString(OWN_PHONE, digits).apply()
        return true
    }
}
