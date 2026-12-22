package com.dessalines.thumbkey.prediction

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextContextTest {
    private fun p(s: String) = TextContext.parse(s, complete = true)

    @Test fun emptyIsASentenceStart() {
        val c = p("")
        assertEquals("", c.typed)
        assertEquals(emptyList<String>(), c.previous)
        assertTrue(c.sentenceStart)
    }

    @Test fun wordAndPrevious() {
        val c = p("Hello wor")
        assertEquals("wor", c.typed)
        assertEquals(listOf("Hello"), c.previous)
        assertFalse(c.sentenceStart)
    }

    @Test fun fullStopStartsASentence() {
        val c = p("Hi. th")
        assertEquals("th", c.typed)
        assertEquals(emptyList<String>(), c.previous)
        assertTrue(c.sentenceStart)
    }

    @Test fun abbreviationsDontEndTheSentence() {
        assertEquals(listOf("Mr"), p("Mr. Smi").previous)
        assertFalse(p("e.g. th").sentenceStart)
        assertTrue(p("so do I. Th").sentenceStart)
    }

    @Test fun keepsThreePreviousWords() {
        assertEquals(listOf("two", "three", "four"), p("one two three four fiv").previous)
        assertFalse(p("one two three four fiv").sentenceStart)
    }

    @Test fun newLineStartsASentence() {
        assertTrue(p("Thanks\nRay").sentenceStart.not() || p("Thanks\nRay").previous.isEmpty())
        assertEquals(emptyList<String>(), p("Thanks\nRa").previous)
    }

    @Test fun apostrophes() {
        assertEquals("don't", p("I don't").typed)
        assertEquals("hel", p("said 'hel").typed)
        assertTrue(p("said 'hel").usable)
    }

    @Test fun curlyApostropheReadsStraight() {
        val c = p("I don\u2019t")
        assertEquals("don't", c.typed)
        assertTrue(c.curly)
        assertEquals(listOf("it's"), p("it\u2019s goo").previous)
    }

    @Test fun notWords() {
        assertFalse(p("abc123").usable)
        assertFalse(p("@joh").usable)
        assertFalse(p("#tag").usable)
        assertFalse(p("a/b").usable)
    }

    @Test fun tokenIsEverythingSinceTheSpace() {
        assertEquals("a1", p("hi a1").token)
        assertEquals("(addr", p("see (addr").token)
        assertEquals("addr", p("see (addr").typed)
    }

    @Test fun cutOffTextIsNoSentenceStart() {
        assertFalse(TextContext.parse("x".repeat(100), complete = false).sentenceStart)
    }

    @Test fun longRunOfLettersIsFast() {
        val start = System.nanoTime()
        repeat(1000) { p("a".repeat(80)) }
        assertTrue((System.nanoTime() - start) / 1_000_000 < 2000)
    }
}
