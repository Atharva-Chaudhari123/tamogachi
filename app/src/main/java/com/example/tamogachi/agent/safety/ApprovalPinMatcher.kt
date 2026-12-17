package com.example.tamogachi.agent.safety

import java.security.MessageDigest

/**
 * Normalizes typed or spoken PIN strings (e.g. "1 2 3 4", "one two zero nine", "oh seven")
 * and verifies them using constant-time byte equality.
 */
object ApprovalPinMatcher {

    private val WORD_TO_DIGIT = mapOf(
        "zero" to "0",
        "oh" to "0",
        "o" to "0",
        "one" to "1",
        "two" to "2",
        "to" to "2",
        "too" to "2",
        "three" to "3",
        "four" to "4",
        "for" to "4",
        "five" to "5",
        "six" to "6",
        "seven" to "7",
        "eight" to "8",
        "ate" to "8",
        "nine" to "9",
        // Common Hindi spoken digits in en-IN/hi-IN voice transcripts
        "shunya" to "0",
        "ek" to "1",
        "do" to "2",
        "teen" to "3",
        "char" to "4",
        "chaar" to "4",
        "paanch" to "5",
        "panch" to "5",
        "chhe" to "6",
        "che" to "6",
        "saat" to "7",
        "sat" to "7",
        "aath" to "8",
        "ath" to "8",
        "nau" to "9"
    )

    fun normalizePin(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""

        val noPunctuation = trimmed
            .replace("-", " ")
            .replace(",", " ")
            .replace(".", " ")

        val tokens = noPunctuation.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (tokens.isEmpty()) return ""

        // If every token is a digit sequence or recognized digit word, collapse to clean digits.
        val mappedTokens = tokens.mapNotNull { token ->
            val lower = token.lowercase()
            when {
                lower.all { it.isDigit() } -> lower
                WORD_TO_DIGIT.containsKey(lower) -> WORD_TO_DIGIT[lower]
                else -> null
            }
        }
        if (mappedTokens.size == tokens.size) {
            return mappedTokens.joinToString("")
        }

        // Fall back to stripping separators so spoken/spaced alphanumeric PINs also work consistently.
        return trimmed.filterNot { it.isWhitespace() || it == '-' }
    }

    fun matches(storedPin: String?, candidatePin: String?): Boolean {
        val stored = storedPin?.let(::normalizePin).orEmpty()
        val candidate = candidatePin?.let(::normalizePin).orEmpty()
        if (stored.isEmpty() || candidate.isEmpty()) return false
        return MessageDigest.isEqual(
            stored.toByteArray(Charsets.UTF_8),
            candidate.toByteArray(Charsets.UTF_8)
        )
    }
}
