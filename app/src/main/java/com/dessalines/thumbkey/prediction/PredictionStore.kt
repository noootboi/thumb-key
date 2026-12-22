package com.dessalines.thumbkey.prediction

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.dessalines.thumbkey.utils.TAG
import java.io.File
import java.io.Writer

/**
 * Holds the one prediction engine of the app's process, shared by the keyboard and the settings.
 * The word list loads once, on a background thread, the first time it's needed. The AI model
 * loads only while AI mode is on.
 *
 * The engine is only used on the main thread. Saving never runs there: each change to the learned
 * words goes to the background thread as one short line, which it applies to its own copy and
 * appends to a journal. Now and then that thread writes its copy out in full and empties the
 * journal. Nothing runs while the keyboard is idle.
 */
object PredictionStore {
    private val worker =
        java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "thumbkey-predictions").apply { priority = Thread.MIN_PRIORITY + 1 }
        }
    private val main = Handler(Looper.getMainLooper())

    var engine: PredictionEngine? = null
        private set

    private var loading = false
    private var neuralLoading = false
    private var neuralFailed = false
    private val waiting = ArrayList<() -> Unit>()

    private const val ASSETS = "predictions"

    // Learned words live in their own folder, which no backup or phone transfer takes
    private const val DIR = "learned"
    private const val SNAPSHOT = "learned_words.txt"
    private const val JOURNAL = "learned_words.journal"

    // The file earlier versions kept in the app's files folder
    private const val OLD_FILE = "learned_words.txt"

    // Writes the whole copy out after this many changes, or when the journal grows this big
    private const val COMPACT_CHANGES = 500
    private const val COMPACT_BYTES = 256 * 1024

    // Only the background thread touches these
    private var replica: PersonalDictionary? = null
    private var journal: Writer? = null
    private var journalChanges = 0
    private var journalBytes = 0L
    private var dir: File? = null

    /** Loads the engine if needed, then runs `onReady` on the main thread. */
    fun ensureLoaded(
        context: Context,
        onReady: () -> Unit = {},
    ) {
        val app = context.applicationContext
        engine?.let {
            configure(app, it, PredictionSettings(app))
            onReady()
            return
        }
        waiting.add(onReady)
        if (loading) return
        loading = true
        worker.execute {
            try {
                val assets = app.assets
                val dict = assets.open("$ASSETS/words_en_au.txt").bufferedReader().use { WordDictionary.load(it) }
                val apostrophes = PredictionEngine.readPairs(assets.open("$ASSETS/auto_replace.txt").bufferedReader().use { it.readText() })
                val usToAu = PredictionEngine.readPairs(assets.open("$ASSETS/us_to_au.txt").bufferedReader().use { it.readText() })
                val folder = File(app.filesDir, DIR).apply { mkdirs() }
                dir = folder
                val personal = readLearned(app.filesDir, folder)
                // The saving thread's own copy, built from what was just read
                val copy = PersonalDictionary()
                copy.load(personal.serialize(), merge = false)
                replica = copy
                compact()
                val e = PredictionEngine(dict, personal, apostrophes, usToAu)
                main.post {
                    personal.onChange = { line -> worker.execute { record(line) } }
                    engine = e
                    loading = false
                    configure(app, e, PredictionSettings(app))
                    val callbacks = waiting.toList()
                    waiting.clear()
                    callbacks.forEach { it() }
                }
            } catch (ex: Throwable) {
                Log.e(TAG, "Couldn't load the word list", ex)
                main.post {
                    loading = false
                    waiting.clear()
                }
            }
        }
    }

    // Reads the saved words and replays the journal after them. Moves the file earlier versions
    // kept into the folder.
    private fun readLearned(
        filesDir: File,
        folder: File,
    ): PersonalDictionary {
        val personal = PersonalDictionary()
        val snapshot = File(folder, SNAPSHOT)
        val old = File(filesDir, OLD_FILE)
        if (!snapshot.exists() && old.exists()) {
            if (!old.renameTo(snapshot)) old.copyTo(snapshot, overwrite = true).also { old.delete() }
        }
        File(filesDir, "$OLD_FILE.tmp").delete()
        if (snapshot.exists()) personal.load(snapshot.readText(), merge = false)
        val j = File(folder, JOURNAL)
        if (j.exists()) {
            j.forEachLine { line -> if (line.isNotEmpty()) personal.applyChange(line) }
        }
        personal.onChange = null
        return personal
    }

    // On the background thread: applies one change to the copy and appends it to the journal
    private fun record(line: String) {
        val copy = replica ?: return
        try {
            copy.applyChange(line)
            val w = journal ?: File(dir, JOURNAL).let { java.io.FileWriter(it, true).buffered() }.also { journal = it }
            w.write(line)
            w.write("\n")
            journalChanges++
            journalBytes += line.length + 1
            if (journalChanges >= COMPACT_CHANGES || journalBytes >= COMPACT_BYTES) compact()
        } catch (ex: Throwable) {
            Log.e(TAG, "Couldn't save a learned word", ex)
        }
    }

    // On the background thread: writes the copy out in full and empties the journal
    private fun compact() {
        val copy = replica ?: return
        val folder = dir ?: return
        try {
            journal?.close()
            journal = null
            val tmp = File(folder, "$SNAPSHOT.tmp")
            tmp.writeText(copy.serialize())
            if (!tmp.renameTo(File(folder, SNAPSHOT))) {
                Log.e(TAG, "Couldn't save the learned words")
                return
            }
            File(folder, JOURNAL).delete()
            journalChanges = 0
            journalBytes = 0
        } catch (ex: Throwable) {
            Log.e(TAG, "Couldn't save the learned words", ex)
        }
    }

    /** Applies the settings: the spelling, and loads or drops the AI model. */
    fun configure(
        context: Context,
        e: PredictionEngine,
        settings: PredictionSettings,
    ) {
        e.australian = settings.australian
        e.mode = settings.mode
        if (settings.mode == PredictionMode.AI) {
            if (e.neural == null && !neuralLoading && !neuralFailed) {
                neuralLoading = true
                val app = context.applicationContext
                worker.execute {
                    val model =
                        try {
                            app.assets.open("$ASSETS/nextword.bin").use { NeuralPredictor.load(it) }
                        } catch (ex: Throwable) {
                            Log.e(TAG, "Couldn't load the AI model", ex)
                            null
                        }
                    main.post {
                        neuralLoading = false
                        if (model == null) neuralFailed = true
                        if (e.mode == PredictionMode.AI) e.neural = model
                    }
                }
            }
        } else {
            // Frees the model's memory in light mode
            e.neural = null
        }
    }

    /**
     * Makes sure the changes so far reach the disk, as when the keyboard closes. Only the few
     * lines since the last time are written.
     */
    fun flush() {
        worker.execute {
            try {
                journal?.flush()
            } catch (ex: Throwable) {
                Log.e(TAG, "Couldn't save the learned words", ex)
            }
        }
    }

    /**
     * Saves the whole dictionary as it is now, after a change that didn't go through the journal,
     * like an import.
     */
    fun saveAll() {
        val e = engine ?: return
        val text = e.personal.serialize()
        worker.execute {
            val copy = PersonalDictionary()
            copy.load(text, merge = false)
            replica = copy
            compact()
        }
    }
}
