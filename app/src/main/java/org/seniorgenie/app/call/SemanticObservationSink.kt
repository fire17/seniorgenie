package org.seniorgenie.app.call

/**
 * Input boundary only; no engine/provider is installed. No text, audio or identifiers.
 * Capture the active session token before starting work, never fetch a new token for an
 * old result. atMs is the observation's Android elapsedRealtime timestamp, not delivery
 * time. Stale, duplicate, future-dated and ended-session results are dropped.
 * Claims cannot confirm a person or control the call. Safe to submit from any thread.
 */
fun interface SemanticObservationSink {
    fun submit(sessionId: Long, atMs: Long, signal: SemanticSignal)
}

enum class SemanticSignal { MUSIC, SPEECH, ANNOUNCEMENT, HUMAN_CANDIDATE, UNKNOWN, MENU }
