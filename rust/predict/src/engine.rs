//! Ranks completions, corrections and next words. A port of PredictionEngine.kt that gives the
//! same answers: the same scores, worked out in the same order, with ties broken alphabetically.

use crate::dict::WordDictionary;
use crate::neural::NeuralPredictor;
use crate::personal::{PersonalDictionary, SENTENCE_START};
use crate::text::TextContext;
use crate::util::{
    apply_case, capitalise, is_all_caps, len, lnf, log10f, lower, lower_char, powf, substring,
};
use std::collections::HashMap;

pub const KNOWN_COUNT: i32 = 3;
const UNLISTED_ZIPF: f32 = 2.5;
const PERSONAL_SHARE: f32 = 0.6;
const PERSONAL_RAMP: f32 = 200.0;
const PAIR_BONUS: f32 = 0.5;
const PAIR_WEIGHT: f32 = 1.5;
const AI_WEIGHT: f32 = 0.6;
const EXACT_BONUS: f32 = 1.0;
const DISTANCE_PENALTY: f32 = 1.6;
const FIRST_LETTER_PENALTY: f32 = 0.7;
const MIN_CORRECTION_ZIPF: f32 = 2.8;
const MIN_MARGIN: f32 = 0.2;
const MIN_SPLIT_ZIPF: f32 = 3.0;
const MAX_ENDING: usize = 5;
const CONFUSION_RATIO: f32 = 30.0;

const CONTRACTIONS: [(&str, &str); 5] = [
    ("cant", "can't"),
    ("wont", "won't"),
    ("whats", "what's"),
    ("shes", "she's"),
    ("hes", "he's"),
];

const CONFUSIONS: [&[&str]; 11] = [
    &["their", "there", "they're"],
    &["your", "you're"],
    &["its", "it's"],
    &["then", "than"],
    &["were", "where", "we're"],
    &["whose", "who's"],
    &["lose", "loose"],
    &["weather", "whether"],
    &["quite", "quiet"],
    &["accept", "except"],
    &["affect", "effect"],
];

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Kind {
    Ending,
    Typed,
    Word,
    Shortcut,
}

#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Suggestion {
    pub text: String,
    pub kind: Kind,
    pub auto_correct: bool,
}

impl Suggestion {
    fn new(text: String, kind: Kind) -> Self {
        Suggestion {
            text,
            kind,
            auto_correct: false,
        }
    }
}

fn ln10() -> f32 {
    lnf(10.0)
}

// What one text worked out to
struct Memo {
    ctx: TextContext,
    version: u64,
    ai: bool,
    australian: bool,
    model_gen: u64,
    prev_key: Option<String>,
    log_probs: Option<Vec<f32>>,
    near: Option<Vec<(String, f32)>>,
    correction: Option<Option<String>>,
}

pub struct Engine {
    dict: WordDictionary,
    pub personal: PersonalDictionary,
    apostrophes: HashMap<String, String>,
    us_to_au: HashMap<String, String>,
    pub ai: bool,
    pub australian: bool,
    model: Option<NeuralPredictor>,
    model_gen: u64,
    memo: Option<Memo>,
}

// Sorts (key, word, score) by score, highest first, then by key
fn rank(scores: HashMap<String, (String, f32)>) -> Vec<(String, f32)> {
    let mut v: Vec<(String, String, f32)> =
        scores.into_iter().map(|(k, (w, s))| (k, w, s)).collect();
    v.sort_by(|a, b| b.2.total_cmp(&a.2).then_with(|| a.0.cmp(&b.0)));
    v.into_iter().map(|(_, w, s)| (w, s)).collect()
}

impl Engine {
    pub fn new(
        dict: WordDictionary,
        personal: PersonalDictionary,
        apostrophes: HashMap<String, String>,
        us_to_au: HashMap<String, String>,
    ) -> Engine {
        Engine {
            dict,
            personal,
            apostrophes,
            us_to_au,
            ai: false,
            australian: true,
            model: None,
            model_gen: 0,
            memo: None,
        }
    }

