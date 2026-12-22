//! The learned words, word pairs, kept words and text shortcuts, as the engine reads them. A port
//! of PersonalDictionary.kt. The Kotlin dictionary stays the one that's saved; this copy follows
//! it through the same change lines that go to the journal.

use crate::util::lower;
use std::collections::{BTreeMap, HashMap, HashSet};
use std::ops::Bound;

pub const MAX_WORDS: usize = 20000;
pub const MAX_PAIRS: usize = 100000;
pub const MAX_COUNT: i32 = 1_000_000;
pub const SENTENCE_START: &str = "\u{2}";
const HEADER_START: &str = "# Thumbkey learned words";

#[derive(Clone, Debug)]
pub struct Entry {
    pub word: String,
    pub count: i32,
}

#[derive(Default)]
pub struct PersonalDictionary {
    unigrams: BTreeMap<String, Entry>,
    bigrams: HashMap<String, HashMap<String, i32>>,
    pairs: usize,
    kept: HashSet<String>,
    pub shortcuts: HashMap<String, String>,
    pub total: i64,
    pub version: u64,
}

fn add_capped(a: i32, b: i32) -> i32 {
    (a as i64 + b as i64).min(MAX_COUNT as i64) as i32
}

fn unescape(s: &str) -> String {
    if !s.contains('\\') {
        return s.to_string();
    }
    let mut out = String::with_capacity(s.len());
    let mut it = s.chars().peekable();
    while let Some(c) = it.next() {
        if c == '\\' {
            match it.next() {
                Some('t') => out.push('\t'),
                Some('n') => out.push('\n'),
                Some(o) => out.push(o),
                None => out.push('\\'),
            }
        } else {
            out.push(c);
        }
    }
    out
}

impl PersonalDictionary {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn word_count(&self) -> usize {
        self.unigrams.len()
    }

    pub fn pair_count_total(&self) -> usize {
        self.pairs
    }

    pub fn count(&self, word: &str) -> i32 {
        self.count_of_key(&lower(word))
    }

    pub fn count_of_key(&self, key: &str) -> i32 {
        self.unigrams.get(key).map_or(0, |e| e.count)
    }

    pub fn entry(&self, word: &str) -> Option<&Entry> {
        self.unigrams.get(&lower(word))
    }

    pub fn pair_count(&self, previous: &str, word: &str) -> i32 {
        self.bigrams
            .get(&lower(previous))
            .and_then(|m| m.get(&lower(word)))
            .copied()
            .unwrap_or(0)
    }

    pub fn pairs_after_key(&self, previous_key: &str) -> Option<&HashMap<String, i32>> {
        self.bigrams.get(previous_key)
    }

    pub fn is_kept(&self, word: &str) -> bool {
        self.kept.contains(&lower(word))
    }

    pub fn shortcut_for(&self, typed: &str) -> Option<&String> {
        self.shortcuts
            .get(typed)
            .or_else(|| self.shortcuts.get(&lower(typed)))
    }

    pub fn learn(&mut self, previous: Option<&str>, word: &str, times: i32) {
        if word.is_empty() || times <= 0 {
            return;
        }
        let key = lower(word);
        let e = self.unigrams.entry(key.clone()).or_insert_with(|| Entry {
            word: word.to_string(),
            count: 0,
        });
        e.word = word.to_string();
        e.count = add_capped(e.count, times);
        self.total += times as i64;
        if let Some(p) = previous {
            let m = self.bigrams.entry(lower(p)).or_default();
            let old = m.get(&key).copied();
            if old.is_none() {
                self.pairs += 1;
            }
            m.insert(key, add_capped(old.unwrap_or(0), times));
        }
        self.version += 1;
        if self.unigrams.len() > MAX_WORDS {
            self.prune();
        }
        if self.pairs > MAX_PAIRS {
            self.prune_pairs();
        }
    }

