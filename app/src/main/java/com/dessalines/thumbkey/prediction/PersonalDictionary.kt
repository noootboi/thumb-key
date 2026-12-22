package com.dessalines.thumbkey.prediction

import java.util.TreeMap

/**
 * The words and word pairs this phone's owner types, with how often, the words kept by undoing
 * their correction, and the text shortcuts. It stays on the phone: it's saved to the app's own
 * files and leaves only through the export the user starts.
 *
 * Keys are lowercase. Each word keeps the spelling it was last learned with, like "Raymond".
 *
 * Every change is also reported to [onChange] as one line, so the saving thread can keep its own
 * copy and append the line to a journal, instead of rewriting the whole file on the typing thread.
 * [applyChange] replays such a line.
 */
class PersonalDictionary {
    class Entry(
        var word: String,
        var count: Int,
    )

    // Sorted, so the words starting with what's typed are one range
    private val unigrams = TreeMap<String, Entry>()
    private val bigrams = HashMap<String, HashMap<String, Int>>()
    private var pairs = 0

    // Words kept as typed after undoing their correction: they're never corrected again
    private val kept = HashSet<String>()

    // Text shortcuts: what's typed, then what it becomes
    val shortcuts = LinkedHashMap<String, String>()

    var total: Long = 0
        private set

    // Goes up with every change, so cached predictions know when they're out of date
    var version: Long = 0
        private set

    // Called with each change as one line of the journal format
    var onChange: ((String) -> Unit)? = null

    val wordCount: Int get() = unigrams.size

    val pairCount: Int get() = pairs

    fun count(word: String): Int = unigrams[word.lowercase()]?.count ?: 0

    // `key` already lowercase
    fun countOfKey(key: String): Int = unigrams[key]?.count ?: 0

    fun entry(word: String): Entry? = unigrams[word.lowercase()]

    fun pairCount(
        previous: String,
        word: String,
    ): Int = bigrams[previous.lowercase()]?.get(word.lowercase()) ?: 0

    /** The words that followed `previous`, keyed in lowercase, or null. */
    fun pairsAfter(previous: String): Map<String, Int>? = bigrams[previous.lowercase()]

    fun isKept(word: String): Boolean = kept.contains(word.lowercase())

    /** Counts one use of `word`, after `previous` if it followed one in the same sentence. */
    fun learn(
        previous: String?,
        word: String,
        times: Int = 1,
    ) {
        if (word.isEmpty() || times <= 0) return
        val key = word.lowercase()
        val e = unigrams.getOrPut(key) { Entry(word, 0) }
        e.word = word
        e.count = addCapped(e.count, times)
        total += times
        if (previous != null) {
            val m = bigrams.getOrPut(previous.lowercase()) { HashMap() }
            val old = m[key]
            if (old == null) pairs++
            m[key] = addCapped(old ?: 0, times)
        }
        changed("L\t${escape(previous ?: "")}\t${escape(word)}\t$times")
        if (unigrams.size > MAX_WORDS) prune()
        if (pairs > MAX_PAIRS) prunePairs()
    }

    /** Takes back one use, as when a correction is undone. */
    fun unlearn(
        previous: String?,
        word: String,
    ) {
        val key = word.lowercase()
        val e = unigrams[key] ?: return
        e.count--
        total--
        if (e.count <= 0) unigrams.remove(key)
        if (previous != null) {
            val m = bigrams[previous.lowercase()]
            val c = m?.get(key)
            if (m != null && c != null) {
                if (c <= 1) {
                    m.remove(key)
                    pairs--
                } else {
                    m[key] = c - 1
                }
            }
        }
        changed("U\t${escape(previous ?: "")}\t${escape(word)}")
    }

    /** Keeps a word as typed from now on: it's never corrected. */
    fun keep(word: String) {
        if (word.isEmpty() || !kept.add(word.lowercase())) return
        changed("K\t${escape(word)}")
    }

    /** Forgets a word, the pairs it's in, and that it was kept. */
    fun forget(word: String) {
        val key = word.lowercase()
        unigrams.remove(key)?.let { total -= it.count }
        bigrams.remove(key)?.let { pairs -= it.size }
        bigrams.values.forEach { if (it.remove(key) != null) pairs-- }
        kept.remove(key)
        changed("F\t${escape(word)}")
    }

    /** Adds or changes a text shortcut. A blank `key` or `value` removes it. */
    fun setShortcut(
        key: String,
        value: String,
        oldKey: String? = null,
    ) {
        if (oldKey != null) shortcuts.remove(oldKey)
        val k = key.trim().lowercase()
        if (k.isEmpty() || value.isEmpty()) {
            shortcuts.remove(k)
        } else {
            shortcuts[k] = value
        }
        changed("S\t${escape(key)}\t${escape(value)}\t${escape(oldKey ?: "")}")
    }

    /** Clears the learned words, pairs and kept words. The shortcuts stay. */
    fun clear() {
        unigrams.clear()
        bigrams.clear()
        kept.clear()
        pairs = 0
        total = 0
        changed("C")
    }

