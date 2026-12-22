package com.dessalines.thumbkey.prediction

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * The Rust engine, through the same JNI calls the keyboard makes, against the Kotlin engine: the
 * same answers for thousands of inputs, in both prediction modes. Needs rust/predict built for
 * this computer; the workflow sets THUMBKEY_REQUIRE_RUST=1 so a missing library fails the build.
 */
class RustEngineTest {
    private fun dir(): File =
        listOf("src/main/assets/predictions", "app/src/main/assets/predictions").map { File(it) }.first { it.exists() }

    private fun rust(personal: PersonalDictionary): RustEngine? {
        if (!RustEngine.available) {
            if (System.getenv("THUMBKEY_REQUIRE_RUST") == "1") throw AssertionError("The Rust library didn't load")
            return null
        }
        val d = dir()
        return RustEngine.create(
            File(d, "words_en_au.txt").readBytes(),
            File(d, "auto_replace.txt").readBytes(),
            File(d, "us_to_au.txt").readBytes(),
            personal,
        )
    }

    // A word with one deterministic typo: a swap, a missing, an extra or a wrong letter
    private fun typo(
        w: String,
        n: Int,
    ): String {
        if (w.length < 3) return w + "e"
        val i = n % (w.length - 1)
        val c = w.toCharArray().toMutableList()
        when (n % 4) {
            0 -> c[i] = c[i + 1].also { c[i + 1] = c[i] }
            1 -> c.removeAt(i)
            2 -> c.add(i, "abcdefghijklmnopqrstuvwxyz"[n % 26])
            else -> c[i] = "abcdefghijklmnopqrstuvwxyz"[(n * 7) % 26]
        }
        return c.joinToString("")
    }

    private fun queries(): List<String> {
        val sentences =
            listOf(
                "i definately want to recieve teh quikc brown fox tomorow and helloiworld its a beautful day",
                "Hey Raymnd, are you comming to the meeting on monday? I cant make it untill 3pm.",
                "the americans visited on sundays. dont forget the students' books, color organize",
                "My iPhnoe died so i'm using my laptop. e.g. Mr. Smith, so do I. Then addr a1 sig",
                "I\u2019ll be onsite from 7am, the electricans need acess to the switchboard befor lunch",
                "Say hb\uD83C\uDF82 to the caf crew, na\u00efve r\u00e9sum\u00e9 \uD835\uDCEF\uD835\uDCEA\uD835\uDCF7 words",
            )
        val out = ArrayList<String>()
        sentences.forEach { s -> for (i in 1..s.length) out.add(s.substring(0, i)) }
        val words =
            File(
                dir(),
                "words_en_au.txt",
            ).readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { it.substringBefore('\t') }
        for (k in 0 until 600) {
            val w = words[(k * 31) % 20000]
            val t = typo(w, k)
            out.add(listOf("", "I like ", "The ", "so the ", "Hi. ")[k % 5] + t)
            out.add(t.take(maxOf(1, t.length / 2)))
        }
        return out
    }

    private fun answers(
        e: PredictionCore,
        q: String,
    ): String {
        val ctx = TextContext.parse(q, true)
        val c = e.correctionFor(ctx)
        return listOf(
            e.suggest(ctx, 5).toString(),
            c.toString(),
            e.shortcutAt(ctx).toString(),
            c?.let { e.endingsFor(ctx, it, 3).toString() } ?: "",
            e.canonical(ctx.typed).toString(),
            e.isLearned(ctx.typed).toString(),
        ).joinToString(" / ")
    }

    @Test fun sameAnswersAsKotlin() {
        val kp = PersonalDictionary()
        val rp = PersonalDictionary()
        val r = rust(rp) ?: return assumeTrue(false)
        val k = Assets.engine(kp)
        // The Rust copy follows the Kotlin dictionary through its change lines, as in the keyboard
        rp.onChange = { r.applyChange(it) }
        for (p in listOf(kp, rp)) {
            p.learn(null, "Raymond", 5)
            p.learn(PersonalDictionary.SENTENCE_START, "thanks", 4)
            p.learn("good", "morning", 6)
            p.learn(null, "jayf", 4)
            p.keep("teh2")
            p.setShortcut("addr", "1 Main St\nSydney")
            p.setShortcut("a1", "first")
            // Text outside the BMP counts as two characters when the keyboard deletes it
            p.setShortcut("hb\uD83C\uDF82", "happy birthday")
            p.learn(null, "caf\u00e9", 4)
            p.learn(null, "\uD835\uDCEF\uD835\uDCEA\uD835\uDCF7", 4)
            p.learn("the", "project", 2)
            p.forget("jayf")
        }
        val qs = queries()
        var mismatches = 0
        val first = ArrayList<String>()
        for ((ai, au) in listOf(false to true, false to false, true to true)) {
            for (e in listOf(k, r)) {
                e.mode = if (ai) PredictionMode.AI else PredictionMode.LIGHT
                e.australian = au
                if (ai && !e.hasModel) e.setModel(e.parseModel(File(dir(), "nextword.bin").readBytes()))
            }
            for (q in qs) {
                val a = answers(k, q)
                val b = answers(r, q)
                if (a != b) {
                    mismatches++
                    if (first.size < 5) first.add("ai=$ai au=$au '$q'\n  kotlin: $a\n  rust:   $b")
                }
            }
        }
        assertEquals(first.joinToString("\n"), 0, mismatches)
        assertTrue(qs.size > 1000)
    }

    @Test fun emojiShortcutReplacesWholeKey() {
        val p = PersonalDictionary()
        val r = rust(p) ?: return assumeTrue(false)
        p.setShortcut("hb\uD83C\uDF82", "happy birthday")
        r.loadPersonal(p.serialize())
        // The count is in UTF-16 units, as deleteSurroundingText takes it
        assertEquals("happy birthday" to 4, r.shortcutAt(TextContext.parse("say hb\uD83C\uDF82", true)))
        assertEquals(
            Assets.engine(p).shortcutAt(TextContext.parse("say hb\uD83C\uDF82", true)),
            r.shortcutAt(TextContext.parse("say hb\uD83C\uDF82", true)),
        )
    }

    @Test fun importReplacesTheRustCopy() {
        val p = PersonalDictionary()
        val r = rust(p) ?: return assumeTrue(false)
        p.learn(null, "zzqword", 5)
        assertTrue(r.loadPersonal(p.serialize()) >= 1)
        assertEquals(true, r.isLearned("zzqword"))
        assertEquals(
            "1 Main St" to 4,
            run {
                p.setShortcut("addr", "1 Main St")
                r.loadPersonal(p.serialize())
                r.shortcutAt(TextContext.parse("my addr", true))
            },
        )
    }
}
