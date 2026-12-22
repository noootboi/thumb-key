//! Times the engine typing a sentence letter by letter, as rust/parity/Bench.kt does for Kotlin:
//! a suggestion row on every key, and a correction on every space, with 15,000 learned words.
//! Usage: bench <assets dir> [ai]

use std::time::Instant;
use thumbkey_predict::dict::WordDictionary;
use thumbkey_predict::engine::Engine;
use thumbkey_predict::neural::NeuralPredictor;
use thumbkey_predict::personal::PersonalDictionary;
use thumbkey_predict::text::TextContext;
use thumbkey_predict::util::read_pairs;

fn main() {
    let dir = std::env::args().nth(1).expect("assets dir");
    let ai = std::env::args().nth(2).as_deref() == Some("ai");
    let read = |f: &str| std::fs::read_to_string(format!("{dir}/{f}")).unwrap();
    let t0 = Instant::now();
    let dict = WordDictionary::load(&read("words_en_au.txt"));
    let load_ms = t0.elapsed().as_secs_f64() * 1000.0;
    let mut p = PersonalDictionary::new();
    for i in 0..15000 {
        let prev = format!("w{}", i % 97);
        p.learn(
            if i % 3 == 0 {
                Some(prev.as_str())
            } else {
                None
            },
            &format!("word{i}x"),
            1 + i % 7,
        );
    }
    let mut e = Engine::new(
        dict,
        p,
        read_pairs(&read("auto_replace.txt")),
        read_pairs(&read("us_to_au.txt")),
    );
    if ai {
        e.set_model(Some(
            NeuralPredictor::load(&std::fs::read(format!("{dir}/nextword.bin")).unwrap()).unwrap(),
        ));
        e.ai = true;
    }
    let sentence: Vec<char> =
        "I definately want to recieve teh quikc brown fox tomorow helloiworld beautful"
            .chars()
            .collect();
    let mut run = || {
        let t = Instant::now();
        for i in 1..=sentence.len() {
            let before: String = sentence[..i].iter().collect();
            let ctx = TextContext::parse(&before, true);
            e.suggest(&ctx, 5);
            if i < sentence.len() && sentence[i] == ' ' {
                e.correction_for(&ctx);
            }
        }
        t.elapsed().as_nanos()
    };
    for _ in 0..30 {
        run();
    }
    let mut times: Vec<u128> = (0..30).map(|_| run()).collect();
    times.sort();
    println!(
        "word list load: {load_ms:.1} ms; per key: {} us (median of 30)",
        times[15] / sentence.len() as u128 / 1000
    );
}
