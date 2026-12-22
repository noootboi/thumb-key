package com.dessalines.thumbkey.utils

import android.content.Context

/**
 * Which keyboard positions the move key cycles through. Kept apart from the app's settings
 * database, so settings backups from Thumbkey still import unchanged. Thumbkey's own positions
 * by default, which cycles just as Thumbkey does; the fork's triple position once chosen.
 */
object PositionCycle {
    private const val PREFS = "fork_settings"
    private const val KEY = "cycle_positions"

    // The orders that the move key's two directions go round in, as in Thumbkey
    private val RIGHTWARD =
        listOf(
            KeyboardPosition.Left,
            KeyboardPosition.Center,
            KeyboardPosition.Right,
            KeyboardPosition.Dual,
            KeyboardPosition.Triple,
            KeyboardPosition.Floating,
        )
    private val LEFTWARD =
        listOf(
            KeyboardPosition.Right,
            KeyboardPosition.Center,
            KeyboardPosition.Left,
            KeyboardPosition.Floating,
            KeyboardPosition.Triple,
            KeyboardPosition.Dual,
        )

    fun allowed(context: Context): Set<KeyboardPosition> {
        val saved =
            context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getStringSet(KEY, null)
                ?.mapNotNull { name -> KeyboardPosition.entries.firstOrNull { it.name == name } }
                ?.toSet()
        // Thumbkey's positions by default; the fork's triple position only once chosen, since on a
        // phone its three keyboards would lie on top of each other
        return if (saved.isNullOrEmpty()) KeyboardPosition.entries.toSet() - KeyboardPosition.Triple else saved
    }

    fun setAllowed(
        context: Context,
        positions: Set<KeyboardPosition>,
    ) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY, positions.map { it.name }.toSet())
            .apply()
    }

    /** The next chosen position after `current`, or `current` if no other is chosen. */
    fun next(
        current: KeyboardPosition,
        allowed: Set<KeyboardPosition>,
        rightward: Boolean,
    ): KeyboardPosition {
        val order = if (rightward) RIGHTWARD else LEFTWARD
        val from = order.indexOf(current)
        for (step in 1..order.size) {
            val p = order[(from + step) % order.size]
            if (p in allowed) return p
        }
        return current
    }
}
