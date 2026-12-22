//! AI mode's small next-word model: the previous three words go through a word embedding and one
//! hidden layer, and come out as a probability for each word it knows. A port of
//! NeuralPredictor.kt; the weights stay as 8-bit numbers with one scale per row, as in the file,
//! which takes a quarter of the memory of the Kotlin version's floats.

use std::collections::HashMap;

const START: usize = 0;
const UNKNOWN: usize = 1;

struct Matrix {
    cols: usize,
    scales: Vec<f32>,
    q: Vec<i8>,
}

impl Matrix {
    #[inline]
    fn row_dot(&self, r: usize, x: &[f32], start: f32) -> f32 {
        // Same order of operations as the Kotlin version: from the bias, each weight is scaled,
        // multiplied and added in turn
        let s = self.scales[r];
        let off = r * self.cols;
        let mut acc = start;
        for (k, &xk) in x.iter().enumerate() {
            acc += (self.q[off + k] as f32 * s) * xk;
        }
        acc
    }
}

pub struct NeuralPredictor {
    vocab: Vec<String>,
    index: HashMap<String, usize>,
    dim: usize,
    context: usize,
    hidden: usize,
    emb: Matrix,
    w1: Matrix,
    b1: Vec<f32>,
    w2: Matrix,
    b2: Vec<f32>,
    b_out: Vec<f32>,
    last_key: Vec<usize>,
    last: Option<Vec<f32>>,
}

struct Reader<'a> {
    b: &'a [u8],
    p: usize,
}

impl Reader<'_> {
    fn take(&mut self, n: usize) -> Result<&[u8], String> {
        if self.p + n > self.b.len() {
            return Err("model file is cut short".into());
        }
        let s = &self.b[self.p..self.p + n];
        self.p += n;
        Ok(s)
    }
    fn i32(&mut self) -> Result<i32, String> {
        Ok(i32::from_le_bytes(self.take(4)?.try_into().unwrap()))
    }
    fn f32(&mut self) -> Result<f32, String> {
        Ok(f32::from_le_bytes(self.take(4)?.try_into().unwrap()))
    }
    fn u16(&mut self) -> Result<u16, String> {
        Ok(u16::from_le_bytes(self.take(2)?.try_into().unwrap()))
    }
    fn matrix(&mut self, rows: usize, cols: usize) -> Result<Matrix, String> {
        let mut scales = Vec::with_capacity(rows);
        for _ in 0..rows {
            scales.push(self.f32()?);
        }
        let q = self.take(rows * cols)?.iter().map(|&b| b as i8).collect();
        Ok(Matrix { cols, scales, q })
    }
    fn vector(&mut self, n: usize) -> Result<Vec<f32>, String> {
        (0..n).map(|_| self.f32()).collect()
    }
}

impl NeuralPredictor {
    pub fn load(bytes: &[u8]) -> Result<NeuralPredictor, String> {
        let mut r = Reader { b: bytes, p: 0 };
        if r.take(4)? != b"TKNN" {
            return Err("not a Thumbkey model".into());
        }
        let version = r.i32()?;
        if version != 1 {
            return Err(format!("unknown model version {version}"));
        }
        let v = r.i32()? as usize;
        let d = r.i32()? as usize;
        let ctx = r.i32()? as usize;
        let h = r.i32()? as usize;
        let mut vocab = Vec::with_capacity(v);
        for _ in 0..v {
            let len = r.u16()? as usize;
            vocab.push(String::from_utf8_lossy(r.take(len)?).into_owned());
        }
        // The order of the file: the three matrices, then the three bias vectors
        let emb = r.matrix(v, d)?;
        let w1 = r.matrix(h, ctx * d)?;
        let w2 = r.matrix(d, h)?;
        let b1 = r.vector(h)?;
        let b2 = r.vector(d)?;
        let b_out = r.vector(v)?;
        let mut index = HashMap::with_capacity(v * 2);
        for (i, w) in vocab.iter().enumerate() {
            index.insert(crate::util::lower(w), i);
        }
        Ok(NeuralPredictor {
            vocab,
            index,
            dim: d,
            context: ctx,
            hidden: h,
            emb,
            w1,
            b1,
            w2,
            b2,
            b_out,
            last_key: Vec::new(),
            last: None,
        })
    }

