package com.dessalines.thumbkey.prediction

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * The fork's part of a settings backup. Thumbkey's backup is a zip of its settings database; the
 * fork adds its own files to the same zip, in a folder of their own, so one backup holds the
 * settings, the learned words and shortcuts, and the fork's other settings. A backup made by
 * Thumbkey, or by an earlier fork, has no such folder and imports as before; the database part
 * is handed on unchanged either way.
 */
object BackupZip {
    const val FOLDER = "thumbkey-fork/"
    const val LEARNED = FOLDER + "learned_words.txt"
    const val SETTINGS = FOLDER + "settings.txt"

    // The fork's files are far smaller than this, and the whole backup than the second; anything
    // bigger isn't a backup. The settings database itself can be large (clipboard history), so it
    // is streamed through, only counted against the total
    private const val MAX_FORK_FILE = 8 * 1024 * 1024
    private const val MAX_TOTAL = 512L * 1024 * 1024

    /** Copies the database backup `db` to `out` with the fork's `extras` added, and closes `out`. */
    fun merge(
        db: InputStream,
        out: OutputStream,
        extras: Map<String, ByteArray>,
    ) {
        ZipOutputStream(out).use { zip ->
            ZipInputStream(db).use { input ->
                while (true) {
                    val e = input.nextEntry ?: break
                    // An older backup's fork files are replaced by the new ones
                    if (e.name.startsWith(FOLDER)) continue
                    zip.putNextEntry(ZipEntry(e.name))
                    input.copyTo(zip)
                    zip.closeEntry()
                }
            }
            for ((name, bytes) in extras) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }

    /**
     * Splits a backup: writes the database part to `dbOut` as a zip of its own, closing it, and
     * returns the fork's files by name. Throws if the backup is too big to be one.
     */
    fun split(
        input: InputStream,
        dbOut: OutputStream,
    ): Map<String, ByteArray> {
        val extras = HashMap<String, ByteArray>()
        var total = 0L
        ZipOutputStream(dbOut).use { zip ->
            ZipInputStream(input).use { z ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val e = z.nextEntry ?: break
                    if (e.name.startsWith(FOLDER)) {
                        val bytes = readLimited(z, MAX_FORK_FILE) ?: throw IllegalArgumentException("A file in the backup is too big")
                        total += bytes.size
                        extras[e.name] = bytes
                    } else {
                        zip.putNextEntry(ZipEntry(e.name))
                        while (true) {
                            val n = z.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > MAX_TOTAL) throw IllegalArgumentException("The backup is too big")
                            zip.write(buf, 0, n)
                        }
                        zip.closeEntry()
                    }
                    if (total > MAX_TOTAL) throw IllegalArgumentException("The backup is too big")
                }
            }
        }
        return extras
    }

    private fun readLimited(
        input: InputStream,
        max: Int,
    ): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > max) return null
        }
        return out.toByteArray()
    }

    /**
     * The fork's settings files as text: one line per setting, `file<TAB>type<TAB>key<TAB>value`,
     * with tabs, new lines and backslashes escaped. Types: b, i, l, f, s, and S for a set of
     * strings, whose items are separated by U+001F.
     */
    fun encodeSettings(files: Map<String, Map<String, Any?>>): String =
        buildString {
            append("# Thumbkey fork settings v1\n")
            for ((file, values) in files.toSortedMap()) {
                for ((key, v) in values.toSortedMap()) {
                    val (type, text) =
                        when (v) {
                            is Boolean -> "b" to v.toString()
                            is Int -> "i" to v.toString()
                            is Long -> "l" to v.toString()
                            is Float -> "f" to v.toString()
                            is String -> "s" to v
                            is Set<*> -> "S" to v.filterIsInstance<String>().sorted().joinToString(SET_SEP)
                            else -> continue
                        }
                    append(escape(file)).append('\t').append(type).append('\t')
                    append(escape(key)).append('\t').append(escape(text)).append('\n')
                }
            }
        }

    /** Reads what encodeSettings wrote, keeping only `files` listed. Unreadable lines are skipped. */
    fun decodeSettings(
        text: String,
        files: Set<String>,
    ): Map<String, Map<String, Any>> {
        val out = HashMap<String, HashMap<String, Any>>()
        for (line in text.lineSequence()) {
            if (line.isEmpty() || line.startsWith("#")) continue
            val f = line.split('\t')
            if (f.size != 4) continue
            val file = unescape(f[0])
            if (file !in files) continue
            val key = unescape(f[2])
            val raw = unescape(f[3])
            val value: Any =
                when (f[1]) {
                    "b" -> raw.toBooleanStrictOrNull()
                    "i" -> raw.toIntOrNull()
                    "l" -> raw.toLongOrNull()
                    "f" -> raw.toFloatOrNull()
                    "s" -> raw
                    "S" -> if (raw.isEmpty()) emptySet() else raw.split(SET_SEP).toSet()
                    else -> null
                } ?: continue
            out.getOrPut(file) { HashMap() }[key] = value
        }
        return out
    }

    private const val SET_SEP = "\u001f"

    private fun escape(s: String) =
        s
            .replace("\\", "\\\\")
            .replace("\t", "\\t")
            .replace("\n", "\\n")
            .replace("\r", "\\r")

    private fun unescape(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    't' -> sb.append('\t')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    else -> sb.append(s[i + 1])
                }
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }
}
