package org.seniorgenie.app.script

import android.content.Context
import android.util.Log

/** Loads every JSON file in assets/services. Broken files are skipped and logged. */
object ServiceRepository {
    private const val DIR = "services"
    private const val TAG = "ServiceRepository"

    fun loadAll(context: Context): List<ServiceDefinition> {
        val names = context.assets.list(DIR).orEmpty().filter { it.endsWith(".json") }.sorted()
        return names.mapNotNull { name ->
            try {
                val text = context.assets.open("$DIR/$name").bufferedReader().use { it.readText() }
                ServiceParser.parse(text)
            } catch (e: Exception) {
                Log.w(TAG, "Skipping $name: ${e.message}")
                null
            }
        }
    }
}
