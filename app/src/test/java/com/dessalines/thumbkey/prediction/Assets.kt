package com.dessalines.thumbkey.prediction

import java.io.File

// The bundled word lists, read from the source tree. Gradle runs unit tests in the app folder;
// THUMBKEY_ASSETS can point elsewhere.
object Assets {
    private val dir: File by lazy {
        val env = System.getenv("THUMBKEY_ASSETS")
        listOfNotNull(env, "src/main/assets/predictions", "app/src/main/assets/predictions")
            .map { File(it) }
            .first { File(it, "words_en_au.txt").exists() }
    }

    val dict: WordDictionary by lazy { File(dir, "words_en_au.txt").bufferedReader().use { WordDictionary.load(it) } }
    val apostrophes by lazy { PredictionEngine.readPairs(File(dir, "auto_replace.txt").readText()) }
    val usToAu by lazy { PredictionEngine.readPairs(File(dir, "us_to_au.txt").readText()) }
    val model: NeuralPredictor by lazy { File(dir, "nextword.bin").inputStream().use { NeuralPredictor.load(it) } }

    fun engine(personal: PersonalDictionary = PersonalDictionary()) = PredictionEngine(dict, personal, apostrophes, usToAu)

    fun ctx(s: String) = TextContext.parse(s, complete = true)
}
