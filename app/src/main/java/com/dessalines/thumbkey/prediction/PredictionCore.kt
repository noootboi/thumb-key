package com.dessalines.thumbkey.prediction

/**
 * What the keyboard asks of the prediction engine on each key press. Only plain values cross it:
 * strings, numbers, lists and small data classes, so another implementation, such as one written
 * in Rust behind JNI, can stand in for the Kotlin one. See docs/RUST_MIGRATION.md.
 */
interface PredictionCore {
    var mode: PredictionMode
    var australian: Boolean

    /** The learned words, pairs and shortcuts, kept in Kotlin for now. */
    val personal: PersonalDictionary

    /** Whether the AI mode's model is loaded. */
    val hasModel: Boolean

    /** Reads the AI model from its file, on a background thread; null if it can't be read. */
    fun parseModel(bytes: ByteArray): Any?

    /** Uses a model from parseModel, or none with null. On the main thread. */
    fun setModel(model: Any?)

    /** Suggestions for the bar, the best first. */
    fun suggest(
        ctx: TextContext,
        max: Int = 3,
    ): List<Suggestion>

    /** What a space would put in place of the typed word, or null to keep it. */
    fun correctionFor(ctx: TextContext): String?

    /** A text shortcut for the end of `ctx`, and how many characters before the cursor it replaces. */
    fun shortcutAt(ctx: TextContext): Pair<String, Int>?

    /** Longer words that start with a word just corrected. */
    fun endingsFor(
        ctx: TextContext,
        word: String,
        max: Int = 3,
    ): List<Suggestion>

    /** The key word pairs are learned under: the word before, or a sentence start. */
    fun previousKey(ctx: TextContext): String?

    /** The word list's spelling of a word, like "Sydney" for "sydney", or null. */
    fun canonical(word: String): String?

    /** Whether a word was learned from typing rather than being in the word list. */
    fun isLearned(word: String): Boolean

    /** Forgets a learned word. */
    fun forget(word: String)
}
