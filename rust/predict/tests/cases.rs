//! The language-neutral cases in app/src/test/resources/engine_cases.tsv, which the Kotlin engine
//! passes too (EngineCasesTest.kt).

use thumbkey_predict::dict::WordDictionary;
use thumbkey_predict::engine::Engine;
use thumbkey_predict::personal::PersonalDictionary;
use thumbkey_predict::text::TextContext;
use thumbkey_predict::util::read_pairs;

const ROOT: &str = concat!(env!("CARGO_MANIFEST_DIR"), "/../..");

fn engine() -> Engine {
    let read = |f: &str| {
        std::fs::read_to_string(format!("{ROOT}/app/src/main/assets/predictions/{f}")).unwrap()
    };
    Engine::new(
        WordDictionary::load(&read("words_en_au.txt")),
        PersonalDictionary::new(),
        read_pairs(&read("auto_replace.txt")),
        read_pairs(&read("us_to_au.txt")),
    )
}

#[test]
fn engine_cases() {
    let text =
        std::fs::read_to_string(format!("{ROOT}/app/src/test/resources/engine_cases.tsv")).unwrap();
    let mut failures = Vec::new();
    let mut count = 0;
    for line in text.lines() {
        if line.trim().is_empty() || line.starts_with('#') {
            continue;
        }
        let f: Vec<&str> = line.split('\t').collect();
        let (check, input, expected) = (f[0], f[1], f[2]);
        let mut e = engine();
        let ctx = TextContext::parse(input, true);
        let got = match check {
            "correct" => e.correction_for(&ctx).unwrap_or_else(|| "-".into()),
            "australian-off-correct" => {
                e.australian = false;
                e.correction_for(&ctx).unwrap_or_else(|| "-".into())
            }
            "top" => e
                .suggest(&ctx, 3)
                .first()
                .map(|s| s.text.clone())
                .unwrap_or_else(|| "-".into()),
            other => format!("unknown check {other}"),
        };
        count += 1;
        if got != expected {
            failures.push(format!(
                "{check} '{input}': got '{got}', expected '{expected}'"
            ));
        }
    }
    assert!(count > 0);
    assert!(failures.is_empty(), "{}", failures.join("\n"));
}

#[test]
fn journal_lines_follow_the_kotlin_format() {
    let mut p = PersonalDictionary::new();
    assert!(p.apply_change("L\t\tRaymond\t5"));
    assert!(p.apply_change("L\tgood\tmorning\t2"));
    assert!(p.apply_change("S\taddr\t1 Main St\\nSydney\t"));
    assert!(p.apply_change("K\tteh"));
    assert!(p.apply_change("U\tgood\tmorning"));
    assert!(!p.apply_change("nonsense"));
    assert_eq!(p.count("raymond"), 5);
    assert_eq!(p.pair_count("good", "morning"), 1);
    assert_eq!(
        p.shortcut_for("addr").map(String::as_str),
        Some("1 Main St\nSydney")
    );
    assert!(p.is_kept("TEH"));
}