    pub fn set_model(&mut self, model: Option<NeuralPredictor>) {
        self.model = model;
        self.model_gen += 1;
    }

    pub fn has_model(&self) -> bool {
        self.model.is_some()
    }

    pub fn dict(&self) -> &WordDictionary {
        &self.dict
    }

    fn ai_on(&self) -> bool {
        self.ai && self.model.is_some()
    }

    // Makes `self.memo` the one for `ctx`, then takes it out, so it can be used beside `self`
    fn take_memo(&mut self, ctx: &TextContext) -> Memo {
        if let Some(m) = self.memo.take() {
            if m.version == self.personal.version
                && m.ai == self.ai
                && m.australian == self.australian
                && m.model_gen == self.model_gen
                && &m.ctx == ctx
            {
                return m;
            }
        }
        let prev_key = self.previous_key(ctx).map(|p| lower(&p));
        let log_probs = if self.ai_on() {
            let mc = Self::model_context(ctx);
            self.model.as_mut().map(|nn| nn.log_probs(&mc).to_vec())
        } else {
            None
        };
        Memo {
            ctx: ctx.clone(),
            version: self.personal.version,
            ai: self.ai,
            australian: self.australian,
            model_gen: self.model_gen,
            prev_key,
            log_probs,
            near: None,
            correction: None,
        }
    }

    pub fn is_known(&self, word: &str) -> bool {
        if self.dict.index_of(word) >= 0 {
            return true;
        }
        let l = lower(word);
        self.personal.count_of_key(&l) >= KNOWN_COUNT
            || self.personal.is_kept(&l)
            || (!self.australian && self.us_to_au.contains_key(&l))
    }

    pub fn shortcut_for(&self, typed: &str) -> Option<String> {
        self.personal.shortcut_for(typed).cloned()
    }

    /// The text shortcut for the end of `ctx`, and how many characters before the cursor it replaces.
    pub fn shortcut_at(&self, ctx: &TextContext) -> Option<(String, usize)> {
        if !ctx.token.is_empty() {
            if let Some(s) = self.shortcut_for(&ctx.token) {
                return Some((s, len(&ctx.token)));
            }
        }
        if ctx.usable && !ctx.typed.is_empty() && ctx.typed != ctx.token {
            if let Some(s) = self.shortcut_for(&ctx.typed) {
                return Some((s, len(&ctx.typed)));
            }
        }
        None
    }

