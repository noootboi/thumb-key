package com.dessalines.thumbkey.prediction

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import android.util.Log
import com.dessalines.thumbkey.BuildConfig
import com.dessalines.thumbkey.utils.TAG
import java.io.File
import java.io.Writer

/**
 * Holds the one prediction engine of the app's process, shared by the keyboard and the settings.
 * The word list loads once, on a background thread, the first time it's needed. The AI model
 * loads only while AI mode is on.
 *
 * The engine is only used on the main thread. Saving never runs there: each change to the learned
 * words goes to the background thread as one short line, appended to a journal. Now and then that
 * thread rebuilds the dictionary from the saved copy and the journal, writes it out whole and
 * starts a new journal. Each saved copy has a generation number, and a journal only counts with
 * the copy of its own generation, so a journal is never applied twice, even if the phone dies in
 * the middle of a save. Nothing runs while the keyboard is idle.
 */
object PredictionStore {
    private val worker =
        java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "thumbkey-predictions").apply { priority = Thread.MIN_PRIORITY + 1 }
        }
    private val main = Handler(Looper.getMainLooper())

    var engine: PredictionCore? = null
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

    // Writes everything out after this many changes, or when the journal grows this big
    private const val COMPACT_CHANGES = 500
    private const val COMPACT_BYTES = 256 * 1024

    // Only the background thread touches these
    private var journal: Writer? = null
    private var journalChanges = 0
    private var journalBytes = 0L
    private var generation = 0L
    private var dir: File? = null

    // False when the saved words couldn't be read: nothing is written over them then
    private var savingAllowed = true

    /** False when the learned words saved on the phone couldn't be read, so none are loaded. */
    val learnedWordsRead: Boolean get() = savingAllowed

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
                val words = assets.open("$ASSETS/words_en_au.txt").use { it.readBytes() }
                val apostrophes = assets.open("$ASSETS/auto_replace.txt").use { it.readBytes() }
                val usToAu = assets.open("$ASSETS/us_to_au.txt").use { it.readBytes() }
                val personal =
                    try {
                        readLearned(app.filesDir)
                    } catch (ex: Throwable) {
                        // The words can't be read; typing still works, but nothing overwrites them
                        Log.e(TAG, "Couldn't read the learned words", ex)
                        savingAllowed = false
                        PersonalDictionary()
                    }
                // The Rust engine where the phone has its library, the Kotlin one otherwise
                val rust =
                    if (BuildConfig.RUST_ENGINE) {
                        try {
                            RustEngine.create(words, apostrophes, usToAu, personal)
                        } catch (ex: Throwable) {
                            Log.e(TAG, "The Rust engine didn't start", ex)
                            null
                        }
                    } else {
                        null
                    }
                val e: PredictionCore = rust ?: kotlinEngine(words, apostrophes, usToAu, personal)
                EngineTiming.engine = if (rust != null) "Rust" else "Kotlin"
                Log.i(TAG, "Prediction engine: ${EngineTiming.engine}")
                main.post {
                    personal.onChange = { line ->
                        rust?.applyChange(line)
                        worker.execute { record(line) }
                    }
                    rust?.onBroken = { fallBackToKotlin(app, personal) }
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

    private fun kotlinEngine(
        words: ByteArray,
        apostrophes: ByteArray,
        usToAu: ByteArray,
        personal: PersonalDictionary,
    ) = PredictionEngine(
        WordDictionary.load(String(words, Charsets.UTF_8).reader().buffered()),
        personal,
        PredictionEngine.readPairs(String(apostrophes, Charsets.UTF_8)),
        PredictionEngine.readPairs(String(usToAu, Charsets.UTF_8)),
    )

    // On the main thread, if the Rust engine fails: the Kotlin engine takes over with the same
    // learned words, which were always the Kotlin ones, so nothing is lost
    private fun fallBackToKotlin(
        app: Context,
        personal: PersonalDictionary,
    ) {
        Log.e(TAG, "The Rust engine failed; switching to the Kotlin one")
        personal.onChange = { line -> worker.execute { record(line) } }
        worker.execute {
            try {
                val assets = app.assets
                val e =
                    kotlinEngine(
                        assets.open("$ASSETS/words_en_au.txt").use { it.readBytes() },
                        assets.open("$ASSETS/auto_replace.txt").use { it.readBytes() },
                        assets.open("$ASSETS/us_to_au.txt").use { it.readBytes() },
                        personal,
                    )
                main.post {
                    engine = e
                    EngineTiming.engine = "Kotlin"
                    configure(app, e, PredictionSettings(app))
                }
            } catch (ex: Throwable) {
                Log.e(TAG, "Couldn't load the Kotlin engine", ex)
            }
        }
    }

    // On the background thread: reads the saved copy and the journal of the same generation.
    // Moves the file earlier versions kept into the folder.
    private fun readLearned(filesDir: File): PersonalDictionary {
        val folder = File(filesDir, DIR).apply { mkdirs() }
        dir = folder
        val snapshot = File(folder, SNAPSHOT)
        val old = File(filesDir, OLD_FILE)
        if (!snapshot.exists() && old.exists()) {
            if (!old.renameTo(snapshot)) {
                old.copyTo(snapshot, overwrite = true)
                old.delete()
            }
        }
        File(filesDir, "$OLD_FILE.tmp").delete()
        val personal = readCopy(folder)
        // Keeps appending to the journal that's there
        val j = File(folder, JOURNAL)
        if (j.exists() && journalGeneration(j) == generation) {
            journalBytes = j.length()
            journalChanges = (journalBytes / 24).toInt()
            // A line cut short by a power cut gets its own line, so the next one isn't joined to it
            val last =
                java.io.RandomAccessFile(j, "r").use { f ->
                    if (f.length() >
                        0
                    ) {
                        f.seek(f.length() - 1).let { f.read() }
                    } else {
                        '\n'.code
                    }
                }
            if (last != '\n'.code) j.appendText("\n")
        } else {
            startJournal(folder)
        }
        return personal
    }

    // The saved copy with its journal replayed, and the copy's generation in `generation`
    private fun readCopy(folder: File): PersonalDictionary {
        val personal = PersonalDictionary()
        val snapshot = AtomicFile(File(folder, SNAPSHOT))
        // Reading through AtomicFile also restores the copy a save stopped half way left behind
        val bytes =
            try {
                snapshot.readFully()
            } catch (_: java.io.FileNotFoundException) {
                null
            }
        if (bytes != null) {
            val text = String(bytes, Charsets.UTF_8)
            if (personal.load(text, merge = false) < 0) {
                // Unreadable: kept aside, never overwritten
                snapshot.baseFile.renameTo(File(folder, "$SNAPSHOT.corrupt"))
                Log.e(TAG, "The learned words file was unreadable; kept as $SNAPSHOT.corrupt")
                generation = 0
            } else {
                generation = PersonalDictionary.generationOf(text)
            }
        } else {
            generation = 0
        }
        val j = File(folder, JOURNAL)
        if (j.exists() && journalGeneration(j) == generation) {
            j.useLines { lines -> lines.drop(1).forEach { if (it.isNotEmpty()) personal.applyChange(it) } }
        }
        personal.onChange = null
        return personal
    }

    // The generation a journal's first line names, or -1
    private fun journalGeneration(j: File): Long {
        val first = j.bufferedReader().use { it.readLine() } ?: return -1
        return if (first.startsWith("G\t")) first.substring(2).trim().toLongOrNull() ?: -1 else -1
    }

    // On the background thread: an empty journal for the current generation
    private fun startJournal(folder: File) {
        journal?.close()
        journal = null
        File(folder, JOURNAL).writeText("G\t$generation\n")
        journalChanges = 0
        journalBytes = 0
    }

    // On the background thread: appends one change to the journal
    private fun record(line: String) {
        if (!savingAllowed) return
        val folder = dir ?: return
        try {
            val w =
                journal ?: java.io
                    .FileWriter(File(folder, JOURNAL), true)
                    .buffered()
                    .also { journal = it }
            w.write(line)
            w.write("\n")
            // One small write per word, so a closed app loses nothing
            w.flush()
            journalChanges++
            journalBytes += line.length + 1
            if (journalChanges >= COMPACT_CHANGES || journalBytes >= COMPACT_BYTES) compact()
        } catch (ex: Throwable) {
            Log.e(TAG, "Couldn't save a learned word", ex)
        }
    }

    // On the background thread: rebuilds the dictionary from the copy and the journal, writes it
    // out as the next generation, then starts a new journal
    private fun compact() {
        val folder = dir ?: return
        try {
            journal?.close()
            journal = null
            val whole = readCopy(folder)
            writeCopy(folder, whole.serialize(generation + 1))
        } catch (ex: Throwable) {
            Log.e(TAG, "Couldn't save the learned words", ex)
            // Tries again after as many changes again, not on every word
            journalChanges = 0
            journalBytes = 0
        }
    }

    // On the background thread: writes a saved copy, synced to the disk before it replaces the
    // old one, and starts its journal
    // Answers whether the new copy took the old one's place
    private fun writeCopy(
        folder: File,
        text: String,
    ): Boolean {
        val file = AtomicFile(File(folder, SNAPSHOT))
        val out = file.startWrite()
        try {
            out.write(text.toByteArray(Charsets.UTF_8))
            file.finishWrite(out)
        } catch (ex: Throwable) {
            file.failWrite(out)
            throw ex
        }
        // AtomicFile only logs a failed rename, so the copy is read back before the old journal goes
        val wanted = PersonalDictionary.generationOf(text)
        val written = File(folder, SNAPSHOT).bufferedReader().use { it.readLine() } ?: ""
        if (PersonalDictionary.generationOf(written) != wanted) {
            Log.e(TAG, "The learned words copy wasn't replaced; keeping the journal")
            return false
        }
        generation = wanted
        // The old journal names the old generation, so even if this stops here it's never replayed
        startJournal(folder)
        return true
    }

    /** Applies the settings: the spelling, and loads or drops the AI model. */
    fun configure(
        context: Context,
        e: PredictionCore,
        settings: PredictionSettings,
    ) {
        e.australian = settings.australian
        e.mode = settings.mode
        if (settings.mode == PredictionMode.AI) {
            if (!e.hasModel && !neuralLoading && !neuralFailed) {
                neuralLoading = true
                val app = context.applicationContext
                worker.execute {
                    val model =
                        try {
                            e.parseModel(app.assets.open("$ASSETS/nextword.bin").use { it.readBytes() })
                        } catch (ex: Throwable) {
                            Log.e(TAG, "Couldn't load the AI model", ex)
                            null
                        }
                    main.post {
                        neuralLoading = false
                        if (model == null) neuralFailed = true
                        e.setModel(model)
                        // Light mode was chosen while it loaded
                        if (e.mode != PredictionMode.AI) e.setModel(null)
                    }
                }
            }
        } else if (e.hasModel) {
            // Frees the model's memory in light mode
            e.setModel(null)
        }
    }

    /** Nothing to do: each change reaches the disk as it's made. Kept for the callers. */
    fun flush() {}

    /**
     * Saves the whole dictionary as it is now, after a change that didn't go through the journal,
     * like an import. Returns the save on the background thread, which answers true once the
     * words are saved, to wait for when the app is about to restart; or null if they can't be.
     */
    fun saveAll(): java.util.concurrent.Future<Boolean>? {
        val e = engine ?: return null
        val text = e.personal.serialize()
        // The Rust engine's copy of the learned words takes the change too
        (e as? RustEngine)?.loadPersonal(text)
        if (!savingAllowed) return null
        return worker.submit<Boolean> {
            val folder = dir ?: return@submit false
            try {
                journal?.close()
                journal = null
                val copy = PersonalDictionary()
                copy.load(text, merge = false)
                writeCopy(folder, copy.serialize(generation + 1))
            } catch (ex: Throwable) {
                Log.e(TAG, "Couldn't save the learned words", ex)
                false
            }
        }
    }
}
