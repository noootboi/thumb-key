package com.dessalines.thumbkey.utils

import android.content.Context
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf

/**
 * A row of the digits 1 to 0 above the keys, like Gboard's number row. Switched on in Look and
 * feel, and kept apart from the app's settings database, so settings backups from Thumbkey still
 * import unchanged. On by default.
 */
object NumberRow {
    private const val PREFS = "fork_settings"
    private const val KEY = "number_row"

    // The row's height, as a share of a key's height
    const val HEIGHT = 0.6f

    val KEYS: List<KeyItemC> =
        "1234567890".map { digit ->
            KeyItemC(center = KeyC(digit.toString(), size = FontSizeVariant.LARGE))
        }

    // Read from the settings file once; the keyboard and the settings screen share it, so a
    // change shows on the keyboard straight away
    private var state: MutableState<Boolean>? = null

    private fun stateOf(context: Context): MutableState<Boolean> =
        state ?: mutableStateOf(
            context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY, true),
        ).also { state = it }

    fun enabled(context: Context): Boolean = stateOf(context).value

    fun setEnabled(
        context: Context,
        on: Boolean,
    ) {
        stateOf(context).value = on
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY, on)
            .apply()
    }
}