    /** Learned words that start with `prefix`, most used first. */
    fun completions(
        prefix: String,
        max: Int,
    ): List<Entry> {
        if (max <= 0) return emptyList()
        val p = prefix.lowercase()
        val range = if (p.isEmpty()) unigrams else unigrams.subMap(p, true, p + '\uffff', false)
        // The few most used, without sorting the whole range
        val best = ArrayList<Entry>(max + 1)
        for (e in range.values) {
            if (best.size == max && e.count <= best[max - 1].count) continue
            var i = best.size
            while (i > 0 && best[i - 1].count < e.count) i--
            best.add(i, e)
            if (best.size > max) best.removeAt(max)
        }
        return best
    }

    /** Words that followed `previous`, most often first, with how often. */
    fun following(
        previous: String,
        max: Int,
    ): List<Pair<String, Int>> {
        val m = bigrams[previous.lowercase()] ?: return emptyList()
        return m.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(max)
            .map { (k, v) -> (unigrams[k]?.word ?: k) to v }
    }

    // Keeps the most used words when the list grows past its limit. The pairs after a sentence
    // start stay, since that isn't a word.
    private fun prune() {
        val keep =
            unigrams.entries
                .sortedByDescending { it.value.count }
                .take(MAX_WORDS * 9 / 10)
                .map { it.key }
                .toHashSet()
        unigrams.keys.retainAll(keep)
        keep.add(SENTENCE_START)
        bigrams.keys.retainAll(keep)
        bigrams.values.forEach { it.keys.retainAll(keep) }
        bigrams.values.removeAll { it.isEmpty() }
        pairs = bigrams.values.sumOf { it.size }
        total = unigrams.values.sumOf { it.count.toLong() }
    }

    // Drops the rarest pairs when there are too many: those seen once, then twice, and so on
    private fun prunePairs() {
        var threshold = 1
        while (pairs > MAX_PAIRS * 9 / 10) {
            bigrams.values.forEach { m -> m.values.removeAll { it <= threshold } }
            bigrams.values.removeAll { it.isEmpty() }
            pairs = bigrams.values.sumOf { it.size }
            threshold++
        }
    }

    private fun changed(line: String) {
        version++
        onChange?.invoke(line)
    }

    /** Replays one line that [onChange] reported. Returns false if it isn't one. */
    fun applyChange(line: String): Boolean {
        val f = line.split('\t').map { unescape(it) }
        when (f[0]) {
            "L" -> {
                if (f.size != 4) return false
                learn(f[1].ifEmpty { null }, f[2], f[3].toIntOrNull() ?: return false)
            }

            "U" -> {
                if (f.size != 3) return false
                unlearn(f[1].ifEmpty { null }, f[2])
            }

            "K" -> {
                if (f.size != 2) return false
                keep(f[1])
            }

            "F" -> {
                if (f.size != 2) return false
                forget(f[1])
            }

            "S" -> {
                if (f.size != 4) return false
                setShortcut(f[1], f[2], f[3].ifEmpty { null })
            }

            "C" -> {
                clear()
            }

            else -> {
                return false
            }
        }
        return true
    }

    /**
     * The whole dictionary as text, the same format as the export file. A saved copy carries
     * its `generation`, which ties it to the journal written after it.
     */
    fun serialize(generation: Long? = null): String {
        val sb = StringBuilder(unigrams.size * 16 + pairs * 20 + 64)
        sb.append(HEADER)
        if (generation != null) sb.append(" gen=").append(generation)
        sb.append('\n')
        unigrams.values.sortedByDescending { it.count }.forEach {
            sb
                .append("w\t")
                .append(escape(it.word))
                .append('\t')
                .append(it.count)
                .append('\n')
        }
        bigrams.forEach { (prev, m) ->
            m.forEach { (w, c) ->
                sb
                    .append("p\t")
                    .append(escape(prev))
                    .append('\t')
                    .append(escape(w))
                    .append('\t')
                    .append(c)
                    .append('\n')
            }
        }
        kept.sorted().forEach { sb.append("k\t").append(escape(it)).append('\n') }
        shortcuts.forEach { (k, v) ->
            sb
                .append("s\t")
                .append(escape(k))
                .append('\t')
                .append(escape(v))
                .append('\n')
        }
        return sb.toString()
    }

