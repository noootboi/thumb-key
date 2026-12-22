use std::time::Instant;
use thumbkey_predict::dict::WordDictionary;
fn main() {
    let dir = std::env::args().nth(1).unwrap();
    let d =
        WordDictionary::load(&std::fs::read_to_string(format!("{dir}/words_en_au.txt")).unwrap());
    let words = [
        "definately",
        "recieve",
        "quikc",
        "tomorow",
        "helloiworld",
        "beautful",
        "teh",
        "brwon",
    ];
    for _ in 0..200 {
        for w in words {
            d.near_matches(w, 2);
        }
    }
    let t = Instant::now();
    for _ in 0..1000 {
        for w in words {
            std::hint::black_box(d.near_matches(w, if w.len() <= 4 { 1 } else { 2 }));
        }
    }
    println!("near: {} us per search", t.elapsed().as_micros() / 8000);
    let t = Instant::now();
    for _ in 0..10000 {
        for w in words {
            std::hint::black_box(d.completions(&w[..3], 12));
        }
    }
    println!("completions: {} ns", t.elapsed().as_nanos() / 80000);
}
