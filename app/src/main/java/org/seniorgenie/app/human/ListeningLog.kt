package org.seniorgenie.app.human

/**
 * The last few lines of what the microphone heard (time, source, class,
 * level). Memory only: never written to disk, cleared on the next call.
 * Contains no audio.
 */
class ListeningLog(private val capacity: Int = 60) {

    private val lines = ArrayDeque<String>()

    fun add(line: String) {
        lines.addLast(line)
        while (lines.size > capacity) lines.removeFirst()
    }

    fun clear() = lines.clear()

    fun isEmpty(): Boolean = lines.isEmpty()

    fun lines(): List<String> = lines.toList()

    fun text(): String = lines.joinToString("\n")
}