    /// Suggestions for the bar, the best first.
    pub fn suggest(&mut self, ctx: &TextContext, max: usize) -> Vec<Suggestion> {
        let shortcut = self.shortcut_at(ctx).map(|s| s.0);
        if !ctx.usable {
            return match shortcut {
                Some(s) => vec![Suggestion {
                    text: s,
                    kind: Kind::Shortcut,
                    auto_correct: true,
                }],
                None => Vec::new(),
            };
        }
        if ctx.typed.is_empty() {
            return self.next_words(ctx, max);
        }
        let mut m = self.take_memo(ctx);
        let typed = ctx.typed.clone();
        let typed_len = len(&typed) as i32;
        let mut scores: HashMap<String, (String, f32)> = HashMap::new();
        fn offer(scores: &mut HashMap<String, (String, f32)>, word: &str, score: f32) {
            let key = lower(word);
            match scores.get(&key) {
                Some(old) if old.1 >= score => {}
                _ => {
                    scores.insert(key, (word.to_string(), score));
                }
            }
        }
        let completions = self.dict.completions(&typed, 12);
        for &i in &completions {
            let w = self.dict.word(i).to_string();
            let wl = len(&w) as i32;
            let mut s = self.score(&m, &w, &lower(&w), i);
            if wl == typed_len {
                s += EXACT_BONUS;
            } else {
                s -= 0.12 * (wl - typed_len) as f32;
            }
            offer(&mut scores, &w, s);
        }
        let personal: Vec<(String, i32)> = self
            .personal
            .completions(&typed, 6)
            .into_iter()
            .map(|e| (e.word.clone(), e.count))
            .collect();
        for (word, count) in personal {
            if count < KNOWN_COUNT && lower(&word) != lower(&typed) {
                continue;
            }
            let i = self.dict.index_of(&word);
            let wl = len(&word) as i32;
            let mut s = self.score(&m, &word, &lower(&word), i);
            if wl == typed_len {
                s += EXACT_BONUS;
            } else {
                s -= 0.12 * (wl - typed_len) as f32;
            }
            offer(&mut scores, &word, s);
        }
        // A known word with enough completions needs no typo search
        if typed_len >= 2 && !(self.is_known(&typed) && completions.len() >= max) {
            self.ensure_near(&mut m);
            for (w, s) in m.near.as_ref().unwrap().clone() {
                offer(&mut scores, &w, s);
            }
        }
        let correction = self.correction_with(&mut m);
        self.memo = Some(m);

        let mut ranked: Vec<String> = Vec::new();
        for (w, _) in rank(scores) {
            let c = apply_case(&typed, &w);
            if !ranked.contains(&c) {
                ranked.push(c);
            }
        }
        let remove = |ranked: &mut Vec<String>, w: &str| {
            if let Some(p) = ranked.iter().position(|x| x == w) {
                ranked.remove(p);
            }
        };
        let mut out: Vec<Suggestion> = Vec::with_capacity(max);
        if let Some(s) = &shortcut {
            out.push(Suggestion {
                text: s.clone(),
                kind: Kind::Shortcut,
                auto_correct: true,
            });
        }
        match (&correction, &shortcut) {
            (Some(c), None) => {
                remove(&mut ranked, c);
                out.push(Suggestion {
                    text: c.clone(),
                    kind: Kind::Word,
                    auto_correct: true,
                });
                out.push(Suggestion::new(typed.clone(), Kind::Typed));
                remove(&mut ranked, &typed);
            }
            _ => {
                if !self.is_known(&typed) && ranked.first() != Some(&typed) {
                    remove(&mut ranked, &typed);
                    out.push(Suggestion::new(typed.clone(), Kind::Typed));
                }
            }
        }
        for w in ranked {
            if out.len() >= max {
                break;
            }
            if !out.iter().any(|s| s.text == w) {
                out.push(Suggestion::new(w, Kind::Word));
            }
        }
        out.truncate(max);
        out
    }

    /// What a space or punctuation mark would put in place of the typed word, or None to keep it.
    pub fn correction_for(&mut self, ctx: &TextContext) -> Option<String> {
        if !ctx.usable || ctx.typed.is_empty() {
            return None;
        }
        let mut m = self.take_memo(ctx);
        let c = self.correction_with(&mut m);
        self.memo = Some(m);
        c
    }

    fn correction_with(&mut self, m: &mut Memo) -> Option<String> {
        if m.correction.is_none() {
            let c = self.compute_correction(m);
            m.correction = Some(c);
        }
        m.correction.clone().unwrap()
    }

