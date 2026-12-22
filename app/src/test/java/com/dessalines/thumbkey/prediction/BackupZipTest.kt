package com.dessalines.thumbkey.prediction

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class BackupZipTest {
    // A zip like Thumbkey's backup: its settings database files
    private fun dbZip(): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, text) in listOf("thumbkey" to "SQLite format 3 ...", "thumbkey-wal" to "wal")) {
                z.putNextEntry(ZipEntry(name))
                z.write(text.toByteArray())
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun entries(zip: ByteArray): Map<String, ByteArray> {
        val m = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(zip)).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                m[e.name] = z.readBytes()
            }
        }
        return m
    }

    @Test fun backupRoundTrip() {
        val extras = mapOf(BackupZip.LEARNED to "words".toByteArray(), BackupZip.SETTINGS to "s".toByteArray())
        val merged = ByteArrayOutputStream()
        BackupZip.merge(ByteArrayInputStream(dbZip()), merged, extras)
        val dbOut = ByteArrayOutputStream()
        val back = BackupZip.split(ByteArrayInputStream(merged.toByteArray()), dbOut)
        assertEquals(extras.keys, back.keys)
        assertArrayEquals("words".toByteArray(), back[BackupZip.LEARNED])
        // The database part is handed on as it was
        val db = entries(dbOut.toByteArray())
        assertEquals(listOf("thumbkey", "thumbkey-wal"), db.keys.toList())
        assertArrayEquals("SQLite format 3 ...".toByteArray(), db["thumbkey"])
    }

    @Test fun anOldBackupHasNoForkPart() {
        val dbOut = ByteArrayOutputStream()
        val back = BackupZip.split(ByteArrayInputStream(dbZip()), dbOut)
        assertTrue(back.isEmpty())
        assertEquals(setOf("thumbkey", "thumbkey-wal"), entries(dbOut.toByteArray()).keys)
    }

    @Test fun settingsRoundTrip() {
        val files =
            mapOf(
                "predictions" to mapOf("enabled" to true, "bar_height" to 40, "mode" to "LIGHT\tx\ny\\z"),
                "fork_settings" to mapOf("cycle_positions" to setOf("Center", "Dual"), "side_offset" to 24, "f" to 1.5f, "l" to 7L),
                "other" to mapOf("x" to 1),
            )
        val text = BackupZip.encodeSettings(files)
        val back = BackupZip.decodeSettings(text, setOf("predictions", "fork_settings"))
        assertEquals(files["predictions"], back["predictions"])
        assertEquals(files["fork_settings"], back["fork_settings"])
        assertTrue("other" !in back)
    }

    @Test fun restoringTwiceKeepsCounts() {
        val backup = PersonalDictionary()
        backup.learn(null, "good", 3)
        backup.learn("good", "morning", 3)
        backup.setShortcut("addr", "1 Main St")
        val phone = PersonalDictionary()
        phone.learn(null, "morning", 5)
        phone.mergeMax(backup)
        phone.mergeMax(backup)
        assertEquals(5, phone.count("morning"))
        assertEquals(3, phone.count("good"))
        assertEquals(3, phone.pairCount("good", "morning"))
        assertEquals("1 Main St", phone.shortcuts["addr"])
    }
}
