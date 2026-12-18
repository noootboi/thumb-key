package com.dessalines.thumbkey.prediction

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
 * It does nothing while the keyboard is hidden.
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

    fun onStartInputView(info: EditorInfo?) {
        val settings = PredictionSettings(ime)
        // Layouts that build characters as they're typed, like Hangul, keep their own composing text
        val composes = ime.currentKeyboardDefinition?.settings?.textProcessor != null
        active = settings.enabled && !composes && info != null && isTextField(info)
        autocorrectHere = active && !loginBox && settings.autocorrect && info != null && allowsAutocorrect(info)
        learnHere = active && !loginBox && settings.learning && info != null && !isPrivate(info)
        barVisible = active
        barHeightDp = settings.barHeight
        barWidthPercent = settings.barWidth
        barWidthPercentDual = settings.barWidthDual
        barCountNormal = settings.barCount
        barCountDual = settings.barCountDual
        barFontSp = settings.barFont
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
        suggestions = emptyList()
        if (active) PredictionStore.ensureLoaded(ime) { refresh() }
    }

    fun onFinishInputView() {
        suggestions = emptyList()
        autofillViews = emptyList()
        loginBox = false
        lastCorrection = null
        PredictionStore.saveIfNeeded(ime)
    }

    fun onSelectionChanged(
        selStart: Int,
        selEnd: Int,
    ) {
        if (!active) return
        if (selStart != selEnd) {
            suggestions = emptyList()
            return
        }
        refresh()
    }

    /** Fills the bar for the text before the cursor. */
    fun refresh() {
        val e = PredictionStore.engine
        if (!active || e == null || ime.isInputRedirected) {
            suggestions = emptyList()
            return
        }
        val ic = ime.appConnectionOrNull()
        endingsAfterCorrection(ic)?.let {
            suggestions = it
            return
        }
        val ctx = readContext(ic) ?: return
        val list = e.suggest(ctx, barCount)
        suggestions = if (autocorrectHere && ctx.typed.lowercase() !in keptThisSession) list else list.map { it.copy(autoCorrect = false) }
    }

    /**
     * Called before the keyboard types `text`. A space or punctuation mark after a word may
     * correct or expand it first, and the word is learned.
     */
    fun beforeCommit(text: String) {
        if (!active || ime.isInputRedirected || text.isEmpty()) return
        val e = PredictionStore.engine ?: return
        val startsWithSeparator = text[0] in SEPARATORS
        if (!startsWithSeparator) {
            lastCorrection = null
            return
        }
        val ic = ime.appConnectionOrNull() ?: return
        val ctx = readContext(ic) ?: return
        lastCorrection = null
        if (ctx.typed.isEmpty() || !ctx.usable) return

        val shortcut = e.shortcutFor(ctx.typed)
        val fix =
            when {
                shortcut != null -> shortcut
                autocorrectHere && ctx.typed.lowercase() !in keptThisSession -> e.correctionFor(ctx)
                else -> null
            }
        var learned = false
        if (fix != null && fix != ctx.typed) {
            ic.beginBatchEdit()
            ic.deleteSurroundingText(ctx.typed.length, 0)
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
            val endings = if (shortcut == null && !split) e.endingsFor(ctx, fix, barCount) else emptyList()
            lastCorrection = Correction(ctx.typed, fix, text, e.previousKey(ctx), learned, endings)
        } else {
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
        ic.beginBatchEdit()
        ic.deleteSurroundingText(expected.length, 0)
        ic.commitText(c.original, 1)
        ic.endBatchEdit()
        val e = PredictionStore.engine
        if (e != null && c.learned) e.personal.unlearn(c.previousKey, c.replacement)
        // Keep the word from now on: learned where learning is on, for this field otherwise
        if (e != null && learnHere) {
            e.personal.learn(null, c.original, PredictionEngine.KNOWN_COUNT)
        } else {
            keptThisSession.add(c.original.lowercase())
        }
        return true
    }

    /** Puts a tapped suggestion in place of the word being typed, followed by a space. */
    fun pick(s: Suggestion) {
        if (!active || ime.isInputRedirected) return
        val e = PredictionStore.engine ?: return
        val ic = ime.appConnectionOrNull() ?: return
        if (s.kind == SuggestionKind.ENDING) {
            pickEnding(e, ic, s)
            return
        }
        val ctx = readContext(ic) ?: return
        lastCorrection = null
        ic.beginBatchEdit()
        if (ctx.typed.isNotEmpty()) ic.deleteSurroundingText(ctx.typed.length, 0)
        ic.commitText(s.text + " ", 1)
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
        e: PredictionEngine,
        ic: InputConnection,
        s: Suggestion,
    ) {
        val c = lastCorrection ?: return
        lastCorrection = null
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
            if (e.personal.unsaved >= PredictionStore.SAVE_EVERY) PredictionStore.saveIfNeeded(ime)
        }
    }

    // Counts each word of a suggestion that may hold two, the second after the first
    private fun learnWords(
        e: PredictionEngine,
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
        e: PredictionEngine,
        ctx: TextContext,
        word: String,
        times: Int = 1,
    ): Boolean {
        if (!learnHere || word.length > MAX_WORD_LENGTH || word.any { it.isDigit() }) return false
        // The dictionary's spelling, or the one learned before when a sentence start capitalised it
        val display =
            e.canonical(word)
                ?: if (ctx.sentenceStart) e.personal.entry(word)?.word ?: word else word
        e.personal.learn(e.previousKey(ctx), display, times)
        if (e.personal.unsaved >= PredictionStore.SAVE_EVERY) PredictionStore.saveIfNeeded(ime)
        return true
    }

    private fun readContext(ic: InputConnection? = ime.appConnectionOrNull()): TextContext? {
        if (ic == null) return null
        val before = ic.getTextBeforeCursor(CONTEXT_CHARS, 0) ?: textBeforeFromExtracted(ic) ?: return null
        return TextContext.parse(before, before.length < CONTEXT_CHARS)
    }

    // Some apps' text boxes don't answer for the text before the cursor, but do give the whole text
    private fun textBeforeFromExtracted(ic: InputConnection): CharSequence? {
        val extracted = ic.getExtractedText(ExtractedTextRequest(), 0) ?: return null
        val text = extracted.text ?: return null
        val end = extracted.selectionStart
        if (end < 0 || end > text.length) return null
        return text.subSequence(maxOf(0, end - CONTEXT_CHARS), end)
    }

    companion object {
        private const val TAG = "ThumbkeyPredictions"
        private const val CONTEXT_CHARS = 80
        private const val MAX_WORD_LENGTH = 40
        private const val SEPARATORS = " .,!?;:)\"\n"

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
