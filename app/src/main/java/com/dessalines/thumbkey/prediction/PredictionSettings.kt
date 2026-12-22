package com.dessalines.thumbkey.prediction

import android.content.Context

/**
 * The suggestion settings. They're kept apart from the app's settings database, so settings
 * backups from Thumbkey still import unchanged.
 */
class PredictionSettings(
    context: Context,
) {
    private val prefs = context.applicationContext.getSharedPreferences("predictions", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, true)
        set(v) = prefs.edit().putBoolean(KEY_ENABLED, v).apply()

    var autocorrect: Boolean
        get() = prefs.getBoolean(KEY_AUTOCORRECT, true)
        set(v) = prefs.edit().putBoolean(KEY_AUTOCORRECT, v).apply()

    var mode: PredictionMode
        get() = if (prefs.getString(KEY_MODE, null) == PredictionMode.AI.name) PredictionMode.AI else PredictionMode.LIGHT
        set(v) = prefs.edit().putString(KEY_MODE, v.name).apply()

    var australian: Boolean
        get() = prefs.getBoolean(KEY_AUSTRALIAN, true)
        set(v) = prefs.edit().putBoolean(KEY_AUSTRALIAN, v).apply()

    var learning: Boolean
        get() = prefs.getBoolean(KEY_LEARNING, true)
        set(v) = prefs.edit().putBoolean(KEY_LEARNING, v).apply()

    // Height of the suggestion row, in dp
    var barHeight: Int
        get() = prefs.getInt(KEY_BAR_HEIGHT, DEFAULT_BAR_HEIGHT).coerceIn(MIN_BAR_HEIGHT, MAX_BAR_HEIGHT)
        set(v) = prefs.edit().putInt(KEY_BAR_HEIGHT, v).apply()

    // Width of the suggestion row when the keyboard is centred, left or right:
    // 0 is the keyboard's width, 100 reaches the screen's edges
    var barWidth: Int
        get() = prefs.getInt(KEY_BAR_WIDTH_NORMAL, DEFAULT_BAR_WIDTH).coerceIn(0, 100)
        set(v) = prefs.edit().putInt(KEY_BAR_WIDTH_NORMAL, v).apply()

    // Width of the suggestion row in the dual position
    var barWidthDual: Int
        get() = prefs.getInt(KEY_BAR_WIDTH_DUAL, DEFAULT_BAR_WIDTH_DUAL).coerceIn(0, 100)
        set(v) = prefs.edit().putInt(KEY_BAR_WIDTH_DUAL, v).apply()

    // How many suggestions the row shows at once when the keyboard is centred, left or right
    var barCount: Int
        get() = prefs.getInt(KEY_BAR_COUNT_NORMAL, DEFAULT_BAR_COUNT).coerceIn(MIN_BAR_COUNT, MAX_BAR_COUNT)
        set(v) = prefs.edit().putInt(KEY_BAR_COUNT_NORMAL, v).apply()

    // How many in the dual position; starts from the one count earlier versions had
    var barCountDual: Int
        get() =
            prefs
                .getInt(KEY_BAR_COUNT_DUAL, prefs.getInt(KEY_BAR_COUNT, DEFAULT_BAR_COUNT_DUAL))
                .coerceIn(MIN_BAR_COUNT, MAX_BAR_COUNT)
        set(v) = prefs.edit().putInt(KEY_BAR_COUNT_DUAL, v).apply()

    // Text size of the suggestions in sp; AUTO_FONT grows it with the row's height
    var barFont: Int
        get() = prefs.getInt(KEY_BAR_FONT, AUTO_FONT).let { if (it < MIN_FONT) AUTO_FONT else it.coerceAtMost(MAX_FONT) }
        set(v) = prefs.edit().putInt(KEY_BAR_FONT, v).apply()

    companion object {
        const val DEFAULT_BAR_COUNT = 3
        const val DEFAULT_BAR_COUNT_DUAL = 5
        const val MIN_BAR_COUNT = 3
        const val MAX_BAR_COUNT = 7
        const val AUTO_FONT = 0
        const val MIN_FONT = 10
        const val MAX_FONT = 28

        // The one count of earlier versions
        private const val KEY_BAR_COUNT = "bar_count"
        private const val KEY_BAR_COUNT_NORMAL = "bar_count_normal"
        private const val KEY_BAR_COUNT_DUAL = "bar_count_dual"
        private const val KEY_BAR_FONT = "bar_font"
        const val DEFAULT_BAR_HEIGHT = 32
        const val MIN_BAR_HEIGHT = 24
        const val MAX_BAR_HEIGHT = 72
        const val DEFAULT_BAR_WIDTH = 35
        const val DEFAULT_BAR_WIDTH_DUAL = 100
        private const val KEY_BAR_HEIGHT = "bar_height"
        private const val KEY_BAR_WIDTH_NORMAL = "bar_width_normal"
        private const val KEY_BAR_WIDTH_DUAL = "bar_width_dual"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_AUTOCORRECT = "autocorrect"
        private const val KEY_MODE = "mode"
        private const val KEY_AUSTRALIAN = "australian"
        private const val KEY_LEARNING = "learning"
    }
}
