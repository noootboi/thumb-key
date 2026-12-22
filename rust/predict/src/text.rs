//! What's before the cursor, as the predictions need it. A port of TextContext.kt.

use crate::util::{is_letter, is_letter_or_digit};

#[derive(Clone, Debug, PartialEq, Eq, Default)]
pub struct TextContext {
    // Words before the one being typed, oldest first, in the same sentence
    pub previous: Vec<String>,
    // The letters typed so far of the current word, or empty right after a space
    pub typed: String,
    pub sentence_start: bool,
    // False inside something that isn't a word, like a number, address or code
    pub usable: bool,
    // Everything typed since the last space, for text shortcuts
    pub token: String,
    pub curly: bool,
}

fn is_apostrophe(c: char) -> bool {
    c == '\'' || c == '\u{2019}'
}

fn is_word_char(c: char) -> bool {
    is_letter(c) || is_apostrophe(c)
}

fn straight(s: &[char]) -> String {
    s.iter()
        .map(|&c| if c == '\u{2019}' { '\'' } else { c })
        .collect()
}

const ABBREVIATIONS: [&str; 12] = [
    "mr", "mrs", "ms", "dr", "st", "vs", "etc", "jr", "sr", "prof", "approx", "no",
];

/// Kotlin's `Char.isWhitespace()`.
fn is_whitespace(c: char) -> bool {
    c.is_whitespace()
}

impl TextContext {
    pub fn new(previous: Vec<String>, typed: String, sentence_start: bool) -> TextContext {
        TextContext {
            previous,
            token: typed.clone(),
            typed,
            sentence_start,
            usable: true,
            curly: false,
        }
    }

    /// `before` is the text before the cursor; `complete` says whether it reaches the start of the
    /// text field.
    pub fn parse(before: &str, complete: bool) -> TextContext {
        let s: Vec<char> = before.chars().collect();
        let n = s.len();

        let mut t = n;
        while t > 0 && !is_whitespace(s[t - 1]) {
            t -= 1;
        }
        let token: String = s[t..n].iter().collect();

        let mut start = n;
        while start > 0 && is_word_char(s[start - 1]) {
            start -= 1;
        }
        while start < n && is_apostrophe(s[start]) {
            start += 1;
        }
        let raw = &s[start..n];
        let typed = straight(raw);
        let curly = raw.contains(&'\u{2019}');

        if start > 0 {
            let c = s[start - 1];
            if is_letter_or_digit(c) || "_@#/\\&=+%$".contains(c) {
                return TextContext {
                    previous: Vec::new(),
                    typed,
                    sentence_start: false,
                    usable: false,
                    token,
                    curly,
                };
            }
        }

        let mut previous: Vec<String> = Vec::with_capacity(3);
        let mut boundary = false;
        let mut j = start;
        while j > 0 && previous.len() < 3 {
            let c = s[j - 1];
            if c == '\n' {
                boundary = true;
                break;
            } else if is_whitespace(c) {
                j -= 1;
            } else if c == '.' || c == '!' || c == '?' {
                if c == '.' && is_abbreviation(&s, j - 1) {
                    j -= 1;
                } else {
                    boundary = true;
                    break;
                }
            } else if is_word_char(c) {
                let mut k = j;
                while k > 0 && is_word_char(s[k - 1]) {
                    k -= 1;
                }
                let mut w = k;
                while w < j && is_apostrophe(s[w]) {
                    w += 1;
                }
                if w < j {
                    previous.insert(0, straight(&s[w..j]));
                }
                j = k;
            } else {
                j -= 1;
            }
        }
        let reached_start = !boundary && previous.len() < 3;
        let sentence_start = previous.is_empty() && (boundary || (reached_start && complete));
        TextContext {
            previous,
            typed,
            sentence_start,
            usable: true,
            token,
            curly,
        }
    }

    /// Reads the fields the Kotlin keyboard sends over JNI: previous words joined by U+001E,
    /// then typed, sentence start, usable, token and curly, joined by U+001F.
    pub fn decode(s: &str) -> TextContext {
        let f: Vec<&str> = s.split('\u{1f}').collect();
        let get = |i: usize| f.get(i).copied().unwrap_or("");
        let previous = if get(0).is_empty() {
            Vec::new()
        } else {
            get(0).split('\u{1e}').map(str::to_string).collect()
        };
        TextContext {
            previous,
            typed: get(1).to_string(),
            sentence_start: get(2) == "1",
            usable: get(3) == "1",
            token: get(4).to_string(),
            curly: get(5) == "1",
        }
    }
}

fn is_abbreviation(s: &[char], dot: usize) -> bool {
    let mut k = dot;
    while k > 0 && is_letter(s[k - 1]) {
        k -= 1;
    }
    let len = dot - k;
    if len == 0 {
        return false;
    }
    if len == 1 {
        return s[k].is_lowercase();
    }
    if len > 6 {
        return false;
    }
    let w: String = s[k..dot].iter().collect::<String>().to_lowercase();
    ABBREVIATIONS.contains(&w.as_str())
}
