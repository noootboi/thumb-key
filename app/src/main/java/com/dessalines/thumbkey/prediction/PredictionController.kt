package com.dessalines.thumbkey.prediction

import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.Log
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.dessalines.thumbkey.IMEService

/**
 * Connects the prediction engine to the keyboard: reads the text before the cursor, fills the
 * suggestion bar, corrects the word when a space or punctuation mark is typed, puts the typed
 * word back on the backspace right after, and learns the words typed.
 *
 * It does nothing while the keyboard is hidden. It reads the text before the cursor once per
 * cursor move, and a space typed right after reuses that read.
 */
class PredictionController(
    private val ime: IMEService,
) {
    // What the bar shows, the best first
    var suggestions by mutableStateOf<List<Suggestion>>(emptyList())
        private set

    // Whether this text field gets a suggestion bar
    var barVisible by mutableStateOf(false)
        private set

    // The suggestion row's size, from its own sliders in the suggestion settings
    var barHeightDp by mutableIntStateOf(PredictionSettings.DEFAULT_BAR_HEIGHT)
        private set

    // Its width, centred, left or right, and in the dual position
    var barWidthPercent by mutableIntStateOf(PredictionSettings.DEFAULT_BAR_WIDTH)
        private set
    var barWidthPercentDual by mutableIntStateOf(PredictionSettings.DEFAULT_BAR_WIDTH_DUAL)
        private set

    // How many suggestions the row shows, centred, left or right, and in the dual position,
    // and their text size (AUTO_FONT follows the height)
    var barCountNormal by mutableIntStateOf(PredictionSettings.DEFAULT_BAR_COUNT)
        private set
    var barCountDual by mutableIntStateOf(PredictionSettings.DEFAULT_BAR_COUNT_DUAL)
        private set

    // Enough suggestions for either position
    private val barCount get() = maxOf(barCountNormal, barCountDual)
    var barFontSp by mutableIntStateOf(PredictionSettings.AUTO_FONT)
        private set

    // The password manager's login chips, shown in place of words while there are any
    private var autofillState by mutableStateOf<List<View>>(emptyList())

    // A box where the password manager offers logins is a login box: a username it fills must
    // not be autocorrected or learned when a space follows
    private var loginBox = false

    var autofillViews: List<View>
        get() = autofillState
        set(value) {
            autofillState = value
            if (value.isNotEmpty()) {
                loginBox = true
                autocorrectHere = false
                learnHere = false
            }
        }

    private var active = false
    private var autocorrectHere = false
    private var learnHere = false

    // Words kept by undoing their correction, where nothing is learned
    private val keptThisSession = HashSet<String>()

    private class Correction(
        val original: String,
        val replacement: String,
        val separator: String,
        val previousKey: String?,
        val learned: Boolean,
        // Longer forms of the replacement, shown in the bar right after the correction
        val endings: List<Suggestion>,
    )

    private var lastCorrection: Correction? = null

    // The text before the cursor as last read, valid until the selection changes again. A space
    // typed right after reuses it, so it costs no second read from the app.
    private var cachedContext: TextContext? = null
    private var cachedAt = -1
    private var selectionVersion = 0

    private val handler = Handler(Looper.getMainLooper())
    private val refreshTask = Runnable { refresh() }

    fun onStartInputView(info: EditorInfo?) {
        val settings = PredictionSettings(ime)
        // Layouts that build characters as they're typed, like Hangul, keep their own composing text
        val composes = ime.currentKeyboardDefinition?.settings?.textProcessor != null
        active = settings.enabled && !composes && info != null && isTextField(info)
        autocorrectHere = active && !loginBox && settings.autocorrect && info != null && allowsAutocorrect(info)
        learnHere = active && !loginBox && settings.learning && info != null && !isPrivate(info)
        barVisible = active
        loadBarSettings(settings)
        // Which app and kind of box only reach the log when it's switched on over USB debugging
        // (adb shell setprop log.tag.ThumbkeyPredictions DEBUG), as the emulator test does
        if (info != null && Log.isLoggable(TAG, Log.DEBUG)) {
            Log.d(
                TAG,
                "Field in ${info.packageName}: inputType=0x${Integer.toHexString(info.inputType)} " +
                    "imeOptions=0x${Integer.toHexString(info.imeOptions)} active=$active " +
                    "autocorrect=$autocorrectHere learn=$learnHere",
            )
        }
        lastCorrection = null
        keptThisSession.clear()
        beforeUnsupported = false
        invalidateContext()
        suggestions = emptyList()
        if (active) PredictionStore.ensureLoaded(ime) { refresh() }
    }

    /** Reads the suggestion row's size settings again, as after they change in the settings. */
    fun loadBarSettings(settings: PredictionSettings = PredictionSettings(ime)) {
        barHeightDp = settings.barHeight
        barWidthPercent = settings.barWidth
        barWidthPercentDual = settings.barWidthDual
        barCountNormal = settings.barCount
        barCountDual = settings.barCountDual
        barFontSp = settings.barFont
    }

    fun onFinishInputView() {
        // Nothing runs while the keyboard is hidden, even if the app still reports cursor moves
        active = false
        handler.removeCallbacks(refreshTask)
        suggestions = emptyList()
        autofillViews = emptyList()
        loginBox = false
        lastCorrection = null
        invalidateContext()
        PredictionStore.flush()
    }

    fun onSelectionChanged(
        selStart: Int,
        selEnd: Int,
    ) {
        invalidateContext()
        if (!active || !ime.isInputViewShown) return
        if (selStart != selEnd) {
            // A selection: nothing to suggest, and a backspace deletes it rather than undoing
            lastCorrection = null
            handler.removeCallbacks(refreshTask)
            suggestions = emptyList()
            return
        }
        // Moves that come together, like a correction's delete and type, fill the bar once
        handler.removeCallbacks(refreshTask)
        handler.post(refreshTask)
    }

    /** Called when the keyboard changes the text itself, as with a backspace. */
    fun textEdited() {
        invalidateContext()
    }

    /** Called before any key action that changes the text other than typing and backspace. */
    fun invalidate() {
        lastCorrection = null
        invalidateContext()
    }

    private fun invalidateContext() {
        selectionVersion++
        cachedContext = null
    }

    // A layout that builds characters as they're typed, like Hangul, switched to in this field
    private fun composing() = ime.currentKeyboardDefinition?.settings?.textProcessor != null

    /** Fills the bar for the text before the cursor. */
    fun refresh() {
        handler.removeCallbacks(refreshTask)
        val e = PredictionStore.engine
        if (!active || e == null || ime.isInputRedirected || composing()) {
            suggestions = emptyList()
            return
        }
        val ic = ime.appConnectionOrNull()
        endingsAfterCorrection(ic)?.let {
            suggestions = it
            return
        }
        val ctx = currentContext(ic) ?: return
        val list = EngineTiming.bar { e.suggest(ctx, barCount) }
        suggestions = if (autocorrectHere && ctx.typed.lowercase() !in keptThisSession) list else list.map { it.copy(autoCorrect = false) }
    }

    /**
     * Called before the keyboard types `text`. A space or punctuation mark after a word may
     * correct or expand it first, and the word is learned. With `correct` false the word is only
     * learned, as when a message is sent.
     */
    fun beforeCommit(
        text: String,
        correct: Boolean = true,
    ) {
        if (!active || ime.isInputRedirected || text.isEmpty() || composing()) return
        val e = PredictionStore.engine ?: return
        if (text[0] !in SEPARATORS) {
            // A letter: the text read for the bar is out of date until the app reports the move
            lastCorrection = null
            invalidateContext()
            return
        }
        val ic = ime.appConnectionOrNull() ?: return
        val ctx = currentContext(ic) ?: return
        lastCorrection = null
        invalidateContext()
        val shortcut = if (correct && !loginBox) EngineTiming.space { e.shortcutAt(ctx) } else null
        if (shortcut == null && (ctx.typed.isEmpty() || !ctx.usable)) return
        // In the middle of a word, a space splits it: nothing is corrected or learned
        if (ctx.typed.isNotEmpty() && ic.getTextAfterCursor(1, 0)?.firstOrNull()?.isLetter() == true) return

        var fix =
            when {
                shortcut != null -> shortcut.first
                correct && autocorrectHere && ctx.typed.lowercase() !in keptThisSession -> EngineTiming.space { e.correctionFor(ctx) }
                else -> null
            }
        val replaced = shortcut?.second ?: ctx.typed.length
        if (fix != null && ctx.curly && shortcut == null) fix = fix.replace('\'', '\u2019')
        var learned = false
        val raw = ctx.token.takeLast(replaced)
        // The text must still end with what's replaced, in case it changed since it was read
        if (fix != null && fix != raw && !endsWith(ic, raw)) {
            invalidateContext()
            val again = currentContext(ic)
            if (again == null || again.token.takeLast(replaced) != raw) {
                if (ctx.usable) learn(e, ctx, ctx.typed)
                return
            }
        }
        if (fix != null && fix != raw) {
            ic.beginBatchEdit()
            ic.deleteSurroundingText(replaced, 0)
            ic.commitText(fix, 1)
            ic.endBatchEdit()
            val split = fix.contains(' ')
            when {
                // Shortcuts aren't learned as words
                shortcut != null -> {}

                // Two words where an I stood for a space: each is learned, and a backspace
                // puts the typed text back without unlearning them
                split -> {
                    learnWords(e, ctx, fix)
                }

                else -> {
                    learned = learn(e, ctx, fix)
                }
            }
            val endings = if (shortcut == null && !split) EngineTiming.space { e.endingsFor(ctx, fix, barCount) } else emptyList()
            // A backspace puts back exactly what was typed, curly apostrophe and all
            lastCorrection = Correction(raw, fix, text, e.previousKey(ctx), learned, endings)
        } else if (ctx.usable) {
            learn(e, ctx, ctx.typed)
        }
    }

    /** Called before a backspace. Returns true if it put back a corrected word instead. */
    fun undoCorrection(): Boolean {
        val c = lastCorrection ?: return false
        lastCorrection = null
        if (!active || ime.isInputRedirected) return false
        val ic = ime.appConnectionOrNull() ?: return false
        val expected = c.replacement + c.separator
        val before = ic.getTextBeforeCursor(expected.length, 0)?.toString() ?: return false
        if (before != expected) return false
        // A selection is deleted by the backspace, not undone
        if (!ic.getSelectedText(0).isNullOrEmpty()) return false
        invalidateContext()
        ic.beginBatchEdit()
        ic.deleteSurroundingText(expected.length, 0)
        ic.commitText(c.original, 1)
        ic.endBatchEdit()
        val e = PredictionStore.engine
        if (e != null && c.learned) e.personal.unlearn(c.previousKey, c.replacement)
        // Keep the word as typed from now on: for good where learning is on, for this field otherwise
        val kept = c.original.replace('\u2019', '\'')
        if (e != null && learnHere && !kept.contains(' ')) {
            e.personal.keep(kept)
        } else {
            keptThisSession.add(kept.lowercase())
        }
        return true
    }

    /** Puts a tapped suggestion in place of the word being typed, followed by a space. */
    fun pick(s: Suggestion) {
        if (!active || ime.isInputRedirected || composing()) return
        val e = PredictionStore.engine ?: return
        val ic = ime.appConnectionOrNull() ?: return
        if (s.kind == SuggestionKind.ENDING) {
            pickEnding(e, ic, s)
            return
        }
        val ctx = currentContext(ic) ?: return
        lastCorrection = null
        invalidateContext()
        val replaced = if (s.kind == SuggestionKind.SHORTCUT) e.shortcutAt(ctx)?.second ?: ctx.typed.length else ctx.typed.length
        if (replaced > 0 && !endsWith(ic, ctx.token.takeLast(replaced))) {
            // The text changed since it was read: read it again and try once more
            invalidateContext()
            val again = currentContext(ic) ?: return
            if (again.token.takeLast(replaced) != ctx.token.takeLast(replaced)) return
        }
        // The rest of the word when the cursor is inside it, and whether a space already follows
        val after = ic.getTextAfterCursor(MAX_WORD_LENGTH, 0)?.toString() ?: ""
        var wordAfter = 0
        while (wordAfter < after.length &&
            (after[wordAfter].isLetter() || after[wordAfter] == '\'' || after[wordAfter] == '\u2019')
        ) {
            wordAfter++
        }
        val next = after.getOrNull(wordAfter)
        val space = if (next == null || !(next.isWhitespace() || next in CLOSING)) " " else ""
        ic.beginBatchEdit()
        if (replaced > 0 || wordAfter > 0) ic.deleteSurroundingText(replaced, wordAfter)
        ic.commitText(s.text + space, 1)
        ic.endBatchEdit()
        when (s.kind) {
            SuggestionKind.SHORTCUT -> {}

            // Tapping the word as typed keeps it, so it's learned straight away
            SuggestionKind.TYPED -> {
                if (learnHere) {
                    learn(e, ctx, s.text, PredictionEngine.KNOWN_COUNT)
                } else {
                    keptThisSession.add(s.text.lowercase())
                }
            }

            SuggestionKind.WORD -> {
                learnWords(e, ctx, s.text)
            }

            SuggestionKind.ENDING -> {}
        }
    }

    // The longer forms of a word just corrected, while the cursor is still right after it
    private fun endingsAfterCorrection(ic: InputConnection?): List<Suggestion>? {
        val c = lastCorrection ?: return null
        if (c.endings.isEmpty() || ic == null) return null
        val expected = c.replacement + c.separator
        val before = ic.getTextBeforeCursor(expected.length, 0)?.toString() ?: return null
        return if (before == expected) c.endings else null
    }

    // Puts a longer form in place of the word just corrected, keeping the space or mark after it
    private fun pickEnding(
        e: PredictionCore,
        ic: InputConnection,
        s: Suggestion,
    ) {
        val c = lastCorrection ?: return
        lastCorrection = null
        invalidateContext()
        val expected = c.replacement + c.separator
        val before = ic.getTextBeforeCursor(expected.length, 0)?.toString()
        if (before != expected) {
            refresh()
            return
        }
        ic.beginBatchEdit()
        ic.deleteSurroundingText(expected.length, 0)
        ic.commitText(s.text + c.separator, 1)
        ic.endBatchEdit()
        if (c.learned) e.personal.unlearn(c.previousKey, c.replacement)
        if (learnHere && s.text.length <= MAX_WORD_LENGTH) {
            e.personal.learn(c.previousKey, e.canonical(s.text) ?: s.text)
        }
    }

    // Counts each word of a suggestion that may hold two, the second after the first
    private fun learnWords(
        e: PredictionCore,
        ctx: TextContext,
        text: String,
    ) {
        val words = text.split(' ').filter { it.isNotEmpty() }
        if (words.size <= 1) {
            learn(e, ctx, text)
            return
        }
        learn(e, ctx, words[0])
        for (i in 1 until words.size) {
            learn(e, TextContext(listOf(words[i - 1]), words[i], false), words[i])
        }
    }

    /** Whether holding a suggestion can forget it: only words learned from typing. */
    fun canForget(s: Suggestion): Boolean = s.kind == SuggestionKind.WORD && PredictionStore.engine?.isLearned(s.text) == true

    fun forget(s: Suggestion) {
        PredictionStore.engine?.forget(s.text)
        refresh()
    }

    // Counts a word. Returns whether it was counted.
    private fun learn(
        e: PredictionCore,
        ctx: TextContext,
        word: String,
        times: Int = 1,
    ): Boolean {
        if (!learnHere || word.length > MAX_WORD_LENGTH || word.any { it.isDigit() }) return false
        // The dictionary's spelling; or the one learned before; or, for a new word a sentence
        // start capitalised, lowercase, until it's typed with a capital in the middle of one
        val display =
            e.canonical(word)
                ?: if (ctx.sentenceStart) e.personal.entry(word)?.word ?: word.lowercase() else word
        e.personal.learn(e.previousKey(ctx), display, times)
        return true
    }

    // Whether the text right before the cursor is `tail`
    private fun endsWith(
        ic: InputConnection,
        tail: String,
    ): Boolean {
        if (tail.isEmpty()) return true
        // Apps that don't answer for the text before the cursor give it through the whole text
        val before =
            (if (beforeUnsupported) null else ic.getTextBeforeCursor(tail.length, 0))
                ?: textBeforeFromExtracted(ic)
                ?: return false
        return before.endsWith(tail)
    }

    // The text before the cursor, from the cache while the selection hasn't moved since
    private fun currentContext(ic: InputConnection?): TextContext? {
        cachedContext?.let { if (cachedAt == selectionVersion) return it }
        val ctx = readContext(ic) ?: return null
        cachedContext = ctx
        cachedAt = selectionVersion
        return ctx
    }

    // Apps that don't answer for the text before the cursor, so the whole text isn't asked for
    // on every key
    private var beforeUnsupported = false

    private fun readContext(ic: InputConnection?): TextContext? {
        if (ic == null) return null
        val before =
            (if (beforeUnsupported) null else ic.getTextBeforeCursor(CONTEXT_CHARS, 0))
                ?: textBeforeFromExtracted(ic)?.also { beforeUnsupported = true }
                ?: return null
        return TextContext.parse(before, before.length < CONTEXT_CHARS)
    }

    // Some apps' text boxes don't answer for the text before the cursor, but do give the text
    private fun textBeforeFromExtracted(ic: InputConnection): CharSequence? {
        val request = ExtractedTextRequest().apply { hintMaxChars = CONTEXT_CHARS * 4 }
        val extracted = ic.getExtractedText(request, 0) ?: return null
        val text = extracted.text ?: return null
        val end = extracted.selectionStart - extracted.startOffset
        if (end < 0 || end > text.length) return null
        return text.subSequence(maxOf(0, end - CONTEXT_CHARS), end)
    }

    companion object {
        private const val TAG = "ThumbkeyPredictions"
        private const val CONTEXT_CHARS = 80
        private const val MAX_WORD_LENGTH = 40
        private const val SEPARATORS = " .,!?;:)\"\n"

        // Marks after which a picked word needs no space of its own
        private const val CLOSING = ".,!?;:)\"'"

        private fun variation(info: EditorInfo) = info.inputType and InputType.TYPE_MASK_VARIATION

        // Plain text fields; not numbers, phones, dates or raw terminals. Like Gboard, this doesn't
        // go by the "no suggestions" flag, which some apps set on their message and
        // comment boxes
        private fun isTextField(info: EditorInfo): Boolean {
            if (info.inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
            return variation(info) !in
                listOf(
                    InputType.TYPE_TEXT_VARIATION_PASSWORD,
                    InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
                    InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                    InputType.TYPE_TEXT_VARIATION_URI,
                    InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                    InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
                    InputType.TYPE_TEXT_VARIATION_FILTER,
                )
        }

        // Names keep their spelling
        private fun allowsAutocorrect(info: EditorInfo): Boolean = variation(info) != InputType.TYPE_TEXT_VARIATION_PERSON_NAME

        // Password boxes and incognito tabs, or any app that asks for no personalised learning
        private fun isPrivate(info: EditorInfo): Boolean =
            info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0 ||
                variation(info) in
                listOf(
                    InputType.TYPE_TEXT_VARIATION_PASSWORD,
                    InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
                    InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                )
    }
}
