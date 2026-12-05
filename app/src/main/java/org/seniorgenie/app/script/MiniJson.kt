package org.seniorgenie.app.script

/**
 * A tiny, dependency-free JSON reader.
 *
 * The app's service scripts are small asset files. Parsing them in plain Kotlin
 * (instead of android's org.json) keeps the parser testable on the JVM without
 * a device or Robolectric.
 *
 * Result types: Map<String, Any?>, List<Any?>, String, Double, Boolean, null.
 */
object MiniJson {

    fun parse(text: String): Any? {
        val reader = Reader(text)
        reader.skipWhitespace()
        val value = reader.readValue()
        reader.skipWhitespace()
        if (!reader.atEnd()) throw reader.error("Unexpected trailing content")
        return value
    }

    private class Reader(private val s: String) {
        private var pos = 0

        fun atEnd() = pos >= s.length

        fun error(message: String) = ScriptException("JSON error at offset $pos: $message")

        fun skipWhitespace() {
            while (pos < s.length && s[pos] in " \t\r\n﻿") pos++
        }

        private fun peek(): Char {
            if (atEnd()) throw error("Unexpected end of input")
            return s[pos]
        }

        private fun expect(c: Char) {
            if (peek() != c) throw error("Expected '$c' but found '${s[pos]}'")
            pos++
        }

        fun readValue(): Any? = when (peek()) {
            '{' -> readObject()
            '[' -> readArray()
            '"' -> readString()
            't' -> readLiteral("true", true)
            'f' -> readLiteral("false", false)
            'n' -> readLiteral("null", null)
            else -> readNumber()
        }

        private fun readLiteral(word: String, value: Any?): Any? {
            if (!s.startsWith(word, pos)) throw error("Invalid literal")
            pos += word.length
            return value
        }

        private fun readObject(): Map<String, Any?> {
            expect('{')
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (peek() == '}') {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                if (peek() != '"') throw error("Expected a string key")
                val key = readString()
                skipWhitespace()
                expect(':')
                skipWhitespace()
                if (map.containsKey(key)) throw error("Duplicate key \"$key\"")
                map[key] = readValue()
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> throw error("Expected ',' or '}'")
                }
            }
        }

        private fun readArray(): List<Any?> {
            expect('[')
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (peek() == ']') {
                pos++
                return list
            }
            while (true) {
                skipWhitespace()
                list.add(readValue())
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> throw error("Expected ',' or ']'")
                }
            }
        }

        private fun readString(): String {
            expect('"')
            val sb = StringBuilder()
            while (true) {
                val c = peek()
                pos++
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        val e = peek()
                        pos++
                        when (e) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > s.length) throw error("Truncated \\u escape")
                                val hex = s.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16) ?: throw error("Bad \\u escape")
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> throw error("Bad escape '\\$e'")
                        }
                    }
                    c < ' ' -> throw error("Control character in string")
                    else -> sb.append(c)
                }
            }
        }

        private fun readNumber(): Double {
            val start = pos
            if (pos < s.length && s[pos] == '-') pos++
            while (pos < s.length && (s[pos].isDigit() || s[pos] in ".eE+-")) pos++
            val token = s.substring(start, pos)
            if (token.isEmpty() || token == "-") throw error("Unexpected character")
            return token.toDoubleOrNull() ?: throw error("Bad number '$token'")
        }
    }
}