    /**
     * Adds what `text` holds, in the format of `serialize`. With `merge`, counts add to the ones
     * here, as when importing. Counts are kept between 1 and [MAX_COUNT], and anything past the
     * limits is dropped, least used first. Returns the number of words read, or -1 if it isn't
     * such a file. Reports no change: the caller saves the whole dictionary after.
     */
    fun load(
        text: String,
        merge: Boolean,
    ): Int {
        val lines = text.removePrefix("\uFEFF").lineSequence().iterator()
        if (!lines.hasNext() || !lines.next().startsWith(HEADER_START)) return -1
        if (!merge) {
            unigrams.clear()
            bigrams.clear()
            kept.clear()
            shortcuts.clear()
            pairs = 0
            total = 0
        }
        var words = 0
        for (line in lines) {
            val f = line.split('\t')
            when {
                f.size == 3 && f[0] == "w" -> {
                    val c = f[2].toIntOrNull() ?: continue
                    val w = unescape(f[1])
                    if (w.isEmpty() || c <= 0) continue
                    val e = unigrams.getOrPut(w.lowercase()) { Entry(w, 0) }
                    val add = c.coerceAtMost(MAX_COUNT)
                    e.count = addCapped(e.count, add)
                    total += add
                    words++
                }

                f.size == 4 && f[0] == "p" -> {
                    val c = f[3].toIntOrNull() ?: continue
                    val prev = unescape(f[1]).lowercase()
                    val k = unescape(f[2]).lowercase()
                    if (prev.isEmpty() || k.isEmpty() || c <= 0) continue
                    val m = bigrams.getOrPut(prev) { HashMap() }
                    val old = m[k]
                    if (old == null) pairs++
                    m[k] = addCapped(old ?: 0, c.coerceAtMost(MAX_COUNT))
                }

                f.size == 2 && f[0] == "k" -> {
                    val k = unescape(f[1]).lowercase()
                    if (k.isNotEmpty()) kept.add(k)
                }

                f.size == 3 && f[0] == "s" -> {
                    val k = unescape(f[1]).trim()
                    if (k.isNotEmpty()) shortcuts[k.lowercase()] = unescape(f[2])
                }
            }
        }
        if (unigrams.size > MAX_WORDS) prune()
        if (pairs > MAX_PAIRS) prunePairs()
        version++
        return words
    }

    /** Adds everything `other` holds, as an import does: counts add, shortcuts replace. */
    fun mergeFrom(other: PersonalDictionary) {
        for ((k, e) in other.unigrams) {
            val mine = unigrams.getOrPut(k) { Entry(e.word, 0) }
            mine.count = addCapped(mine.count, e.count)
            total += e.count
        }
        for ((prev, m) in other.bigrams) {
            val mineMap = bigrams.getOrPut(prev) { HashMap() }
            for ((w, c) in m) {
                val old = mineMap[w]
                if (old == null) pairs++
                mineMap[w] = addCapped(old ?: 0, c)
            }
        }
        kept.addAll(other.kept)
        shortcuts.putAll(other.shortcuts)
        if (unigrams.size > MAX_WORDS) prune()
        if (pairs > MAX_PAIRS) prunePairs()
        version++
    }

    /**
     * Adds `other`'s words, pairs, kept words and shortcuts, keeping the larger count where both
     * have one, so restoring the same backup twice changes nothing and nothing learned since is
     * lost. Like mergeFrom, it writes no change lines: save everything after.
     */
    fun mergeMax(other: PersonalDictionary) {
        for ((k, e) in other.unigrams) {
            val mine = unigrams.getOrPut(k) { Entry(e.word, 0) }
            if (e.count > mine.count) {
                total += e.count - mine.count
                mine.count = e.count
            }
        }
        for ((prev, m) in other.bigrams) {
            val mineMap = bigrams.getOrPut(prev) { HashMap() }
            for ((w, c) in m) {
                val old = mineMap[w]
                if (old == null) pairs++
                if (old == null || c > old) mineMap[w] = c
            }
        }
        kept.addAll(other.kept)
        shortcuts.putAll(other.shortcuts)
        if (unigrams.size > MAX_WORDS) prune()
        if (pairs > MAX_PAIRS) prunePairs()
        version++
    }

    companion object {
        const val MAX_WORDS = 20000
        const val MAX_PAIRS = 100000
        const val MAX_COUNT = 1000000
        const val SENTENCE_START = "\u0002"
        private const val HEADER_START = "# Thumbkey learned words"
        private const val HEADER = "$HEADER_START v1"

        /** The generation a saved copy's first line carries, or 0. */
        fun generationOf(text: String): Long {
            val first = text.removePrefix("\uFEFF").substringBefore('\n')
            if (!first.startsWith(HEADER_START)) return 0
            return first.substringAfter(" gen=", "").trim().toLongOrNull() ?: 0
        }

        private fun addCapped(
            a: Int,
            b: Int,
        ): Int = (a.toLong() + b).coerceAtMost(MAX_COUNT.toLong()).toInt()

        private fun escape(s: String) = s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n")

        private fun unescape(s: String): String {
            if (s.indexOf('\\') < 0) return s
            val sb = StringBuilder(s.length)
            var i = 0
            while (i < s.length) {
                val ch = s[i]
                if (ch == '\\' && i + 1 < s.length) {
                    when (s[i + 1]) {
                        't' -> sb.append('\t')
                        'n' -> sb.append('\n')
                        else -> sb.append(s[i + 1])
                    }
                    i += 2
                } else {
                    sb.append(ch)
                    i++
                }
            }
            return sb.toString()
        }
    }
}
