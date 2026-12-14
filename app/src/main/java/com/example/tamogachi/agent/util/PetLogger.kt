package com.example.tamogachi.agent.util

import android.util.Log

/**
 * Centralized Logcat logger for PetAgent.
 *
 * Android's Logcat truncates single log lines around ~4,000 bytes (~4076 chars).
 * Screen dumps can easily exceed that limit, so [dChunked] splits long strings
 * cleanly along newline boundaries so nothing gets cut off.
 */
object PetLogger {

    const val TAG = "PetAgent"
    const val DEFAULT_MAX_CHUNK_CHARS = 3500

    fun d(message: String) {
        runCatching { Log.d(TAG, message) }
    }

    fun w(message: String, throwable: Throwable? = null) {
        runCatching {
            if (throwable != null) {
                Log.w(TAG, message, throwable)
            } else {
                Log.w(TAG, message)
            }
        }
    }

    fun e(message: String, throwable: Throwable? = null) {
        runCatching {
            if (throwable != null) {
                Log.e(TAG, message, throwable)
            } else {
                Log.e(TAG, message)
            }
        }
    }

    /**
     * Logs a potentially very long [body] in numbered chunks under [TAG].
     */
    fun dChunked(
        header: String,
        body: String,
        maxChunkChars: Int = DEFAULT_MAX_CHUNK_CHARS
    ) {
        val chunks = splitIntoChunks(body, maxChunkChars)
        if (chunks.size <= 1) {
            Log.d(TAG, "$header\n${chunks.firstOrNull().orEmpty()}")
            return
        }

        Log.d(TAG, "$header (total ${chunks.size} chunks)")
        chunks.forEachIndexed { idx, chunk ->
            Log.d(TAG, "[$header ${idx + 1}/${chunks.size}]\n$chunk")
        }
    }

    /**
     * Splits [text] into chunks of at most [maxChunkChars] characters,
     * preferring to break on newlines so structured lines stay intact.
     *
     * Kept pure Kotlin so it can be unit-tested without Android framework mocks.
     */
    fun splitIntoChunks(
        text: String,
        maxChunkChars: Int = DEFAULT_MAX_CHUNK_CHARS
    ): List<String> {
        require(maxChunkChars > 0) { "maxChunkChars must be positive" }
        if (text.isEmpty()) return listOf("")
        if (text.length <= maxChunkChars) return listOf(text)

        val chunks = mutableListOf<String>()
        var start = 0
        while (start < text.length) {
            val remaining = text.length - start
            if (remaining <= maxChunkChars) {
                chunks.add(text.substring(start))
                break
            }

            val hardEnd = start + maxChunkChars
            // Prefer splitting right after the last newline inside the window.
            val lastNewline = text.lastIndexOf('\n', startIndex = hardEnd - 1)
            val splitEnd = if (lastNewline >= start) {
                lastNewline + 1
            } else {
                hardEnd
            }

            chunks.add(text.substring(start, splitEnd))
            start = splitEnd
        }
        return chunks
    }
}