    pub fn unlearn(&mut self, previous: Option<&str>, word: &str) {
        let key = lower(word);
        let Some(e) = self.unigrams.get_mut(&key) else {
            return;
        };
        e.count -= 1;
        self.total -= 1;
        if e.count <= 0 {
            self.unigrams.remove(&key);
        }
        if let Some(p) = previous {
            if let Some(m) = self.bigrams.get_mut(&lower(p)) {
                if let Some(&c) = m.get(&key) {
                    if c <= 1 {
                        m.remove(&key);
                        self.pairs -= 1;
                    } else {
                        m.insert(key, c - 1);
                    }
                }
            }
        }
        self.version += 1;
    }

    pub fn keep(&mut self, word: &str) {
        if word.is_empty() || !self.kept.insert(lower(word)) {
            return;
        }
        self.version += 1;
    }

    pub fn forget(&mut self, word: &str) {
        let key = lower(word);
        if let Some(e) = self.unigrams.remove(&key) {
            self.total -= e.count as i64;
        }
        if let Some(m) = self.bigrams.remove(&key) {
            self.pairs -= m.len();
        }
        for m in self.bigrams.values_mut() {
            if m.remove(&key).is_some() {
                self.pairs -= 1;
            }
        }
        self.kept.remove(&key);
        self.version += 1;
    }

    pub fn set_shortcut(&mut self, key: &str, value: &str, old_key: Option<&str>) {
        if let Some(o) = old_key {
            self.shortcuts.remove(o);
        }
        let k = lower(key.trim());
        if k.is_empty() || value.is_empty() {
            self.shortcuts.remove(&k);
        } else {
            self.shortcuts.insert(k, value.to_string());
        }
        self.version += 1;
    }

    pub fn clear(&mut self) {
        self.unigrams.clear();
        self.bigrams.clear();
        self.kept.clear();
        self.pairs = 0;
        self.total = 0;
        self.version += 1;
    }

    /// Learned words that start with `prefix`, most used first.
    pub fn completions(&self, prefix: &str, max: usize) -> Vec<&Entry> {
        if max == 0 {
            return Vec::new();
        }
        let p = lower(prefix);
        let mut best: Vec<&Entry> = Vec::with_capacity(max + 1);
        let mut end = p.clone();
        end.push(char::MAX);
        let range: Box<dyn Iterator<Item = &Entry>> = if p.is_empty() {
            Box::new(self.unigrams.values())
        } else {
            Box::new(
                self.unigrams
                    .range::<str, _>((Bound::Included(p.as_str()), Bound::Excluded(end.as_str())))
                    .map(|(_, e)| e),
            )
        };
        for e in range {
            if best.len() == max && e.count <= best[max - 1].count {
                continue;
            }
            let mut i = best.len();
            while i > 0 && best[i - 1].count < e.count {
                i -= 1;
            }
            best.insert(i, e);
            if best.len() > max {
                best.truncate(max);
            }
        }
        best
    }

    /// Words that followed `previous`, most often first (then alphabetically), with how often.
    pub fn following(&self, previous: &str, max: usize) -> Vec<(String, i32)> {
        let Some(m) = self.bigrams.get(&lower(previous)) else {
            return Vec::new();
        };
        let mut v: Vec<(&String, &i32)> = m.iter().collect();
        v.sort_by(|a, b| b.1.cmp(a.1).then_with(|| a.0.cmp(b.0)));
        v.into_iter()
            .take(max)
            .map(|(k, &c)| {
                (
                    self.unigrams
                        .get(k)
                        .map_or_else(|| k.clone(), |e| e.word.clone()),
                    c,
                )
            })
            .collect()
    }

    fn prune(&mut self) {
        let mut entries: Vec<(&String, i32)> =
            self.unigrams.iter().map(|(k, e)| (k, e.count)).collect();
        entries.sort_by(|a, b| b.1.cmp(&a.1));
        let mut keep: HashSet<String> = entries
            .into_iter()
            .take(MAX_WORDS * 9 / 10)
            .map(|(k, _)| k.clone())
            .collect();
        self.unigrams.retain(|k, _| keep.contains(k));
        keep.insert(SENTENCE_START.to_string());
        self.bigrams.retain(|k, _| keep.contains(k));
        for m in self.bigrams.values_mut() {
            m.retain(|k, _| keep.contains(k));
        }
        self.bigrams.retain(|_, m| !m.is_empty());
        self.pairs = self.bigrams.values().map(|m| m.len()).sum();
        self.total = self.unigrams.values().map(|e| e.count as i64).sum();
    }

