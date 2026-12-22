package com.dessalines.thumbkey.prediction

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WordDictionaryTest {
    private val d = Assets.dict

    @Test fun lookup() {
        assertEquals(0, d.indexOf("THE"))
        assertEquals("the", d.word(0))
        assertEquals("Sydney", d.word(d.indexOf("sydney")))
        assertEquals(-1, d.indexOf("teh"))
    }

    @Test fun completions() {
        assertEquals("the", d.word(d.completions("th", 3).first()))
        assertTrue(d.completions("zzzq", 3).isEmpty())
    }

    @Test fun swapCountsAsOneEdit() {
        assertTrue(d.nearMatches("teh", 1).contains(d.indexOf("the") to 1))
        assertTrue(d.nearMatches("", 2).isEmpty())
    }
}
