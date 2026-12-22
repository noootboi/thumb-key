package com.dessalines.thumbkey.prediction

/**
 * The prediction engine written in Rust (rust/predict), behind JNI. It gives the same answers as
 * the Kotlin PredictionEngine, faster and without making garbage on each key press. The learned
 * words stay in the Kotlin PersonalDictionary, which is saved; the Rust side keeps a copy that
 * follows every change through the same lines that go to the journal.
 *
 * Used when the app's native library loads; otherwise the Kotlin engine stands in.
 */
class RustEngine private constructor(
    private val handle: Long,
    override val personal: PersonalDictionary,
) : PredictionCore {
    override var mode = PredictionMode.LIGHT
        set(v) {
            field = v
            nativeConfigure(handle, v == PredictionMode.AI, australian)
        }

    override var australian = true
        set(v) {
            field = v
            nativeConfigure(handle, mode == PredictionMode.AI, v)
        }

    private var modelSet = false

    /** Called once, on the main thread, if the Rust side panics or loses the learned words. */
    var onBroken: (() -> Unit)? = null
    private var broken = false

    private fun fail() {
        if (broken) return
        broken = true
        onBroken?.invoke()
    }

    override val hasModel: Boolean get() = modelSet

    // A handle to a model read on a background thread, or null
    override fun parseModel(bytes: ByteArray): Any? = nativeParseModel(bytes).takeIf { it != 0L }

    override fun setModel(model: Any?) {
        nativeSetModel(handle, (model as? Long) ?: 0L)
        modelSet = model != null
    }

    /** Replaces the Rust copy of the learned words with `text`, in the saved format. */
    fun loadPersonal(text: String): Int = nativeLoadPersonal(handle, text).also { if (it < 0) fail() }

    /**
     * Applies one change line, as PersonalDictionary reports them. A line the Rust copy doesn't
     * take means the copies differ, so it takes the whole dictionary again.
     */
    fun applyChange(line: String) {
        if (!nativeApplyChange(handle, line)) loadPersonal(personal.serialize())
    }

    override fun suggest(
        ctx: TextContext,
        max: Int,
    ): List<Suggestion> {
        val list = decode(nativeSuggest(handle, encode(ctx), max))
        // Asked on each fill of the bar, so a panic in any call is noticed by the next key press
        if (nativeBroken()) fail()
        return list
    }

    override fun correctionFor(ctx: TextContext): String? = nativeCorrection(handle, encode(ctx))

    override fun shortcutAt(ctx: TextContext): Pair<String, Int>? =
        nativeShortcutAt(handle, encode(ctx))?.let {
            val sep = it.indexOf(FIELD)
            it.substring(sep + 1) to it.substring(0, sep).toInt()
        }

    override fun endingsFor(
        ctx: TextContext,
        word: String,
        max: Int,
    ): List<Suggestion> = decode(nativeEndings(handle, encode(ctx), word, max))

    override fun previousKey(ctx: TextContext): String? =
        ctx.previous.lastOrNull() ?: if (ctx.sentenceStart) PersonalDictionary.SENTENCE_START else null

    override fun canonical(word: String): String? = nativeCanonical(handle, word)

    override fun isLearned(word: String): Boolean = nativeIsLearned(handle, word)

    // The change line it makes reaches the Rust copy too
    override fun forget(word: String) = personal.forget(word)

    companion object {
        private const val ITEM = '\u001e'
        private const val FIELD = '\u001f'

        private val loaded: Boolean by lazy {
            try {
                System.loadLibrary("thumbkey_predict")
                true
            } catch (_: Throwable) {
                false
            }
        }

        /** Whether the native library is there and loads. */
        val available: Boolean get() = loaded

        /** A Rust engine with the word lists and a copy of `personal`, or null if it can't be made. */
        fun create(
            words: ByteArray,
            apostrophes: ByteArray,
            usToAu: ByteArray,
            personal: PersonalDictionary,
        ): RustEngine? {
            if (!loaded) return null
            val h = nativeCreate(words, apostrophes, usToAu)
            if (h == 0L) return null
            // The handle is kept for the life of the process, like the Kotlin engine
            val e = RustEngine(h, personal)
            return if (e.loadPersonal(personal.serialize()) >= 0 && !nativeBroken()) e else null
        }

        private fun encode(ctx: TextContext): String =
            buildString {
                ctx.previous.forEachIndexed { i, w ->
                    if (i > 0) append(ITEM)
                    append(w)
                }
                append(FIELD).append(ctx.typed)
                append(FIELD).append(if (ctx.sentenceStart) '1' else '0')
                append(FIELD).append(if (ctx.usable) '1' else '0')
                append(FIELD).append(ctx.token)
                append(FIELD).append(if (ctx.curly) '1' else '0')
            }

        private fun decode(s: String?): List<Suggestion> {
            if (s.isNullOrEmpty()) return emptyList()
            return s.split(ITEM).mapNotNull { item ->
                val f = item.split(FIELD, limit = 3)
                if (f.size < 3) return@mapNotNull null
                val kind =
                    when (f[0]) {
                        "E" -> SuggestionKind.ENDING
                        "T" -> SuggestionKind.TYPED
                        "S" -> SuggestionKind.SHORTCUT
                        else -> SuggestionKind.WORD
                    }
                Suggestion(f[2], kind, f[1] == "1")
            }
        }

        @JvmStatic private external fun nativeCreate(
            words: ByteArray,
            apostrophes: ByteArray,
            usToAu: ByteArray,
        ): Long

        @JvmStatic private external fun nativeConfigure(
            handle: Long,
            ai: Boolean,
            australian: Boolean,
        )

        @JvmStatic private external fun nativeParseModel(bytes: ByteArray): Long

        @JvmStatic private external fun nativeSetModel(
            handle: Long,
            model: Long,
        )

        @JvmStatic private external fun nativeLoadPersonal(
            handle: Long,
            text: String,
        ): Int

        @JvmStatic private external fun nativeApplyChange(
            handle: Long,
            line: String,
        ): Boolean

        @JvmStatic private external fun nativeSuggest(
            handle: Long,
            ctx: String,
            max: Int,
        ): String?

        @JvmStatic private external fun nativeCorrection(
            handle: Long,
            ctx: String,
        ): String?

        @JvmStatic private external fun nativeShortcutAt(
            handle: Long,
            ctx: String,
        ): String?

        @JvmStatic private external fun nativeEndings(
            handle: Long,
            ctx: String,
            word: String,
            max: Int,
        ): String?

        @JvmStatic private external fun nativeCanonical(
            handle: Long,
            word: String,
        ): String?

        @JvmStatic private external fun nativeBroken(): Boolean

        @JvmStatic private external fun nativeIsLearned(
            handle: Long,
            word: String,
        ): Boolean
    }
}
