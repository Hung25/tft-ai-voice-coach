package com.tftcoach.app.service

/**
 * Low-latency incremental sentence splitter for SSE text streams.
 * Emits complete sentences immediately on `.`, `!`, `?`, or `\n` while protecting numeric decimals
 * and TFT patch numbers (e.g., "14.23", "3.8") from being broken mid-token.
 */
class SentenceStreamBuffer {

    private val buffer = StringBuilder(256)

    /**
     * Appends an incoming SSE text chunk and returns zero or more complete, TTS-ready sentences.
     */
    @Synchronized
    fun appendChunk(chunk: String): List<String> {
        if (chunk.isEmpty()) return emptyList()
        buffer.append(chunk)
        return extractCompleteSentences()
    }

    /**
     * Flushes any trailing partial text when the SSE stream completes.
     */
    @Synchronized
    fun flushRemaining(): String? {
        if (buffer.isEmpty()) return null
        val cleaned = sanitizeForSpeech(buffer.toString())
        buffer.setLength(0)
        return cleaned.takeIf { it.isNotEmpty() }
    }

    /**
     * Discards all buffered characters immediately (used on FastBrain urgent interrupt).
     */
    @Synchronized
    fun clear() {
        buffer.setLength(0)
    }

    private fun extractCompleteSentences(): List<String> {
        val sentences = mutableListOf<String>()
        var sentenceStart = 0
        var i = 0
        val length = buffer.length

        while (i < length) {
            val ch = buffer[i]
            val isBoundary = when (ch) {
                '!', '?', '\n' -> true
                '.' -> isTruePeriodBoundary(i, length)
                else -> false
            }

            if (isBoundary) {
                val endIndex = if (ch == '\n') i else i + 1
                val rawSentence = buffer.substring(sentenceStart, endIndex)
                val cleaned = sanitizeForSpeech(rawSentence)
                if (cleaned.isNotEmpty()) {
                    sentences.add(cleaned)
                }
                sentenceStart = i + 1
            }
            i++
        }

        if (sentenceStart > 0) {
            buffer.delete(0, sentenceStart)
        }
        return sentences
    }

    /**
     * Distinguishes a real sentence-ending period from decimal/patch numbers (e.g., "14.23", "3.8").
     * If a period immediately follows a digit at the exact tail of the current buffer, we defer
     * splitting by one chunk so "14." + "23" stays intact, whereas "cap 8." + " Roll" splits.
     */
    private fun isTruePeriodBoundary(index: Int, length: Int): Boolean {
        val prevIsDigit = index > 0 && buffer[index - 1].isDigit()
        if (!prevIsDigit) return true

        // Wait for the next character if the period is currently the final buffered char after a digit
        if (index + 1 >= length) return false

        val nextChar = buffer[index + 1]
        return !nextChar.isDigit()
    }

    companion object {
        private val MARKDOWN_SYMBOLS_REGEX = Regex("""[*_`#~]+""")
        private val LEADING_BULLET_REGEX = Regex("""^\s*[-•+]+\s+""")
        private val MULTI_WHITESPACE_REGEX = Regex("""\s+""")

        fun sanitizeForSpeech(raw: String): String {
            val withoutMarkdown = MARKDOWN_SYMBOLS_REGEX.replace(raw, "")
            val withoutBullet = LEADING_BULLET_REGEX.replace(withoutMarkdown, "")
            return MULTI_WHITESPACE_REGEX.replace(withoutBullet, " ").trim()
        }
    }
}