    fn prune_pairs(&mut self) {
        let mut threshold = 1;
        while self.pairs > MAX_PAIRS * 9 / 10 {
            for m in self.bigrams.values_mut() {
                m.retain(|_, c| *c > threshold);
            }
            self.bigrams.retain(|_, m| !m.is_empty());
            self.pairs = self.bigrams.values().map(|m| m.len()).sum();
            threshold += 1;
        }
    }

    /// Replays one change line in the journal format. Returns false if it isn't one.
    pub fn apply_change(&mut self, line: &str) -> bool {
        let f: Vec<String> = line.split('\t').map(unescape).collect();
        let opt = |s: &String| if s.is_empty() { None } else { Some(s.clone()) };
        match f[0].as_str() {
            "L" if f.len() == 4 => match f[3].parse::<i32>() {
                Ok(t) => self.learn(opt(&f[1]).as_deref(), &f[2], t),
                Err(_) => return false,
            },
            "U" if f.len() == 3 => self.unlearn(opt(&f[1]).as_deref(), &f[2]),
            "K" if f.len() == 2 => self.keep(&f[1]),
            "F" if f.len() == 2 => self.forget(&f[1]),
            "S" if f.len() == 4 => self.set_shortcut(&f[1], &f[2], opt(&f[3]).as_deref()),
            "C" => self.clear(),
            _ => return false,
        }
        true
    }

    /// Reads the saved format. Returns the words read, or -1 if it isn't such a file.
    pub fn load(&mut self, text: &str, merge: bool) -> i64 {
        let text = text.strip_prefix('\u{feff}').unwrap_or(text);
        let mut lines = text.lines();
        match lines.next() {
            Some(h) if h.starts_with(HEADER_START) => {}
            _ => return -1,
        }
        if !merge {
            self.unigrams.clear();
            self.bigrams.clear();
            self.kept.clear();
            self.shortcuts.clear();
            self.pairs = 0;
            self.total = 0;
        }
        let mut words = 0;
        for line in lines {
            let f: Vec<&str> = line.split('\t').collect();
            match (f.len(), f[0]) {
                (3, "w") => {
                    let Ok(c) = f[2].parse::<i32>() else { continue };
                    let w = unescape(f[1]);
                    if w.is_empty() || c <= 0 {
                        continue;
                    }
                    let add = c.min(MAX_COUNT);
                    let e = self.unigrams.entry(lower(&w)).or_insert_with(|| Entry {
                        word: w.clone(),
                        count: 0,
                    });
                    e.count = add_capped(e.count, add);
                    self.total += add as i64;
                    words += 1;
                }
                (4, "p") => {
                    let Ok(c) = f[3].parse::<i32>() else { continue };
                    let prev = lower(&unescape(f[1]));
                    let k = lower(&unescape(f[2]));
                    if prev.is_empty() || k.is_empty() || c <= 0 {
                        continue;
                    }
                    let m = self.bigrams.entry(prev).or_default();
                    let old = m.get(&k).copied();
                    if old.is_none() {
                        self.pairs += 1;
                    }
                    m.insert(k, add_capped(old.unwrap_or(0), c.min(MAX_COUNT)));
                }
                (2, "k") => {
                    let k = lower(&unescape(f[1]));
                    if !k.is_empty() {
                        self.kept.insert(k);
                    }
                }
                (3, "s") => {
                    let k = unescape(f[1]).trim().to_string();
                    if !k.is_empty() {
                        self.shortcuts.insert(lower(&k), unescape(f[2]));
                    }
                }
                _ => {}
            }
        }
        if self.unigrams.len() > MAX_WORDS {
            self.prune();
        }
        if self.pairs > MAX_PAIRS {
            self.prune_pairs();
        }
        self.version += 1;
        words
    }
}
