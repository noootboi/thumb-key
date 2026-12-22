//! Reads queries on stdin and prints the engine's answers, one line each, in the same format as
//! the Kotlin harness (rust/parity/Parity.kt), so the two can be compared line by line.
//! Usage: parity <assets dir> < queries.txt
//! Lines: a journal change (L, U, K, F, S, C), "CFG<TAB>ai<TAB>australian" (0 or 1 each),
//! "MODEL" to load the AI model, or "Q<TAB>text before the cursor".

use std::io::{BufRead, Write};
use thumbkey_predict::dict::WordDictionary;
use thumbkey_predict::engine::{Engine, Kind, Suggestion};
use thumbkey_predict::neural::NeuralPredictor;
use thumbkey_predict::personal::PersonalDictionary;
use thumbkey_predict::text::TextContext;
use thumbkey_predict::util::read_pairs;

fn fmt(v: &[Suggestion]) -> String {
    v.iter()
        .map(|s| {
            let k = match s.kind {
                Kind::Ending => 'E',
                Kind::Typed => 'T',
                Kind::Word => 'W',
                Kind::Shortcut => 'S',
            };
            format!("{}{}{}", k, if s.auto_correct { "*" } else { "" }, s.text)
        })
        .collect::<Vec<_>>()
        .join("|")
}

fn main() {
    let dir = std::env::args().nth(1).expect("assets dir");
    let read = |f: &str| std::fs::read_to_string(format!("{dir}/{f}")).unwrap();
    let mut e = Engine::new(
        WordDictionary::load(&read("words_en_au.txt")),
        PersonalDictionary::new(),
        read_pairs(&read("auto_replace.txt")),
        read_pairs(&read("us_to_au.txt")),
    );
    let stdin = std::io::stdin();
    let out = std::io::stdout();
    let mut out = out.lock();
    for line in stdin.lock().lines() {
        let line = line.unwrap();
        if let Some(q) = line.strip_prefix("Q\t") {
            let ctx = TextContext::parse(&q.replace("\\n", "\n"), true);
            let s = e.suggest(&ctx, 5);
            let c = e.correction_for(&ctx);
            let sc = e
                .shortcut_at(&ctx)
                .map(|(t, n)| format!("{n}:{t}"))
                .unwrap_or_default();
            let ends = c
                .as_ref()
                .map(|w| fmt(&e.endings_for(&ctx, w, 3)))
                .unwrap_or_default();
            writeln!(
                out,
                "{}\tS={}\tC={}\tK={}\tE={}",
                q,
                fmt(&s),
                c.unwrap_or_default(),
                sc,
                ends
            )
            .unwrap();
        } else if let Some(c) = line.strip_prefix("CFG\t") {
            let f: Vec<&str> = c.split('\t').collect();
            e.ai = f[0] == "1";
            e.australian = f[1] == "1";
        } else if line == "MODEL" {
            let bytes = std::fs::read(format!("{dir}/nextword.bin")).unwrap();
            e.set_model(Some(NeuralPredictor::load(&bytes).unwrap()));
        } else if !line.is_empty() {
            e.personal.apply_change(&line);
        }
    }
}
