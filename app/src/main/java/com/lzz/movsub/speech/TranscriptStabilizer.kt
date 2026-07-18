package com.lzz.movsub.speech

sealed interface StabilizedTranscript {
    data object Ignored : StabilizedTranscript

    data class Partial(
        val text: String,
        val commonPrefix: String
    ) : StabilizedTranscript

    data class Stable(
        val text: String,
        val stableAtMs: Long
    ) : StabilizedTranscript
}

class TranscriptStabilizer(
    private val requiredMatches: Int = 2
) {
    private var candidate = ""
    private var candidateMatches = 0
    private var lastStable = ""

    init {
        require(requiredMatches >= 2) { "requiredMatches must be at least 2" }
    }

    fun accept(text: String, nowMs: Long): StabilizedTranscript {
        val normalized = text.trim()
        if (normalized.isEmpty()) return StabilizedTranscript.Ignored

        if (normalized == lastStable) return StabilizedTranscript.Ignored

        if (normalized == candidate) {
            candidateMatches += 1
            if (candidateMatches >= requiredMatches) {
                lastStable = normalized
                candidate = ""
                candidateMatches = 0
                return StabilizedTranscript.Stable(normalized, nowMs)
            }
            return StabilizedTranscript.Ignored
        }

        val commonPrefix = candidate.commonPrefixWith(normalized)
        candidate = normalized
        candidateMatches = 1
        return StabilizedTranscript.Partial(normalized, commonPrefix)
    }

    fun reset() {
        candidate = ""
        candidateMatches = 0
        lastStable = ""
    }
}
