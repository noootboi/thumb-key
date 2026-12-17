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

    // Width of the suggestion row: 0 is the keyboard's width, 100 reaches the screen's edges
    var barWidth: Int
        get() = prefs.getInt(KEY_BAR_WIDTH, DEFAULT_BAR_WIDTH).coerceIn(0, 100)
        set(v) = prefs.edit().putInt(KEY_BAR_WIDTH, v).apply()

    companion object {
        const val DEFAULT_BAR_HEIGHT = 32
        const val MIN_BAR_HEIGHT = 24
        const val MAX_BAR_HEIGHT = 72
        const val DEFAULT_BAR_WIDTH = 100
        private const val KEY_BAR_HEIGHT = "bar_height"
        private const val KEY_BAR_WIDTH = "bar_width"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_AUTOCORRECT = "autocorrect"
        private const val KEY_MODE = "mode"
        private const val KEY_AUSTRALIAN = "australian"
        private const val KEY_LEARNING = "learning"
    }
}
