// The Kotlin side of the parity check: the same queries as examples/parity.rs, the same output.
import com.dessalines.thumbkey.prediction.NeuralPredictor
import com.dessalines.thumbkey.prediction.PersonalDictionary
import com.dessalines.thumbkey.prediction.PredictionEngine
import com.dessalines.thumbkey.prediction.PredictionMode
import com.dessalines.thumbkey.prediction.Suggestion
import com.dessalines.thumbkey.prediction.SuggestionKind
import com.dessalines.thumbkey.prediction.TextContext
import com.dessalines.thumbkey.prediction.WordDictionary
import java.io.File

fun fmt(v: List<Suggestion>): String =
    v.joinToString("|") {
        val k =
            when (it.kind) {
                SuggestionKind.ENDING -> 'E'
                SuggestionKind.TYPED -> 'T'
                SuggestionKind.WORD -> 'W'
                SuggestionKind.SHORTCUT -> 'S'
            }
        "$k${if (it.autoCorrect) "*" else ""}${it.text}"
    }

fun main(args: Array<String>) {
    val dir = File(args[0])
    val personal = PersonalDictionary()
    val e =
        PredictionEngine(
            File(dir, "words_en_au.txt").bufferedReader().use { WordDictionary.load(it) },
            personal,
            PredictionEngine.readPairs(File(dir, "auto_replace.txt").readText()),
            PredictionEngine.readPairs(File(dir, "us_to_au.txt").readText()),
        )
    val out = System.out.bufferedWriter()
    generateSequence(::readLine).forEach { line ->
        when {
            line.startsWith("Q\t") -> {
                val q = line.substring(2)
                val ctx = TextContext.parse(q.replace("\\n", "\n"), true)
                val s = e.suggest(ctx, 5)
                val c = e.correctionFor(ctx)
                val sc = e.shortcutAt(ctx)?.let { "${it.second}:${it.first}" } ?: ""
                val ends = c?.let { fmt(e.endingsFor(ctx, it, 3)) } ?: ""
                out.write("$q\tS=${fmt(s)}\tC=${c ?: ""}\tK=$sc\tE=$ends\n")
            }
            line.startsWith("CFG\t") -> {
                val f = line.substring(4).split('\t')
                e.mode = if (f[0] == "1") PredictionMode.AI else PredictionMode.LIGHT
                e.australian = f[1] == "1"
            }
            line == "MODEL" -> e.neural = File(dir, "nextword.bin").inputStream().use { NeuralPredictor.load(it) }
            line.isNotEmpty() -> personal.applyChange(line)
        }
    }
    out.flush()
}
