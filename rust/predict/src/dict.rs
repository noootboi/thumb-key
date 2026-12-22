//! The bundled word list, in a compact trie keyed by lowercase letters. Words are numbered by
//! frequency, most frequent first, so a smaller index means a more common word. A port of
//! WordDictionary.kt, giving the same answers in the same order.

use std::cmp::Reverse;
use std::collections::BinaryHeap;

const ROOT: usize = 0;
const NONE: i32 = -1;

pub struct WordDictionary {
    // Every word as it's written, like "I", "Sydney" or "don't", one after another in one string;
    // word i is text[starts[i]..starts[i + 1]]. One block instead of one per word.
    text: String,
    starts: Vec<u32>,
    // Zipf frequency times 100: 700 is "the", 300 a rare word
    zipf: Vec<i16>,
    node_char: Vec<char>,
    first_child: Vec<i32>,
    next_sibling: Vec<i32>,
    // The word that ends at a node, or -1
    node_word: Vec<i32>,
    // The most frequent word at or below a node, or i32::MAX
    best_below: Vec<i32>,
}

impl WordDictionary {
    /// Reads lines of `word<TAB>zipf*100`, most frequent first. Lines starting with # are skipped.
    /// Only the first spelling of each lowercase key is kept, the more frequent one.
    pub fn load(source: &str) -> WordDictionary {
        let mut text = String::with_capacity(source.len() / 2);
        let mut starts: Vec<u32> = Vec::with_capacity(60001);
        let mut zipf: Vec<i16> = Vec::with_capacity(60000);
        let mut chars: Vec<char> = Vec::with_capacity(source.len() / 2);
        let mut first: Vec<i32> = Vec::with_capacity(source.len() / 2);
        let mut next: Vec<i32> = Vec::with_capacity(source.len() / 2);
        let mut end_word: Vec<i32> = Vec::with_capacity(source.len() / 2);
        chars.push('\0');
        first.push(NONE);
        next.push(NONE);
        end_word.push(NONE);
        let mut key = String::new();
        for line in source.lines() {
            if line.is_empty() || line.starts_with('#') {
                continue;
            }
            let Some(tab) = line.find('\t') else { continue };
            if tab == 0 {
                continue;
            }
            let w = &line[..tab];
            key.clear();
            key.push_str(&crate::util::lower(w));
            let mut node = ROOT;
            for ch in key.chars() {
                let mut c = first[node];
                let mut last = NONE;
                while c >= 0 && chars[c as usize] != ch {
                    last = c;
                    c = next[c as usize];
                }
                if c < 0 {
                    c = chars.len() as i32;
                    chars.push(ch);
                    first.push(NONE);
                    next.push(NONE);
                    end_word.push(NONE);
                    if last < 0 {
                        first[node] = c;
                    } else {
                        next[last as usize] = c;
                    }
                }
                node = c as usize;
            }
            // A lowercase key seen before keeps its first spelling
            if end_word[node] >= 0 {
                continue;
            }
            end_word[node] = starts.len() as i32;
            starts.push(text.len() as u32);
            text.push_str(w);
            zipf.push(line[tab + 1..].trim().parse::<i16>().unwrap_or(0));
        }
        starts.push(text.len() as u32);
        text.shrink_to_fit();
        starts.shrink_to_fit();
        zipf.shrink_to_fit();
        Self::reorder(text, starts, zipf, chars, first, next, end_word)
    }

    // Numbers the nodes in depth-first order, keeping each node's children in the order they were
    // added, so a subtree sits together in memory and searches read it in one sweep. The order a
    // search visits nodes in is unchanged. Each old array is freed as soon as its new one is made.
    fn reorder(
        text: String,
        starts: Vec<u32>,
        zipf: Vec<i16>,
        chars: Vec<char>,
        first: Vec<i32>,
        next: Vec<i32>,
        end_word: Vec<i32>,
    ) -> WordDictionary {
        let count = chars.len();
        let mut order: Vec<u32> = Vec::with_capacity(count);
        let mut stack: Vec<u32> = vec![ROOT as u32];
        let mut kids: Vec<u32> = Vec::new();
        while let Some(node) = stack.pop() {
            order.push(node);
            kids.clear();
            let mut c = first[node as usize];
            while c >= 0 {
                kids.push(c as u32);
                c = next[c as usize];
            }
            stack.extend(kids.iter().rev());
        }
        let mut new_of = vec![0u32; count];
        for (new, &old) in order.iter().enumerate() {
            new_of[old as usize] = new as u32;
        }
        let map = |x: i32| if x < 0 { x } else { new_of[x as usize] as i32 };
        let node_char: Vec<char> = order.iter().map(|&o| chars[o as usize]).collect();
        drop(chars);
        let first_child: Vec<i32> = order.iter().map(|&o| map(first[o as usize])).collect();
        drop(first);
        let next_sibling: Vec<i32> = order.iter().map(|&o| map(next[o as usize])).collect();
        drop(next);
        let node_word: Vec<i32> = order.iter().map(|&o| end_word[o as usize]).collect();
        drop(end_word);
        drop(order);
        drop(new_of);
        let mut best = vec![i32::MAX; count];
        // Children have higher node numbers than their parents, in this order too
        for node in (0..count).rev() {
            let mut b = if node_word[node] >= 0 {
                node_word[node]
            } else {
                i32::MAX
            };
            let mut c = first_child[node];
            while c >= 0 {
                if best[c as usize] < b {
                    b = best[c as usize];
                }
                c = next_sibling[c as usize];
            }
            best[node] = b;
        }
        WordDictionary {
            text,
            starts,
            zipf,
            node_char,
            first_child,
            next_sibling,
            node_word,
            best_below: best,
        }
    }

