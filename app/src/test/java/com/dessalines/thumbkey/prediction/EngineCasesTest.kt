package com.dessalines.thumbkey.prediction

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Runs the language-neutral cases in engine_cases.tsv, which a port of the engine to another
 * language must pass too.
 */
class EngineCasesTest {
    @Test fun cases() {
        val text =
            javaClass.classLoader!!
                .getResourceAsStream("engine_cases.tsv")!!
                .bufferedReader()
                .use { it.readText() }
        val failures = ArrayList<String>()
        var count = 0
        for (line in text.lines()) {
            if (line.isBlank() || line.startsWith("#")) continue
            val (check, input, expected) = line.split('\t')
            val e = Assets.engine()
            val ctx = TextContext.parse(input, complete = true)
            val got =
                when (check) {
                    "correct" -> e.correctionFor(ctx) ?: "-"
                    "australian-off-correct" -> e.apply { australian = false }.correctionFor(ctx) ?: "-"
                    "top" -> e.suggest(ctx, 3).firstOrNull()?.text ?: "-"
                    else -> "unknown check $check"
                }
            count++
            if (got != expected) failures.add("$check '$input': got '$got', expected '$expected'")
        }
        assertTrue(count > 0)
        assertEquals(failures.joinToString("\n"), 0, failures.size)
    }
}
