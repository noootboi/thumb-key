// Times the Kotlin engine typing a sentence letter by letter, like examples/bench.rs.
import com.dessalines.thumbkey.prediction.NeuralPredictor
import com.dessalines.thumbkey.prediction.PersonalDictionary
import com.dessalines.thumbkey.prediction.PredictionEngine
import com.dessalines.thumbkey.prediction.PredictionMode
import com.dessalines.thumbkey.prediction.TextContext
import com.dessalines.thumbkey.prediction.WordDictionary
import java.io.File

fun main(args: Array<String>) {
    val dir = File(args[0])
    val ai = args.getOrNull(1) == "ai"
    val t0 = System.nanoTime()
    val dict = File(dir, "words_en_au.txt").bufferedReader().use { WordDictionary.load(it) }
    val loadMs = (System.nanoTime() - t0) / 1e6
    val p = PersonalDictionary()
    for (i in 0 until 15000) p.learn(if (i % 3 == 0) "w${i % 97}" else null, "word${i}x", 1 + i % 7)
    val e =
        PredictionEngine(
            dict,
            p,
            PredictionEngine.readPairs(File(dir, "auto_replace.txt").readText()),
            PredictionEngine.readPairs(File(dir, "us_to_au.txt").readText()),
        )
    if (ai) {
        e.neural = File(dir, "nextword.bin").inputStream().use { NeuralPredictor.load(it) }
        e.mode = PredictionMode.AI
    }
    val sentence = "I definately want to recieve teh quikc brown fox tomorow helloiworld beautful"

    fun run(): Long {
        val t = System.nanoTime()
        for (i in 1..sentence.length) {
            val ctx = TextContext.parse(sentence.substring(0, i), true)
            e.suggest(ctx, 5)
            if (i < sentence.length && sentence[i] == ' ') e.correctionFor(ctx)
        }
        return System.nanoTime() - t
    }
    repeat(30) { run() }
    val times = (1..30).map { run() }.sorted()
    println("word list load: ${"%.1f".format(loadMs)} ms; per key: ${times[15] / sentence.length / 1000} us (median of 30)")
}