    pub fn vocab_size(&self) -> usize {
        self.vocab.len()
    }

    pub fn word(&self, i: usize) -> &str {
        &self.vocab[i]
    }

    pub fn index_of(&self, word: &str) -> i32 {
        self.index
            .get(&crate::util::lower(word))
            .map_or(-1, |&i| i as i32)
    }

    /// `index_of` for a word already in lowercase.
    pub fn index_of_lower(&self, lower: &str) -> i32 {
        self.index.get(lower).map_or(-1, |&i| i as i32)
    }

    /// Natural-log probabilities of each word coming next. `previous` holds the words before,
    /// oldest first; an empty string marks a sentence start.
    pub fn log_probs(&mut self, previous: &[String]) -> &[f32] {
        let tail = &previous[previous.len().saturating_sub(self.context)..];
        let mut ctx: Vec<usize> = vec![START; self.context - tail.len()];
        for w in tail {
            ctx.push(if w.is_empty() {
                START
            } else {
                self.index
                    .get(&crate::util::lower(w))
                    .copied()
                    .unwrap_or(UNKNOWN)
            });
        }
        if self.last.is_some() && ctx == self.last_key {
            return self.last.as_deref().unwrap();
        }
        let d = self.dim;
        let mut x = vec![0f32; self.context * d];
        for (c, &id) in ctx.iter().enumerate() {
            let s = self.emb.scales[id];
            for k in 0..d {
                x[c * d + k] = self.emb.q[id * d + k] as f32 * s;
            }
        }
        let mut h = vec![0f32; self.hidden];
        for (j, hj) in h.iter_mut().enumerate() {
            let s = self.w1.row_dot(j, &x, self.b1[j]);
            *hj = (s as f64).tanh() as f32;
        }
        let mut y = vec![0f32; d];
        for (dd, yd) in y.iter_mut().enumerate() {
            *yd = self.w2.row_dot(dd, &h, self.b2[dd]);
        }
        let n = self.vocab.len();
        let mut out = vec![0f32; n];
        let mut max = f32::NEG_INFINITY;
        for (v, o) in out.iter_mut().enumerate() {
            let s = self.emb.row_dot(v, &y, self.b_out[v]);
            *o = s;
            if s > max {
                max = s;
            }
        }
        out[START] = f32::NEG_INFINITY;
        out[UNKNOWN] = f32::NEG_INFINITY;
        let mut sum = 0.0f64;
        for &o in &out {
            sum += ((o - max) as f64).exp();
        }
        let log_z = max + sum.ln() as f32;
        for o in out.iter_mut() {
            *o -= log_z;
        }
        self.last_key = ctx;
        self.last = Some(out);
        self.last.as_deref().unwrap()
    }

    /// The `max` likeliest next words, with their natural-log probabilities.
    pub fn top(&mut self, previous: &[String], max: usize) -> Vec<(String, f32)> {
        let lp = self.log_probs(previous).to_vec();
        let mut best: Vec<i64> = vec![-1; max];
        for (v, &p) in lp.iter().enumerate() {
            if p == f32::NEG_INFINITY {
                continue;
            }
            let mut pos = max;
            while pos > 0 && (best[pos - 1] < 0 || lp[best[pos - 1] as usize] < p) {
                pos -= 1;
            }
            if pos < max {
                best.copy_within(pos..max - 1, pos + 1);
                best[pos] = v as i64;
            }
        }
        best.into_iter()
            .filter(|&i| i >= 0)
            .map(|i| (self.vocab[i as usize].clone(), lp[i as usize]))
            .collect()
    }
}
