package com.dessalines.thumbkey.prediction

import com.dessalines.thumbkey.prediction.Assets.ctx
import com.dessalines.thumbkey.prediction.Assets.engine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PredictionEngineTest {
    private val e = engine()

    private fun fix(s: String) = e.correctionFor(ctx(s))

    @Test fun typos() {
        assertEquals("the", fix("teh"))
        assertEquals("The", fix("Teh"))
        assertEquals("THE", fix("TEH"))
        assertEquals("quick", fix("I am quikc"))
    }

    @Test fun capitalI() {
        assertEquals("I", fix("i"))
        assertEquals("I'm", fix("i'm"))
        assertEquals("I'll", fix("i'll"))
    }

    @Test fun missingApostrophes() {
        assertEquals("don't", fix("dont"))
        assertEquals("I'm", fix("im"))
        assertEquals("can't", fix("I cant"))
        assertEquals("won't", fix("it wont"))
    }

    @Test fun realWordsStay() {
        assertNull(fix("I like hello"))
        assertNull(fix("I like the americans"))
        assertNull(fix("see you sundays"))
        assertNull(fix("off to Las"))
        assertNull(fix("the students'"))
    }

    @Test fun australianSpelling() {
        assertEquals("colour", fix("color"))
        assertEquals("Colour", fix("Color"))
    }

    @Test fun usSpellingStaysWhenAustralianIsOff() {
        val us = engine().apply { australian = false }
        assertNull(us.correctionFor(ctx("color")))
        assertNull(us.correctionFor(ctx("organize")))
    }

    @Test fun strayIForSpace() {
        assertEquals("hello world", fix("helloiworld"))
        assertEquals("hello", fix("helloi"))
        assertNull(e.spaceFix(ctx("taxi")))
    }

    @Test fun namesAndCodesStay() {
        assertNull(fix("I met Raymnd"))
        assertNull(fix("my iPhnoe"))
        assertNull(fix("abc1"))
    }

    @Test fun learnedWordIsNotCorrected() {
        val p = PersonalDictionary()
        p.learn(null, "teh", PredictionEngine.KNOWN_COUNT)
        assertNull(engine(p).correctionFor(ctx("teh")))
    }

    @Test fun keptWordIsNeverCorrected() {
        val p = PersonalDictionary()
        p.keep("color")
        p.keep("teh")
        val k = engine(p)
        assertNull(k.correctionFor(ctx("color")))
        assertNull(k.correctionFor(ctx("teh")))
    }

    @Test fun shortcuts() {
        val p = PersonalDictionary()
        p.setShortcut("addr", "1 Main St")
        p.setShortcut("a1", "first")
        val s = engine(p)
        assertEquals("1 Main St", s.correctionFor(ctx("addr")))
        assertEquals("1 Main St" to 4, s.shortcutAt(ctx("my addr")))
        assertEquals("first" to 2, s.shortcutAt(ctx("see a1")))
        assertEquals(Suggestion("1 Main St", SuggestionKind.SHORTCUT, true), s.suggest(ctx("addr"))[0])
        assertEquals(Suggestion("first", SuggestionKind.SHORTCUT, true), s.suggest(ctx("a1"))[0])
    }

    @Test fun suggestions() {
        assertEquals("the", e.suggest(ctx("th"), 3)[0].text)
        val teh = e.suggest(ctx("teh"), 3)
        assertEquals(Suggestion("the", SuggestionKind.WORD, true), teh[0])
        assertEquals(Suggestion("teh", SuggestionKind.TYPED), teh[1])
        assertTrue(e.suggest(ctx("qzxv"), 3).contains(Suggestion("qzxv", SuggestionKind.TYPED)))
    }

    @Test fun barAndSpaceAgree() {
        for (s in listOf("teh", "quikc", "helloiworld", "dont", "color", "hello")) {
            val bar = e.suggest(ctx(s), 5).firstOrNull { it.autoCorrect }?.text
            assertEquals(s, bar, e.correctionFor(ctx(s)))
        }
    }

    @Test fun nextWordsFromPairs() {
        val p = PersonalDictionary()
        repeat(2) { p.learn("good", "morning") }
        repeat(2) { p.learn(PredictionEngine.SENTENCE_START, "thanks") }
        val n = engine(p)
        assertEquals("morning", n.suggest(ctx("good "))[0].text)
        assertEquals("Thanks", n.suggest(ctx(""))[0].text)
    }

    @Test fun endings() {
        val ends = e.endingsFor(ctx(""), "quick").map { it.text }
        assertTrue(ends.toString(), "quickly" in ends && "quicker" in ends)
        assertTrue(e.endingsFor(ctx(""), "I").isEmpty())
        assertTrue(e.endingsFor(ctx(""), "a b").isEmpty())
    }

    @Test fun aiModeOnlyPicksFromTheConfusionSet() {
        val ai =
            engine().apply {
                mode = PredictionMode.AI
                neural = Assets.model
            }
        val r = ai.correctionFor(ctx("I went over their"))
        assertTrue(r == null || r in setOf("there", "they're"))
        assertTrue(ai.suggest(ctx("I went to the "), 3).isNotEmpty())
    }

    @Test fun suggestIsFast() {
        val words = listOf("th", "teh", "quikc", "helloiworld", "beautful", "recieve", "definately", "tomorow")
        repeat(50) { words.forEach { e.suggest(ctx("I want $it"), 5) } }
        val start = System.nanoTime()
        var n = 0
        repeat(200) { r ->
            words.forEach {
                e.suggest(ctx("I want $it" + if (r % 2 == 0) "" else "x"), 5)
                n++
            }
        }
        val perCall = (System.nanoTime() - start) / 1000 / n
        println("suggest: $perCall us per call")
        assertTrue("suggest took $perCall us", perCall < 5000)
    }
}
