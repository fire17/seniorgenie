package org.seniorgenie.app.script

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Loads the bundled services (JSON files in the "services" assets folder) and
 * the services the user saved with "Add a service" (filesDir/services).
 * Broken files are skipped and logged.
 */
object ServiceRepository {
    private const val DIR = "services"
    private const val TAG = "ServiceRepository"

    private fun userDir(context: Context) = File(context.filesDir, DIR)

    fun loadAll(context: Context): List<ServiceDefinition> {
        val bundled = loadBundled(context)
        val bundledIds = bundled.map { it.id }.toSet()
        // A user file may not replace a bundled service.
        return bundled + loadUser(context).filter { it.id !in bundledIds }
    }

    private fun loadBundled(context: Context): List<ServiceDefinition> {
        val names = context.assets.list(DIR).orEmpty().filter { it.endsWith(".json") }.sorted()
        return names.mapNotNull { name ->
            parseOrNull(name) { context.assets.open("$DIR/$name").bufferedReader().use { it.readText() } }
        }
    }

    private fun loadUser(context: Context): List<ServiceDefinition> {
        val files = userDir(context).listFiles { f -> f.isFile && f.name.endsWith(".json") }.orEmpty()
        return files.sortedBy { it.name }.mapNotNull { f -> parseOrNull(f.name) { f.readText() } }
    }

    private fun parseOrNull(name: String, read: () -> String): ServiceDefinition? = try {
        ServiceParser.parse(read())
    } catch (e: Exception) {
        Log.w(TAG, "Skipping $name: ${e.message}")
        null
    }

    /** True if [id] is a service the user saved (and so may delete). */
    fun isUserService(context: Context, id: String): Boolean =
        ServiceParser.isValidId(id) && File(userDir(context), "$id.json").isFile

    /** Saves a user service as filesDir/services/ID.json and returns it as loaded back. */
    fun saveUser(context: Context, def: ServiceDefinition): ServiceDefinition {
        require(ServiceParser.isValidId(def.id)) { "Invalid id" }
        val json = ServiceWriter.toJson(def)
        val parsed = ServiceParser.parse(json) // never save a file we could not load again
        val dir = userDir(context)
        dir.mkdirs()
        val tmp = File(dir, "${def.id}.json.tmp")
        tmp.writeText(json)
        if (!tmp.renameTo(File(dir, "${def.id}.json"))) {
            tmp.delete()
            throw java.io.IOException("Could not save the service")
        }
        return parsed
    }

    fun deleteUser(context: Context, id: String): Boolean =
        isUserService(context, id) && File(userDir(context), "$id.json").delete()
}
