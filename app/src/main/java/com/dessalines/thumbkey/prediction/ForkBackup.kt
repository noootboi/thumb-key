package com.dessalines.thumbkey.prediction

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Settings backups with the fork's part in them: Thumbkey's settings database, written and read
 * by its own backup code, plus the learned words and shortcuts and the fork's own settings (the
 * suggestion row, the number row, the side offset and the positions the move key cycles through).
 * See BackupZip for the file's layout.
 */
object ForkBackup {
    // The fork's settings files, kept apart from Thumbkey's database
    private val PREF_FILES = setOf("predictions", "fork_settings")

    /** Writes a backup to `uri`; `writeDb` writes Thumbkey's part to the file it's given. */
    suspend fun export(
        context: Context,
        uri: Uri,
        writeDb: (Uri) -> Result<*>,
    ): Result<Unit> =
        runCatching {
            val app = context.applicationContext
            val tmp = File(app.cacheDir, "settings-backup.zip")
            try {
                withContext(Dispatchers.IO) { writeDb(Uri.fromFile(tmp)).getOrThrow() }
                // A backup without the learned words would lose them on restore, so it fails instead
                val learned =
                    withContext(Dispatchers.Main) {
                        engine(app)?.takeIf { PredictionStore.learnedWordsRead }?.personal?.serialize()
                    } ?: error("The learned words couldn't be read")
                val settings =
                    BackupZip.encodeSettings(
                        PREF_FILES.associateWith { app.getSharedPreferences(it, Context.MODE_PRIVATE).all },
                    )
                val extras = LinkedHashMap<String, ByteArray>()
                extras[BackupZip.LEARNED] = learned.toByteArray()
                extras[BackupZip.SETTINGS] = settings.toByteArray()
                withContext(Dispatchers.IO) {
                    FileInputStream(tmp).use { input ->
                        val out = app.contentResolver.openOutputStream(uri) ?: error("Couldn't open the backup file")
                        out.use { BackupZip.merge(input, it, extras) }
                    }
                }
            } finally {
                tmp.delete()
            }
        }

    /**
     * Restores a backup from `uri`: the fork's settings and learned words first, saved before
     * `readDb` restores Thumbkey's part from the file it's given, since that restarts the app.
     * Learned words are merged with the ones on the phone, keeping the larger count of each.
     */
    suspend fun import(
        context: Context,
        uri: Uri,
        readDb: (Uri) -> Result<*>,
    ): Result<Unit> =
        runCatching {
            // Carried through even if the screen closes, so a restore isn't left half done
            withContext(NonCancellable) { restore(context.applicationContext, uri, readDb) }
        }

    private suspend fun restore(
        app: Context,
        uri: Uri,
        readDb: (Uri) -> Result<*>,
    ) {
        val tmp = File(app.cacheDir, "settings-restore.zip")
        try {
            val extras =
                withContext(Dispatchers.IO) {
                    val input = app.contentResolver.openInputStream(uri) ?: error("Couldn't open the backup file")
                    input.use { i -> FileOutputStream(tmp).use { BackupZip.split(i, it) } }
                }
            extras[BackupZip.LEARNED]?.let { bytes ->
                val read =
                    withContext(Dispatchers.Default) {
                        PersonalDictionary().takeIf { it.load(bytes.decodeToString(), merge = false) >= 0 }
                    }
                        ?: error("The learned words in the backup couldn't be read")
                val save =
                    withContext(Dispatchers.Main) {
                        val e = engine(app) ?: error("The learned words on the phone couldn't be read")
                        e.personal.mergeMax(read)
                        PredictionStore.saveAll()
                    }
                // Saved before the app restarts, or the restore stops here
                val saved = withContext(Dispatchers.IO) { save?.get(30, TimeUnit.SECONDS) }
                if (saved != true) error("The learned words couldn't be saved")
            }
            // The fork's settings after the words, so a restore that stops at the words changes
            // nothing
            extras[BackupZip.SETTINGS]?.let { applySettings(app, it.decodeToString()) }
            withContext(Dispatchers.IO) { readDb(Uri.fromFile(tmp)).getOrThrow() }
        } finally {
            tmp.delete()
        }
    }

    private fun applySettings(
        app: Context,
        text: String,
    ) {
        for ((file, values) in BackupZip.decodeSettings(text, PREF_FILES)) {
            val edit = app.getSharedPreferences(file, Context.MODE_PRIVATE).edit()
            for ((key, v) in values) {
                @Suppress("UNCHECKED_CAST")
                when (v) {
                    is Boolean -> edit.putBoolean(key, v)
                    is Int -> edit.putInt(key, v)
                    is Long -> edit.putLong(key, v)
                    is Float -> edit.putFloat(key, v)
                    is String -> edit.putString(key, v)
                    is Set<*> -> edit.putStringSet(key, v as Set<String>)
                }
            }
            // Written now: the app restarts once the settings database is restored
            edit.commit()
        }
    }

    // On the main thread: the engine, loaded if it wasn't, or null if it can't be
    private suspend fun engine(app: Context): PredictionCore? =
        PredictionStore.engine ?: withTimeoutOrNull(20_000) {
            suspendCancellableCoroutine { c -> PredictionStore.ensureLoaded(app) { if (c.isActive) c.resume(PredictionStore.engine) } }
        }
}