    fn compute_correction(&mut self, m: &mut Memo) -> Option<String> {
        let ctx = m.ctx.clone();
        let typed = &ctx.typed;
        if let Some(s) = self.shortcut_for(typed) {
            return Some(s);
        }
        let l = lower(typed);
        if self.personal.is_kept(&l) {
            return None;
        }
        if typed == "i" {
            return Some("I".to_string());
        }
        let chars: Vec<char> = typed.chars().collect();
        if chars.len() < 2 {
            return None;
        }
        if let Some((_, to)) = CONTRACTIONS.iter().find(|(from, _)| *from == l) {
            return Some(apply_case(typed, to));
        }
        if self.australian {
            if let Some(au) = self.us_to_au.get(&l) {
                return Some(apply_case(typed, au));
            }
        } else if self.us_to_au.contains_key(&l) {
            return None;
        }
        if self.personal.count_of_key(&l) >= KNOWN_COUNT {
            return None;
        }
        let di = self.dict.index_of(typed);
        if di >= 0 {
            // "i'm" and "i'll" take their capital I
            let canonical = self.dict.word(di);
            if canonical != typed && canonical.starts_with("I'") && !is_all_caps(typed) {
                return Some(canonical.to_string());
            }
            return if self.ai { self.confusion_fix(m) } else { None };
        }
        if let Some(a) = self.apostrophes.get(&l) {
            return Some(apply_case(typed, a));
        }
        // A plural possessive like "students'" is right when the word before the mark is
        if typed.ends_with('\'') && self.is_known(&substring(&chars, 0, chars.len() - 1)) {
            return None;
        }
        // Names in the middle of a sentence, and words like "iPhone", stay as typed
        if chars[0].is_uppercase() && !ctx.sentence_start && !is_all_caps(typed) {
            return None;
        }
        if chars.len() > 1 && chars[1..].iter().any(|c| c.is_uppercase()) && !is_all_caps(typed) {
            return None;
        }
        self.ensure_near(m);
        let mut ranked = m.near.as_ref().unwrap().clone();
        ranked.sort_by(|a, b| b.1.total_cmp(&a.1));
        let split = self.space_fix_with(m);
        let best = ranked.first();
        if let Some((st, ss)) = &split {
            if best.is_none_or(|b| *ss >= b.1) {
                return Some(st.clone());
            }
        }
        let best = best?;
        let bi = self.dict.index_of(&best.0);
        let common = (bi >= 0 && self.dict.zipf(bi) >= MIN_CORRECTION_ZIPF)
            || self.personal.count(&best.0) >= KNOWN_COUNT;
        if !common {
            return None;
        }
        if let Some(second) = ranked.get(1) {
            if best.1 - second.1 < MIN_MARGIN {
                return None;
            }
        }
        Some(apply_case(typed, &best.0))
    }

    /// An I typed in place of a space: the words with the I taken out and their score.
    pub fn space_fix(&mut self, ctx: &TextContext) -> Option<(String, f32)> {
        let m = self.take_memo(ctx);
        let r = self.space_fix_with(&m);
        self.memo = Some(m);
        r
    }

    fn space_fix_with(&self, m: &Memo) -> Option<(String, f32)> {
        let typed = &m.ctx.typed;
        let chars: Vec<char> = typed.chars().collect();
        if chars.len() < 3 || typed.contains('\'') || self.is_known(typed) {
            return None;
        }
        let mut best: Option<(String, f32)> = None;
        for k in 1..chars.len() {
            if chars[k] != 'i' && chars[k] != 'I' {
                continue;
            }
            let left = substring(&chars, 0, k);
            let right = substring(&chars, k + 1, chars.len());
            let Some(left_score) = self.split_score(m, &left) else {
                continue;
            };
            let (text, s) = if right.is_empty() {
                if k < 2 {
                    continue;
                }
                (
                    apply_case(
                        typed,
                        &self.canonical(&left).unwrap_or_else(|| lower(&left)),
                    ),
                    left_score,
                )
            } else {
                let Some(right_score) = self.split_score(m, &right) else {
                    continue;
                };
                let right_word = if is_all_caps(typed) {
                    right.to_uppercase()
                } else {
                    self.canonical(&right).unwrap_or_else(|| lower(&right))
                };
                let text = apply_case(
                    typed,
                    &self.canonical(&left).unwrap_or_else(|| lower(&left)),
                ) + " "
                    + &right_word;
                (text, left_score.min(right_score))
            };
            if best.as_ref().is_none_or(|b| s > b.1) {
                best = Some((text, s));
            }
        }
        best.map(|(t, s)| (t, s - DISTANCE_PENALTY))
    }

