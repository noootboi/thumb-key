//! Heap bytes the engine keeps, and the most it used while loading.
use std::alloc::{GlobalAlloc, Layout, System};
use std::sync::atomic::{AtomicUsize, Ordering::Relaxed};
use thumbkey_predict::dict::WordDictionary;
use thumbkey_predict::engine::Engine;
use thumbkey_predict::personal::PersonalDictionary;
use thumbkey_predict::util::read_pairs;

struct Counting;
static NOW: AtomicUsize = AtomicUsize::new(0);
static PEAK: AtomicUsize = AtomicUsize::new(0);
static COUNT: AtomicUsize = AtomicUsize::new(0);
unsafe impl GlobalAlloc for Counting {
    unsafe fn alloc(&self, l: Layout) -> *mut u8 {
        let n = NOW.fetch_add(l.size(), Relaxed) + l.size();
        PEAK.fetch_max(n, Relaxed);
        COUNT.fetch_add(1, Relaxed);
        System.alloc(l)
    }
    unsafe fn dealloc(&self, p: *mut u8, l: Layout) {
        NOW.fetch_sub(l.size(), Relaxed);
        COUNT.fetch_sub(1, Relaxed);
        System.dealloc(p, l)
    }
}
#[global_allocator]
static A: Counting = Counting;

fn main() {
    let dir = std::env::args().nth(1).unwrap();
    let read = |f: &str| std::fs::read_to_string(format!("{dir}/{f}")).unwrap();
    let (w, a, u) = (
        read("words_en_au.txt"),
        read("auto_replace.txt"),
        read("us_to_au.txt"),
    );
    let base = NOW.load(Relaxed);
    let blocks = COUNT.load(Relaxed);
    PEAK.store(base, Relaxed);
    let e = Engine::new(
        WordDictionary::load(&w),
        PersonalDictionary::new(),
        read_pairs(&a),
        read_pairs(&u),
    );
    println!(
        "kept {} KB in {} blocks, peak while loading {} KB",
        (NOW.load(Relaxed) - base) / 1024,
        COUNT.load(Relaxed) - blocks,
        (PEAK.load(Relaxed) - base) / 1024
    );
    std::hint::black_box(&e);
}