    pub fn size(&self) -> usize {
        self.zipf.len()
    }

    pub fn word(&self, index: i32) -> &str {
        let i = index as usize;
        &self.text[self.starts[i] as usize..self.starts[i + 1] as usize]
    }

    /// Zipf frequency: about 7 for "the", 3 for a rare word.
    pub fn zipf(&self, index: i32) -> f32 {
        self.zipf[index as usize] as f32 / 100.0
    }

    /// The index of a word, whatever its case, or -1.
    pub fn index_of(&self, word: &str) -> i32 {
        let node = self.find(&crate::util::lower(word));
        if node < 0 {
            -1
        } else {
            self.node_word[node as usize]
        }
    }

    fn find(&self, key: &str) -> i32 {
        let mut node = ROOT;
        for ch in key.chars() {
            let mut c = self.first_child[node];
            while c >= 0 && self.node_char[c as usize] != ch {
                c = self.next_sibling[c as usize];
            }
            if c < 0 {
                return -1;
            }
            node = c as usize;
        }
        node as i32
    }

    fn entry(key: i32, node: usize, is_word: bool) -> i64 {
        ((key as i64) << 32) | ((node as i64) << 1) | (is_word as i64)
    }

    /// The most frequent words that start with `prefix`, the prefix itself included.
    pub fn completions(&self, prefix: &str, max: usize) -> Vec<i32> {
        let start = self.find(&crate::util::lower(prefix));
        if start < 0 {
            return Vec::new();
        }
        let start = start as usize;
        let mut out = Vec::with_capacity(max);
        // Best-first search: each entry is a word, or a subtree keyed by its best word
        let mut queue: BinaryHeap<Reverse<i64>> = BinaryHeap::new();
        queue.push(Reverse(Self::entry(self.best_below[start], start, false)));
        while let Some(Reverse(e)) = queue.pop() {
            if out.len() >= max {
                break;
            }
            let node = ((e >> 1) & 0x7fff_ffff) as usize;
            if e & 1 == 1 {
                out.push(self.node_word[node]);
                continue;
            }
            if self.node_word[node] >= 0 {
                queue.push(Reverse(Self::entry(self.node_word[node], node, true)));
            }
            let mut c = self.first_child[node];
            while c >= 0 {
                let cu = c as usize;
                if self.best_below[cu] != i32::MAX {
                    queue.push(Reverse(Self::entry(self.best_below[cu], cu, false)));
                }
                c = self.next_sibling[cu];
            }
        }
        out
    }

    /// Words within `max_distance` edits of `typed`, counting a swap of two neighbouring letters
    /// as one edit. Returns pairs of word index and distance, in the Kotlin engine's order.
    pub fn near_matches(&self, typed: &str, max_distance: i32) -> Vec<(i32, i32)> {
        let target: Vec<char> = crate::util::lower(typed).chars().collect();
        let n = target.len();
        let mut out = Vec::new();
        if n == 0 {
            return out;
        }
        let mut search = Search {
            dict: self,
            target: &target,
            max: max_distance,
            rows: (0..=n as i32).collect(),
            path: Vec::with_capacity(32),
            out: &mut out,
        };
        let mut c = self.first_child[ROOT];
        while c >= 0 {
            search.visit(c as usize, 1);
            c = self.next_sibling[c as usize];
        }
        out
    }
}

struct Search<'a> {
    dict: &'a WordDictionary,
    target: &'a [char],
    max: i32,
    // Rows of the edit-distance table, one per trie depth, end to end
    rows: Vec<i32>,
    path: Vec<char>,
    out: &'a mut Vec<(i32, i32)>,
}

impl Search<'_> {
    fn visit(&mut self, node: usize, depth: usize) {
        let n = self.target.len();
        let w = n + 1;
        let ch = self.dict.node_char[node];
        if self.rows.len() < (depth + 1) * w {
            self.rows.resize((depth + 1) * w, 0);
        }
        // Only cells within `max` of the diagonal can hold a distance up to `max`, and every such
        // cell is reached only through such cells; the ones outside are taken as just over the
        // limit. This gives exactly the Kotlin version's matches, in its order, with less work.
        let max = self.max;
        let big = max + 1;
        let d = depth as i32;
        let lo = (d - max).max(1) as usize;
        let hi = ((d + max) as usize).min(n);
        let mut row_min = d;
        let cur = depth * w;
        let prev = cur - w;
        let rows = &mut self.rows[..];
        rows[cur] = d;
        if lo > 1 {
            rows[cur + lo - 1] = big;
        }
        let path_ch = if depth >= 2 {
            self.path[depth - 2]
        } else {
            '\0'
        };
        let target = self.target;
        let mut i = lo;
        while i <= hi {
            let t = target[i - 1];
            let cost = (t != ch) as i32;
            let mut v = (rows[cur + i - 1] + 1)
                .min(rows[prev + i] + 1)
                .min(rows[prev + i - 1] + cost);
            if depth >= 2 && i >= 2 && t == path_ch && target[i - 2] == ch {
                v = v.min(rows[prev - w + i - 2] + 1);
            }
            rows[cur + i] = v;
            if v < row_min {
                row_min = v;
            }
            i += 1;
        }
        if hi < n {
            rows[cur + hi + 1] = big;
        }
        let last = if lo <= n && n <= hi {
            rows[cur + n]
        } else {
            big
        };
        if last <= max && self.dict.node_word[node] >= 0 {
            self.out.push((self.dict.node_word[node], last));
        }
        if row_min > max {
            return;
        }
        self.path.push(ch);
        let mut c = self.dict.first_child[node];
        while c >= 0 {
            self.visit(c as usize, depth + 1);
            c = self.dict.next_sibling[c as usize];
        }
        self.path.pop();
    }
}