    fn split_score(&self, m: &Memo, part: &str) -> Option<f32> {
        let l = lower(part);
        if len(part) < 2 && l != "a" && l != "i" {
            return None;
        }
        let i = self.dict.index_of(part);
        let z = if i >= 0 {
            self.dict.zipf(i)
        } else if self.personal.count(part) >= KNOWN_COUNT {
            MIN_SPLIT_ZIPF
        } else {
            return None;
        };
        if z < MIN_SPLIT_ZIPF {
            return None;
        }
        Some(self.score(m, part, &l, i))
    }

    /// Longer words that start with a word just corrected, the likeliest first.
    pub fn endings_for(&mut self, ctx: &TextContext, word: &str, max: usize) -> Vec<Suggestion> {
        let wl = len(word);
        if wl < 2 || word.contains(' ') {
            return Vec::new();
        }
        let m = self.take_memo(ctx);
        let mut scores: HashMap<String, (String, f32)> = HashMap::new();
        for i in self.dict.completions(word, 16) {
            let w = self.dict.word(i);
            let l = len(w);
            if l > wl && l <= wl + MAX_ENDING {
                let key = lower(w);
                let s = self.score(&m, w, &key, i);
                scores.insert(key, (w.to_string(), s));
            }
        }
        for e in self.personal.completions(word, 6) {
            let l = len(&e.word);
            if e.count < KNOWN_COUNT || l <= wl || l > wl + MAX_ENDING {
                continue;
            }
            let key = lower(&e.word);
            let s = self.score(&m, &e.word, &key, self.dict.index_of(&e.word));
            if scores.get(&key).map_or(f32::NEG_INFINITY, |x| x.1) < s {
                scores.insert(key, (e.word.clone(), s));
            }
        }
        self.memo = Some(m);
        rank(scores)
            .into_iter()
            .take(max)
            .map(|(w, _)| Suggestion::new(apply_case(word, &w), Kind::Ending))
            .collect()
    }

    pub fn canonical(&self, word: &str) -> Option<String> {
        let i = self.dict.index_of(word);
        if i >= 0 {
            Some(self.dict.word(i).to_string())
        } else {
            None
        }
    }

    pub fn is_learned(&self, word: &str) -> bool {
        self.personal.count(word) > 0 && self.dict.index_of(word) < 0
    }

    fn ensure_near(&self, m: &mut Memo) {
        if m.near.is_some() {
            return;
        }
        let typed = &m.ctx.typed;
        let max_distance = if len(typed) <= 4 { 1 } else { 2 };
        let first = lower_char(typed.chars().next().unwrap());
        let mut out = Vec::new();
        for (i, d) in self.dict.near_matches(typed, max_distance) {
            if d <= 0 {
                continue;
            }
            let w = self.dict.word(i);
            let mut s = self.score(m, w, &lower(w), i) - DISTANCE_PENALTY * d as f32;
            if lower_char(w.chars().next().unwrap()) != first {
                s -= FIRST_LETTER_PENALTY;
            }
            out.push((w.to_string(), s));
        }
        m.near = Some(out);
    }

    fn score(&self, m: &Memo, _word: &str, lower_word: &str, dict_index: i32) -> f32 {
        let z = if dict_index >= 0 {
            self.dict.zipf(dict_index)
        } else {
            UNLISTED_ZIPF
        };
        let mut s = self.blended_zipf(z, self.personal.count_of_key(lower_word));
        if let Some(prev) = &m.prev_key {
            let pairs = self
                .personal
                .pairs_after_key(prev)
                .and_then(|p| p.get(lower_word))
                .copied()
                .unwrap_or(0);
            if pairs > 0 {
                s += PAIR_BONUS + PAIR_WEIGHT * log10f(1.0 + pairs as f32);
            }
        }
        if let (Some(lp), Some(nn)) = (&m.log_probs, &self.model) {
            let i = nn.index_of_lower(lower_word);
            if i >= 0 {
                let lp10 = lp[i as usize] / ln10();
                s += (AI_WEIGHT * (lp10 - (z - 9.0))).clamp(-1.5, 2.5);
            }
        }
        s
    }

