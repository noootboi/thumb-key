package com.dessalines.thumbkey.prediction

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalDictionaryTest {
    private val header = "# Thumbkey learned words v1\n"

    @Test fun learnAndUnlearn() {
        val p = PersonalDictionary()
        p.learn("good", "Morning")
        assertEquals(1, p.count("morning"))
        assertEquals("Morning", p.entry("MORNING")!!.word)
        assertEquals(1, p.pairCount("Good", "morning"))
        p.unlearn("good", "morning")
        assertEquals(0, p.count("morning"))
        assertEquals(0, p.pairCount("good", "morning"))
    }

    @Test fun forgetRemovesPairsAndKept() {
        val p = PersonalDictionary()
        p.learn("a", "x")
        p.learn("x", "b")
        p.keep("x")
        p.forget("x")
        assertEquals(0, p.pairCount("a", "x"))
        assertEquals(0, p.pairCount("x", "b"))
        assertTrue(!p.isKept("x"))
    }

    @Test fun roundTrip() {
        val p = PersonalDictionary()
        p.learn(null, "tab\there", 3)
        p.learn("one", "two\\three", 2)
        p.keep("colour")
        p.setShortcut("addr", "1 Main St\nSydney")
        val q = PersonalDictionary()
        assertEquals(2, q.load(p.serialize(), merge = false))
        assertEquals(3, q.count("tab\there"))
        assertEquals(2, q.pairCount("one", "two\\three"))
        assertTrue(q.isKept("colour"))
        assertEquals("1 Main St\nSydney", q.shortcuts["addr"])
        assertEquals(p.serialize(), q.serialize())
    }

    @Test fun badFiles() {
        val p = PersonalDictionary()
        assertEquals(-1, p.load("garbage", true))
        assertEquals(0, p.load(header + "w\tfoo\tabc\n", true))
        assertEquals(1, p.load("\uFEFF" + header + "w\tfoo\t2\n", true))
    }

    @Test fun mergeAdds() {
        val p = PersonalDictionary()
        repeat(2) { p.load(header + "w\tfoo\t3\n", true) }
        assertEquals(6, p.count("foo"))
    }

    @Test fun negativeAndHugeCounts() {
        val p = PersonalDictionary()
        p.load(header + "w\ta\t1\nw\tb\t1\np\ta\tb\t-5\n", true)
        assertTrue(p.following("a", 8).isEmpty())
        p.load(header + "w\tx\t2147483647\nw\tx\t2147483647\n", true)
        assertTrue(p.count("x") > 0)
    }

    @Test fun pruneKeepsSentenceStartPairs() {
        val p = PersonalDictionary()
        p.learn(PersonalDictionary.SENTENCE_START, "hello", 5)
        for (i in 0..PersonalDictionary.MAX_WORDS) p.learn(null, "w$i")
        assertTrue(p.wordCount <= PersonalDictionary.MAX_WORDS)
        assertEquals(5, p.pairCount(PersonalDictionary.SENTENCE_START, "hello"))
    }

    @Test fun pairsAreCapped() {
        val p = PersonalDictionary()
        for (i in 0..PersonalDictionary.MAX_PAIRS + 10) p.learn("p${i % 500}", "w${i / 500}")
        assertTrue(p.pairCount <= PersonalDictionary.MAX_PAIRS)
    }

    @Test fun completionsByCount() {
        val p = PersonalDictionary()
        p.learn(null, "money", 1)
        p.learn(null, "monday", 5)
        p.learn(null, "mother", 3)
        p.learn(null, "apple", 9)
        assertEquals(listOf("monday", "mother", "money"), p.completions("mo", 6).map { it.word })
        assertEquals(listOf("monday"), p.completions("mo", 1).map { it.word })
    }

    @Test fun journalReplaysToTheSameDictionary() {
        val lines = ArrayList<String>()
        val p = PersonalDictionary()
        p.onChange = { lines.add(it) }
        p.learn(null, "hello", 2)
        p.learn("hello", "world")
        p.unlearn("hello", "world")
        p.learn("hello", "there\ttab")
        p.keep("teh")
        p.setShortcut("addr", "1 Main St")
        p.setShortcut("ad", "2 Side St", oldKey = "addr")
        p.forget("hello")
        p.learn(null, "again")
        val replica = PersonalDictionary()
        lines.forEach { assertTrue(it, replica.applyChange(it)) }
        assertEquals(p.serialize(), replica.serialize())
        assertNotNull(replica.shortcuts["ad"])
        p.clear()
        assertTrue(replica.applyChange(lines.last().let { "C" }))
    }

    @Test fun generationInTheHeader() {
        val p = PersonalDictionary()
        p.learn(null, "hello")
        val saved = p.serialize(7)
        assertEquals(7L, PersonalDictionary.generationOf(saved))
        assertEquals(0L, PersonalDictionary.generationOf(p.serialize()))
        assertEquals(1, PersonalDictionary().load(saved, merge = false))
    }

    @Test fun mergeFromAddsLikeAnImport() {
        val a = PersonalDictionary()
        a.learn("good", "morning", 2)
        a.setShortcut("addr", "1 Main St")
        val b = PersonalDictionary()
        b.learn("good", "morning", 3)
        b.keep("teh")
        b.setShortcut("sig", "Ray")
        a.mergeFrom(b)
        assertEquals(5, a.count("morning"))
        assertEquals(5, a.pairCount("good", "morning"))
        assertTrue(a.isKept("teh"))
        assertEquals("Ray", a.shortcuts["sig"])
        assertEquals("1 Main St", a.shortcuts["addr"])
    }
}
