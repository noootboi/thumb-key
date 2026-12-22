package com.dessalines.thumbkey.prediction

import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow

enum class PredictionMode {
    // Word list, spelling matches and the word pairs learned from your typing
    LIGHT,

    // Adds the small on-device next-word model
    AI,
}

enum class SuggestionKind {
    // A longer form of a word that was just corrected, like "quickly" after "quick"
    ENDING,

    // The letters as typed, to keep them instead of a correction
    TYPED,
    WORD,
    SHORTCUT,
}

data class Suggestion(
    val text: String,
    val kind: SuggestionKind,
    // The word a space would put in place of the typed one
    val autoCorrect: Boolean = false,
)

/**
 * Ranks completions, corrections and next words. Plain Kotlin: the keyboard feeds it the text
 * before the cursor and shows what it returns.
 *
 * The typo search and the scoring context are worked out once per text and reused, so the bar
 * and the space that follows always agree, and a space costs no second search.
 */
class PredictionEngine(
    private val dict: WordDictionary,
    override val personal: PersonalDictionary,
    // Words typed without their apostrophe, like "dont"
    private val apostrophes: Map<String, String>,
    // US spellings and their Australian ones
    private val usToAu: Map<String, String>,
) : PredictionCore {
    override var mode = PredictionMode.LIGHT

    // Loaded only while AI mode is on
    var neural: NeuralPredictor? = null

    override val hasModel: Boolean get() = neural != null

    override fun parseModel(bytes: ByteArray): Any? = runCatching { NeuralPredictor.load(bytes.inputStream()) }.getOrNull()

    override fun setModel(model: Any?) {
        neural = model as? NeuralPredictor
    }

    override var australian = true

    // What one text worked out to, kept until the text, the learned words or the settings change
    private class Memo(
        val ctx: TextContext,
        val version: Long,
        val mode: PredictionMode,
        val australian: Boolean,
        val neural: NeuralPredictor?,
    ) {
        // The key word pairs are learned under, and the words that followed it
        var prev: String? = null
        var pairs: Map<String, Int>? = null

        // The model's log probabilities for the next word, in AI mode
        var logProbs: FloatArray? = null
        var near: List<Pair<String, Float>>? = null
        var correctionDone = false
        var correction: String? = null
    }

    private var memo: Memo? = null

    private fun memoFor(ctx: TextContext): Memo {
        val m = memo
        if (m != null &&
            m.version == personal.version &&
            m.mode == mode &&
            m.australian == australian &&
            m.neural === neural &&
            m.ctx == ctx
        ) {
            return m
        }
        val fresh = Memo(ctx, personal.version, mode, australian, neural)
        fresh.prev = previousKey(ctx)
        fresh.pairs = fresh.prev?.let { personal.pairsAfter(it) }
        val nn = neural
        if (mode == PredictionMode.AI && nn != null) fresh.logProbs = nn.logProbs(modelContext(ctx))
        memo = fresh
        return fresh
    }

    fun isKnown(word: String): Boolean {
        if (dict.indexOf(word) >= 0) return true
        val lower = word.lowercase()
        return personal.countOfKey(lower) >= KNOWN_COUNT ||
            personal.isKept(lower) ||
            (!australian && lower in usToAu)
    }

    /** The text shortcut for the end of `ctx`, and how many characters before the cursor it replaces. */
    override fun shortcutAt(ctx: TextContext): Pair<String, Int>? {
        if (ctx.token.isNotEmpty()) shortcutFor(ctx.token)?.let { return it to ctx.token.length }
        if (ctx.usable && ctx.typed.isNotEmpty() && ctx.typed != ctx.token) {
            shortcutFor(ctx.typed)?.let { return it to ctx.typed.length }
        }
        return null
    }

    /** Suggestions for the bar, the best first. */
    override fun suggest(
        ctx: TextContext,
        max: Int,
    ): List<Suggestion> {
        val shortcut = shortcutAt(ctx)?.first
        if (!ctx.usable) return if (shortcut != null) listOf(Suggestion(shortcut, SuggestionKind.SHORTCUT, true)) else emptyList()
        if (ctx.typed.isEmpty()) return nextWords(ctx, max)

        val m = memoFor(ctx)
        val typed = ctx.typed
        val scores = HashMap<String, Pair<String, Float>>()

        fun offer(
            word: String,
            score: Float,
        ) {
            val key = word.lowercase()
            val old = scores[key]
            if (old == null || old.second < score) scores[key] = word to score
        }

        val completions = dict.completions(typed, 12)
        completions.forEach { i ->
            val w = dict.word(i)
            var s = score(m, w, w.lowercase(), i)
            if (w.length == typed.length) s += EXACT_BONUS else s -= 0.12f * (w.length - typed.length)
            offer(w, s)
        }
        personal.completions(typed, 6).forEach { e ->
            if (e.count < KNOWN_COUNT && !e.word.equals(typed, true)) return@forEach
            val i = dict.indexOf(e.word)
            var s = score(m, e.word, e.word.lowercase(), i)
            if (e.word.length == typed.length) s += EXACT_BONUS else s -= 0.12f * (e.word.length - typed.length)
            offer(e.word, s)
        }
        // A known word with enough completions needs no typo search
        if (typed.length >= 2 && !(isKnown(typed) && completions.size >= max)) {
            nearScores(m).forEach { (w, s) -> offer(w, s) }
        }
        val correction = correctionFor(ctx)

        val ranked =
            ranked(scores)
                .map { applyCase(typed, it.first) }
                .distinct()
                .toMutableList()
        val out = ArrayList<Suggestion>(max)
        if (shortcut != null) out.add(Suggestion(shortcut, SuggestionKind.SHORTCUT, autoCorrect = true))
        if (correction != null && shortcut == null) {
            ranked.remove(correction)
            out.add(Suggestion(correction, SuggestionKind.WORD, autoCorrect = true))
            out.add(Suggestion(typed, SuggestionKind.TYPED))
            ranked.remove(typed)
        } else if (!isKnown(typed) && ranked.firstOrNull() != typed) {
            // An unknown word: show it, so a tap keeps and learns it
            ranked.remove(typed)
            out.add(Suggestion(typed, SuggestionKind.TYPED))
        }
        for (w in ranked) {
            if (out.size >= max) break
            if (out.none { it.text == w }) out.add(Suggestion(w, SuggestionKind.WORD))
        }
        return out.take(max)
    }

    /**
     * What a space or punctuation mark would put in place of the typed word, or null to keep it:
     * a text shortcut, a missing apostrophe, an Australian spelling, a capital I or a typo fix.
     */
    override fun correctionFor(ctx: TextContext): String? {
        if (!ctx.usable || ctx.typed.isEmpty()) return null
        val m = memoFor(ctx)
        if (!m.correctionDone) {
            m.correction = computeCorrection(m)
            m.correctionDone = true
        }
        return m.correction
    }

    private fun computeCorrection(m: Memo): String? {
        val ctx = m.ctx
        val typed = ctx.typed
        shortcutFor(typed)?.let { return it }
        val lower = typed.lowercase()
        // Undone corrections stay undone
        if (personal.isKept(lower)) return null
        if (typed == "i") return "I"
        if (typed.length < 2) return null
        CONTRACTIONS[lower]?.let { return applyCase(typed, it) }
        if (australian) {
            usToAu[lower]?.let { return applyCase(typed, it) }
        } else if (lower in usToAu) {
            return null
        }
        if (personal.countOfKey(lower) >= KNOWN_COUNT) return null
        val di = dict.indexOf(typed)
        if (di >= 0) {
            // "i'm" and "i'll" take their capital I
            val canonical = dict.word(di)
            if (canonical != typed && canonical.startsWith("I'") && !isAllCaps(typed)) return canonical
            return if (mode == PredictionMode.AI) confusionFix(m) else null
        }
        apostrophes[lower]?.let { return applyCase(typed, it) }
        // A plural possessive like "students'" is right when the word before the mark is
        if (typed.endsWith('\'') && isKnown(typed.dropLast(1))) return null
        // Names in the middle of a sentence, and words like "iPhone", stay as typed
        if (typed[0].isUpperCase() && !ctx.sentenceStart && !isAllCaps(typed)) return null
        if (typed.length > 1 && typed.substring(1).any { it.isUpperCase() } && !isAllCaps(typed)) return null

        val ranked = nearScores(m).sortedByDescending { it.second }
        val split = spaceFix(ctx)
        val best = ranked.firstOrNull()
        // An I typed in place of a space, unless a closer typo fix scores higher
        if (split != null && (best == null || split.second >= best.second)) return split.first
        if (best == null) return null
        val bestIndex = dict.indexOf(best.first)
        val common = (bestIndex >= 0 && dict.zipf(bestIndex) >= MIN_CORRECTION_ZIPF) || personal.count(best.first) >= KNOWN_COUNT
        if (!common) return null
        val second = ranked.getOrNull(1)
        if (second != null && best.second - second.second < MIN_MARGIN) return null
        return applyCase(typed, best.first)
    }

    /**
     * The I key sits right above the space bar, so a missed space often comes out as an I:
     * "helloiworld" for "hello world", or "helloi" for "hello". Returns the words with the I
     * taken out and its score, when both sides are common words and the whole isn't a word.
     */
    fun spaceFix(ctx: TextContext): Pair<String, Float>? {
        val typed = ctx.typed
        if (typed.length < 3 || typed.contains('\'') || isKnown(typed)) return null
        var best: Pair<String, Float>? = null
        for (k in 1 until typed.length) {
            if (typed[k] != 'i' && typed[k] != 'I') continue
            val left = typed.substring(0, k)
            val right = typed.substring(k + 1)
            val leftScore = splitScore(ctx, left) ?: continue
            val text: String
            val s: Float
            if (right.isEmpty()) {
                if (left.length < 2) continue
                text = applyCase(typed, canonical(left) ?: left.lowercase())
                s = leftScore
            } else {
                val rightScore = splitScore(ctx, right) ?: continue
                val rightWord =
                    when {
                        isAllCaps(typed) -> right.uppercase()
                        else -> canonical(right) ?: right.lowercase()
                    }
                text = applyCase(typed, canonical(left) ?: left.lowercase()) + " " + rightWord
                s = minOf(leftScore, rightScore)
            }
            if (best == null || s > best.second) best = text to s
        }
        return best?.let { it.first to it.second - DISTANCE_PENALTY }
    }

    // How likely a piece of a split word is, or null if it isn't a common enough word
    private fun splitScore(
        ctx: TextContext,
        part: String,
    ): Float? {
        val lower = part.lowercase()
        if (part.length < 2 && lower != "a" && lower != "i") return null
        val i = dict.indexOf(part)
        val z =
            when {
                i >= 0 -> dict.zipf(i)
                personal.count(part) >= KNOWN_COUNT -> MIN_SPLIT_ZIPF
                else -> return null
            }
        if (z < MIN_SPLIT_ZIPF) return null
        return score(memoFor(ctx), part, lower, i)
    }

    /**
     * Longer words that start with a word just corrected, like "quickly" and "quicker" after
     * "quick", the likeliest first. `ctx` is the text before the corrected word.
     */
    override fun endingsFor(
        ctx: TextContext,
        word: String,
        max: Int,
    ): List<Suggestion> {
        if (word.length < 2 || word.contains(' ')) return emptyList()
        val m = memoFor(ctx)
        val scores = HashMap<String, Pair<String, Float>>()
        dict.completions(word, 16).forEach { i ->
            val w = dict.word(i)
            if (w.length > word.length && w.length <= word.length + MAX_ENDING) {
                val key = w.lowercase()
                scores[key] = w to score(m, w, key, i)
            }
        }
        personal.completions(word, 6).forEach { e ->
            if (e.count < KNOWN_COUNT || e.word.length <= word.length || e.word.length > word.length + MAX_ENDING) return@forEach
            val key = e.word.lowercase()
            val s = score(m, e.word, key, dict.indexOf(e.word))
            if ((scores[key]?.second ?: Float.NEGATIVE_INFINITY) < s) scores[key] = e.word to s
        }
        return ranked(scores)
            .take(max)
            .map { Suggestion(applyCase(word, it.first), SuggestionKind.ENDING) }
    }

    /** The dictionary's spelling of a word, like "Sydney" for "sydney", or null. */
    override fun canonical(word: String): String? {
        val i = dict.indexOf(word)
        return if (i >= 0) dict.word(i) else null
    }

    /** Forgets a learned word, as when it's held down in the bar. */
    override fun forget(word: String) = personal.forget(word)

    override fun isLearned(word: String): Boolean = personal.count(word) > 0 && dict.indexOf(word) < 0

    fun shortcutFor(typed: String): String? = personal.shortcuts[typed] ?: personal.shortcuts[typed.lowercase()]

    // Typo matches and their scores, searched once per text
    private fun nearScores(m: Memo): List<Pair<String, Float>> {
        m.near?.let { return it }
        val typed = m.ctx.typed
        val maxDistance = if (typed.length <= 4) 1 else 2
        val first = typed[0].lowercaseChar()
        val out = ArrayList<Pair<String, Float>>()
        for ((i, d) in dict.nearMatches(typed, maxDistance)) {
            if (d <= 0) continue
            val w = dict.word(i)
            var s = score(m, w, w.lowercase(), i) - DISTANCE_PENALTY * d
            if (w[0].lowercaseChar() != first) s -= FIRST_LETTER_PENALTY
            out.add(w to s)
        }
        m.near = out
        return out
    }

    // How likely `word` is here. `lower` is the word in lowercase.
    private fun score(
        m: Memo,
        word: String,
        lower: String,
        dictIndex: Int,
    ): Float {
        val z = if (dictIndex >= 0) dict.zipf(dictIndex) else UNLISTED_ZIPF
        var s = blendedZipf(z, personal.countOfKey(lower))
        val pairs = m.pairs?.get(lower) ?: 0
        if (pairs > 0) s += PAIR_BONUS + PAIR_WEIGHT * log10(1f + pairs)
        val lp = m.logProbs
        val nn = m.neural
        if (lp != null && nn != null) {
            val i = nn.indexOf(lower)
            if (i >= 0) {
                val lp10 = lp[i] / LN10
                s += (AI_WEIGHT * (lp10 - (z - 9f))).coerceIn(-1.5f, 2.5f)
            }
        }
        return s
    }

    // Mixes the general frequency with how often you type the word. Your own counts weigh more
    // the more you've typed, up to PERSONAL_SHARE, so your most used words come first.
    private fun blendedZipf(
        z: Float,
        count: Int,
    ): Float {
        val total = personal.total
        if (count <= 0 || total <= 0) return z + log10(1f - personalShare(total))
        val share = personalShare(total)
        val p = (1f - share) * 10f.pow(z - 9f) + share * count.toFloat() / total
        return log10(p) + 9f
    }

    private fun personalShare(total: Long): Float = (total.toFloat() / (total + PERSONAL_RAMP)).coerceAtMost(PERSONAL_SHARE)

    private fun nextWords(
        ctx: TextContext,
        max: Int,
    ): List<Suggestion> {
        val scores = HashMap<String, Pair<String, Float>>()
        val prev = previousKey(ctx)
        if (prev != null) {
            personal.following(prev, 8).forEach { (w, c) ->
                val s = 3f + PAIR_WEIGHT * log10(1f + c) + 0.3f * log10(1f + personal.count(w))
                scores[w.lowercase()] = w to s
            }
        }
        val nn = neural
        if (mode == PredictionMode.AI && nn != null) {
            nn.top(modelContext(ctx), 12).forEach { (w, lp) ->
                val key = w.lowercase()
                val i = dict.indexOf(w)
                val display = if (i >= 0) dict.word(i) else w
                var s = 3f + lp / LN10 + 0.6f * log10(1f + personal.count(w))
                scores[key]?.let { s += it.second - 3f }
                scores[key] = display to s
            }
        }
        return ranked(scores)
            .take(max)
            .map { (w, _) ->
                Suggestion(if (ctx.sentenceStart) w.replaceFirstChar { it.uppercaseChar() } else w, SuggestionKind.WORD)
            }
    }

    // Their, there and they're: in AI mode the model picks the one that fits the words before
    private fun confusionFix(m: Memo): String? {
        val ctx = m.ctx
        val nn = m.neural ?: return null
        val lp = m.logProbs ?: return null
        if (ctx.previous.isEmpty()) return null
        val lower = ctx.typed.lowercase()
        val set = CONFUSIONS.firstOrNull { lower in it } ?: return null
        val own = nn.indexOf(lower)
        if (own < 0) return null
        var best: String? = null
        var bestLp = lp[own] + ln(CONFUSION_RATIO)
        for (alt in set) {
            if (alt == lower) continue
            val i = nn.indexOf(alt)
            if (i >= 0 && lp[i] > bestLp) {
                best = alt
                bestLp = lp[i]
            }
        }
        return best?.let { applyCase(ctx.typed, it) }
    }

    // The words the model sees: an empty string stands for a sentence start
    private fun modelContext(ctx: TextContext): List<String> =
        if (ctx.previous.size < 3 && ctx.sentenceStart) {
            listOf("") + ctx.previous
        } else {
            ctx.previous
        }

    /** The key word pairs are learned under: the word before, or a sentence start. */
    override fun previousKey(ctx: TextContext): String? = ctx.previous.lastOrNull() ?: if (ctx.sentenceStart) SENTENCE_START else null

    companion object {
        // A word not in the word list counts as a real word after this many uses, or one tap
        const val KNOWN_COUNT = 3
        const val SENTENCE_START = PersonalDictionary.SENTENCE_START
        private const val UNLISTED_ZIPF = 2.5f
        private const val PERSONAL_SHARE = 0.6f
        private const val PERSONAL_RAMP = 200f
        private const val PAIR_BONUS = 0.5f
        private const val PAIR_WEIGHT = 1.5f
        private const val AI_WEIGHT = 0.6f
        private const val EXACT_BONUS = 1.0f
        private const val DISTANCE_PENALTY = 1.6f
        private const val FIRST_LETTER_PENALTY = 0.7f
        private const val MIN_CORRECTION_ZIPF = 2.8f
        private const val MIN_MARGIN = 0.2f
        private const val MIN_SPLIT_ZIPF = 3.0f
        private const val MAX_ENDING = 5
        private const val CONFUSION_RATIO = 30f
        private val LN10 = ln(10f)

        // Contractions typed without the apostrophe that are also words, which Gboard fixes too
        private val CONTRACTIONS =
            mapOf(
                "cant" to "can't",
                "wont" to "won't",
                "whats" to "what's",
                "shes" to "she's",
                "hes" to "he's",
            )

        private val CONFUSIONS =
            listOf(
                setOf("their", "there", "they're"),
                setOf("your", "you're"),
                setOf("its", "it's"),
                setOf("then", "than"),
                setOf("were", "where", "we're"),
                setOf("whose", "who's"),
                setOf("lose", "loose"),
                setOf("weather", "whether"),
                setOf("quite", "quiet"),
                setOf("accept", "except"),
                setOf("affect", "effect"),
            )

        // The words by score, highest first, then alphabetically, so equal scores always come
        // out in the same order
        private fun ranked(scores: Map<String, Pair<String, Float>>): List<Pair<String, Float>> =
            scores.entries
                .sortedWith(compareByDescending<Map.Entry<String, Pair<String, Float>>> { it.value.second }.thenBy { it.key })
                .map { it.value }

        private fun isAllCaps(s: String) = s.length > 1 && s.all { !it.isLetter() || it.isUpperCase() }

        /** Writes `word` in the case of `typed`: "Teh" becomes "The", "TEH" becomes "THE". */
        fun applyCase(
            typed: String,
            word: String,
        ): String =
            when {
                isAllCaps(typed) -> word.uppercase()
                typed.isNotEmpty() && typed[0].isUpperCase() -> word.replaceFirstChar { it.uppercaseChar() }
                else -> word
            }

        /** Reads lines of `from<TAB>to`, skipping lines that start with #. */
        fun readPairs(text: String): Map<String, String> {
            val m = HashMap<String, String>()
            text.lineSequence().forEach { line ->
                if (line.isEmpty() || line[0] == '#') return@forEach
                val tab = line.indexOf('\t')
                if (tab > 0) m[line.substring(0, tab)] = line.substring(tab + 1)
            }
            return m
        }
    }
}
