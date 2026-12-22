package com.dessalines.thumbkey.prediction

/**
 * What's before the cursor, as the predictions need it: the word being typed, and up to three
 * words before it in the same sentence. Curly apostrophes read as straight ones.
 */
data class TextContext(
    // Words before the one being typed, oldest first, in the same sentence
    val previous: List<String>,
    // The letters typed so far of the current word, or empty right after a space
    val typed: String,
    // Whether a new sentence starts at the current word
    val sentenceStart: Boolean,
    // False inside something that isn't a word, like a number, address or code
    val usable: Boolean = true,
    // Everything typed since the last space, like "a1" or "addr", for text shortcuts
    val token: String = typed,
    // Whether the word was typed with a curly apostrophe, which a correction keeps
    val curly: Boolean = false,
) {
    companion object {
        // Words a full stop follows without ending the sentence
        private val ABBREVIATIONS = hashSetOf("mr", "mrs", "ms", "dr", "st", "vs", "etc", "jr", "sr", "prof", "approx", "no")

        private fun isApostrophe(c: Char) = c == '\'' || c == '\u2019'

        private fun isWordChar(c: Char) = c.isLetter() || isApostrophe(c)

        private fun straight(s: String) = if (s.indexOf('\u2019') >= 0) s.replace('\u2019', '\'') else s

        /**
         * `before` is the text before the cursor. `complete` says whether it reaches the start of
         * the text field, rather than being cut off. Reads it once, from the end, without regular
         * expressions, since it runs on every key press.
         */
        fun parse(
            before: CharSequence,
            complete: Boolean,
        ): TextContext {
            val s = before
            val n = s.length

            // Everything since the last space
            var t = n
            while (t > 0 && !s[t - 1].isWhitespace()) t--
            val token = s.subSequence(t, n).toString()

            // The word being typed: letters and apostrophes, starting with a letter
            var start = n
            while (start > 0 && isWordChar(s[start - 1])) start--
            while (start < n && isApostrophe(s[start])) start++
            val rawTyped = s.subSequence(start, n).toString()
            val typed = straight(rawTyped)
            val curly = rawTyped.indexOf('\u2019') >= 0

            val charBefore = if (start > 0) s[start - 1] else null
            if (charBefore != null && (charBefore.isLetterOrDigit() || charBefore in "_@#/\\&=+%$")) {
                // Typing after digits or inside an address: nothing to suggest
                return TextContext(emptyList(), typed, false, usable = false, token = token, curly = curly)
            }

            val previous = ArrayList<String>(3)
            var boundary = false
            var j = start
            while (j > 0 && previous.size < 3) {
                val c = s[j - 1]
                when {
                    c == '\n' -> {
                        boundary = true
                        break
                    }

                    c.isWhitespace() -> {
                        j--
                    }

                    c == '.' || c == '!' || c == '?' -> {
                        // A full stop after an abbreviation or a lowercase letter, as in "e.g.",
                        // doesn't end the sentence
                        if (c == '.' && isAbbreviation(s, j - 1)) {
                            j--
                        } else {
                            boundary = true
                            break
                        }
                    }

                    isWordChar(c) -> {
                        var k = j
                        while (k > 0 && isWordChar(s[k - 1])) k--
                        var w = k
                        while (w < j && isApostrophe(s[w])) w++
                        if (w < j) previous.add(0, straight(s.subSequence(w, j).toString()))
                        j = k
                    }

                    else -> {
                        j--
                    }
                }
            }
            val reachedStart = !boundary && previous.size < 3
            val sentenceStart = previous.isEmpty() && (boundary || (reachedStart && complete))
            return TextContext(previous, typed, sentenceStart, token = token, curly = curly)
        }

        // Whether the full stop at `dot` follows an abbreviation like "Mr" or a lone letter
        private fun isAbbreviation(
            s: CharSequence,
            dot: Int,
        ): Boolean {
            var k = dot
            while (k > 0 && s[k - 1].isLetter()) k--
            val len = dot - k
            if (len == 0) return false
            // "e.g." or "i.e.", but not the end of "so do I."
            if (len == 1) return s[k].isLowerCase()
            if (len > 6) return false
            return s.subSequence(k, dot).toString().lowercase() in ABBREVIATIONS
        }
    }
}
