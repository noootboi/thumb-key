//! Small helpers that behave like the Kotlin standard library calls the Kotlin engine makes, so
//! both engines give the same answers. Kotlin strings count UTF-16 units; the word list is all
//! in the Basic Multilingual Plane, where that is one unit per `char`.

/// Kotlin's `log10(Float)`: computed in double precision, then rounded to a float.
pub fn log10f(x: f32) -> f32 {
    (x as f64).log10() as f32
}

/// Kotlin's `Float.pow(Float)`.
pub fn powf(base: f32, e: f32) -> f32 {
    (base as f64).powf(e as f64) as f32
}

/// Kotlin's `ln(Float)`.
pub fn lnf(x: f32) -> f32 {
    (x as f64).ln() as f32
}

/// Java's `Character.isLetter`, near enough: alphabetic characters.
pub fn is_letter(c: char) -> bool {
    c.is_alphabetic()
}

pub fn is_letter_or_digit(c: char) -> bool {
    c.is_alphanumeric()
}

/// Kotlin's `String.lowercase()`.
pub fn lower(s: &str) -> String {
    if s.bytes().all(|b| !b.is_ascii_uppercase() && b < 0x80) {
        s.to_string()
    } else {
        s.to_lowercase()
    }
}

/// Kotlin's `String.length`, for text in the Basic Multilingual Plane.
pub fn len(s: &str) -> usize {
    // Kotlin's String.length: UTF-16 units, so a letter outside the BMP counts as two, as it does
    // when the keyboard deletes text before the cursor
    if s.is_ascii() {
        s.len()
    } else {
        s.encode_utf16().count()
    }
}

/// Kotlin's `Char.uppercaseChar()`: one character, kept as is when its capital is longer.
pub fn upper_char(c: char) -> char {
    let mut it = c.to_uppercase();
    match (it.next(), it.next()) {
        (Some(u), None) => u,
        _ => c,
    }
}

pub fn lower_char(c: char) -> char {
    let mut it = c.to_lowercase();
    match (it.next(), it.next()) {
        (Some(u), None) => u,
        _ => c,
    }
}

/// Kotlin's `replaceFirstChar { it.uppercaseChar() }`.
pub fn capitalise(s: &str) -> String {
    let mut chars = s.chars();
    match chars.next() {
        Some(c) => {
            let mut out = String::with_capacity(s.len());
            out.push(upper_char(c));
            out.push_str(chars.as_str());
            out
        }
        None => String::new(),
    }
}

/// Whether every letter is a capital, in a word of two or more characters.
pub fn is_all_caps(s: &str) -> bool {
    len(s) > 1 && s.chars().all(|c| !is_letter(c) || c.is_uppercase())
}

/// Writes `word` in the case of `typed`: "Teh" becomes "The", "TEH" becomes "THE".
pub fn apply_case(typed: &str, word: &str) -> String {
    if is_all_caps(typed) {
        word.to_uppercase()
    } else if typed.chars().next().is_some_and(|c| c.is_uppercase()) {
        capitalise(word)
    } else {
        word.to_string()
    }
}

/// Reads lines of `from<TAB>to`, skipping lines that start with #.
pub fn read_pairs(text: &str) -> std::collections::HashMap<String, String> {
    let mut m = std::collections::HashMap::new();
    for line in text.lines() {
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        if let Some(tab) = line.find('\t') {
            if tab > 0 {
                m.insert(line[..tab].to_string(), line[tab + 1..].to_string());
            }
        }
    }
    m
}

/// A Kotlin-style `substring` by character positions.
pub fn substring(chars: &[char], from: usize, to: usize) -> String {
    chars[from..to].iter().collect()
}