    fn blended_zipf(&self, z: f32, count: i32) -> f32 {
        let total = self.personal.total;
        if count <= 0 || total <= 0 {
            return z + log10f(1.0 - self.personal_share(total));
        }
        let share = self.personal_share(total);
        let p = (1.0 - share) * powf(10.0, z - 9.0) + share * count as f32 / total as f32;
        log10f(p) + 9.0
    }

    fn personal_share(&self, total: i64) -> f32 {
        (total as f32 / (total as f32 + PERSONAL_RAMP)).min(PERSONAL_SHARE)
    }

    fn next_words(&mut self, ctx: &TextContext, max: usize) -> Vec<Suggestion> {
        let mut scores: HashMap<String, (String, f32)> = HashMap::new();
        if let Some(prev) = self.previous_key(ctx) {
            for (w, c) in self.personal.following(&prev, 8) {
                let s = 3.0
                    + PAIR_WEIGHT * log10f(1.0 + c as f32)
                    + 0.3 * log10f(1.0 + self.personal.count(&w) as f32);
                scores.insert(lower(&w), (w, s));
            }
        }
        if self.ai_on() {
            let mc = Self::model_context(ctx);
            let top = self.model.as_mut().unwrap().top(&mc, 12);
            for (w, lp) in top {
                let key = lower(&w);
                let i = self.dict.index_of(&w);
                let display = if i >= 0 {
                    self.dict.word(i).to_string()
                } else {
                    w.clone()
                };
                let mut s = 3.0 + lp / ln10() + 0.6 * log10f(1.0 + self.personal.count(&w) as f32);
                if let Some(old) = scores.get(&key) {
                    s += old.1 - 3.0;
                }
                scores.insert(key, (display, s));
            }
        }
        rank(scores)
            .into_iter()
            .take(max)
            .map(|(w, _)| {
                Suggestion::new(
                    if ctx.sentence_start {
                        capitalise(&w)
                    } else {
                        w
                    },
                    Kind::Word,
                )
            })
            .collect()
    }

    fn confusion_fix(&self, m: &Memo) -> Option<String> {
        let nn = self.model.as_ref()?;
        let lp = m.log_probs.as_ref()?;
        if m.ctx.previous.is_empty() {
            return None;
        }
        let l = lower(&m.ctx.typed);
        let set = CONFUSIONS.iter().find(|s| s.contains(&l.as_str()))?;
        let own = nn.index_of_lower(&l);
        if own < 0 {
            return None;
        }
        let mut best: Option<&str> = None;
        let mut best_lp = lp[own as usize] + lnf(CONFUSION_RATIO);
        for &alt in set.iter() {
            if alt == l {
                continue;
            }
            let i = nn.index_of_lower(alt);
            if i >= 0 && lp[i as usize] > best_lp {
                best = Some(alt);
                best_lp = lp[i as usize];
            }
        }
        best.map(|b| apply_case(&m.ctx.typed, b))
    }

    fn model_context(ctx: &TextContext) -> Vec<String> {
        if ctx.previous.len() < 3 && ctx.sentence_start {
            let mut v = vec![String::new()];
            v.extend(ctx.previous.iter().cloned());
            v
        } else {
            ctx.previous.clone()
        }
    }

    /// The key word pairs are learned under: the word before, or a sentence start.
    pub fn previous_key(&self, ctx: &TextContext) -> Option<String> {
        match ctx.previous.last() {
            Some(w) => Some(w.clone()),
            None if ctx.sentence_start => Some(SENTENCE_START.to_string()),
            None => None,
        }
    }
}
