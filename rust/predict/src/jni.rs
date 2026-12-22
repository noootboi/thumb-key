//! The functions the Kotlin class com.dessalines.thumbkey.prediction.RustEngine calls. Each takes
//! the engine handle that nativeCreate returned. Lists go across as text: items separated by
//! U+001E, fields by U+001F, which no word or shortcut contains. A panic never crosses into Java:
//! it's caught, and the call answers as if there were nothing to suggest.

use crate::dict::WordDictionary;
use crate::engine::{Engine, Kind, Suggestion};
use crate::neural::NeuralPredictor;
use crate::personal::PersonalDictionary;
use crate::text::TextContext;
use crate::util::read_pairs;
use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jboolean, jint, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Mutex;

// Set once any call panics: the engine may be half-changed, so Kotlin switches to its own engine
static BROKEN: AtomicBool = AtomicBool::new(false);

type Handle = Mutex<Engine>;

fn engine<'a>(h: jlong) -> Option<&'a Handle> {
    if h == 0 {
        None
    } else {
        Some(unsafe { &*(h as *const Handle) })
    }
}

fn string(env: &mut JNIEnv, s: &JString) -> String {
    if s.is_null() {
        return String::new();
    }
    env.get_string(s).map(|j| j.into()).unwrap_or_default()
}

fn out(env: &mut JNIEnv, s: Option<String>) -> jstring {
    match s {
        Some(s) => env
            .new_string(s)
            .map(|j| j.into_raw())
            .unwrap_or(std::ptr::null_mut()),
        None => std::ptr::null_mut(),
    }
}

fn encode(v: &[Suggestion]) -> String {
    v.iter()
        .map(|s| {
            let k = match s.kind {
                Kind::Ending => "E",
                Kind::Typed => "T",
                Kind::Word => "W",
                Kind::Shortcut => "S",
            };
            // A shortcut's text is free text: the two separators in it become spaces
            let text = s.text.replace(['\u{1e}', '\u{1f}'], " ");
            format!(
                "{k}\u{1f}{}\u{1f}{}",
                if s.auto_correct { "1" } else { "0" },
                text
            )
        })
        .collect::<Vec<_>>()
        .join("\u{1e}")
}

// Runs `f` with the engine locked, or answers `fallback` on a null handle or a panic
fn with<T>(h: jlong, fallback: T, f: impl FnOnce(&mut Engine) -> T) -> T {
    let Some(m) = engine(h) else { return fallback };
    match catch_unwind(AssertUnwindSafe(|| {
        let mut g = m.lock().unwrap_or_else(|p| p.into_inner());
        f(&mut g)
    })) {
        Ok(v) => v,
        Err(_) => {
            BROKEN.store(true, Ordering::Relaxed);
            fallback
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_dessalines_thumbkey_prediction_RustEngine_nativeBroken<'l>(
    _: JNIEnv<'l>,
    _: JClass<'l>,
) -> jboolean {
    if BROKEN.load(Ordering::Relaxed) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_dessalines_thumbkey_prediction_RustEngine_nativeCreate<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    words: JByteArray<'l>,
    apostrophes: JByteArray<'l>,
    us_to_au: JByteArray<'l>,
) -> jlong {
    // Taken over without a copy when the bytes are valid UTF-8, as the app's assets are
    let read = |env: &mut JNIEnv, a: &JByteArray| {
        env.convert_byte_array(a).map(|b| {
            String::from_utf8(b)
                .unwrap_or_else(|e| String::from_utf8_lossy(e.as_bytes()).into_owned())
        })
    };
    let (Ok(w), Ok(a), Ok(u)) = (
        read(&mut env, &words),
        read(&mut env, &apostrophes),
        read(&mut env, &us_to_au),
    ) else {
        return 0;
    };
    match catch_unwind(|| {
        Engine::new(
            WordDictionary::load(&w),
            PersonalDictionary::new(),
            read_pairs(&a),
            read_pairs(&u),
        )
    }) {
        Ok(e) => Box::into_raw(Box::new(Mutex::new(e))) as jlong,
        Err(_) => 0,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_dessalines_thumbkey_prediction_RustEngine_nativeConfigure(
    _: JNIEnv,
    _: JClass,
    h: jlong,
    ai: jboolean,
    australian: jboolean,
) {
    with(h, (), |e| {
        e.ai = ai == JNI_TRUE;
        e.australian = australian == JNI_TRUE;
    });
}

/// Reads the AI model on the calling thread, without touching the engine, and returns a handle.
#[no_mangle]
pub extern "system" fn Java_com_dessalines_thumbkey_prediction_RustEngine_nativeParseModel<'l>(
    env: JNIEnv<'l>,
    _: JClass<'l>,
    bytes: JByteArray<'l>,
) -> jlong {
    let Ok(b) = env.convert_byte_array(&bytes) else {
        return 0;
    };
    match catch_unwind(|| NeuralPredictor::load(&b)) {
        Ok(Ok(m)) => Box::into_raw(Box::new(m)) as jlong,
        _ => 0,
    }
}

/// Gives the engine a model from nativeParseModel (which it then owns), or none with 0.
#[no_mangle]
pub extern "system" fn Java_com_dessalines_thumbkey_prediction_RustEngine_nativeSetModel(
    _: JNIEnv,
    _: JClass,
    h: jlong,
    model: jlong,
) {
    let m = if model == 0 {
        None
    } else {
        Some(*unsafe { Box::from_raw(model as *mut NeuralPredictor) })
    };
    with(h, (), move |e| e.set_model(m));
}

#[no_mangle]
pub extern "system" fn Java_com_dessalines_thumbkey_prediction_RustEngine_nativeLoadPersonal<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    h: jlong,
    text: JString<'l>,
) -> jint {
    let t = string(&mut env, &text);
    with(h, -1, |e| {
        let mut p = PersonalDictionary::new();
        let n = p.load(&t, false);
        if n >= 0 {
            // Keeps the version going up, so nothing cached from before is reused
            p.version = e.personal.version + 1;
            e.personal = p;
        }
        n as jint
    })
}

#[no_mangle]
pub extern "system" fn Java_com_dessalines_thumbkey_prediction_RustEngine_nativeApplyChange<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    h: jlong,
    line: JString<'l>,
) -> jboolean {
    let l = string(&mut env, &line);
    if with(h, false, |e| e.personal.apply_change(&l)) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_dessalines_thumbkey_prediction_RustEngine_nativeSuggest<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    h: jlong,
    ctx: JString<'l>,
    max: jint,
) -> jstring {
    let c = TextContext::decode(&string(&mut env, &ctx));
    let r = with(h, String::new(), |e| {
        encode(&e.suggest(&c, max.max(0) as usize))
    });
    out(&mut env, Some(r))
}

#[no_mangle]
pub extern "system" fn Java_com_dessalines_thumbkey_prediction_RustEngine_nativeCorrection<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    h: jlong,
    ctx: JString<'l>,
) -> jstring {
    let c = TextContext::decode(&string(&mut env, &ctx));
    let r = with(h, None, |e| e.correction_for(&c));
    out(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_dessalines_thumbkey_prediction_RustEngine_nativeShortcutAt<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    h: jlong,
    ctx: JString<'l>,
) -> jstring {
    let c = TextContext::decode(&string(&mut env, &ctx));
    let r = with(h, None, |e| {
        e.shortcut_at(&c).map(|(s, n)| format!("{n}\u{1f}{s}"))
    });
    out(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_dessalines_thumbkey_prediction_RustEngine_nativeEndings<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    h: jlong,
    ctx: JString<'l>,
    word: JString<'l>,
    max: jint,
) -> jstring {
    let c = TextContext::decode(&string(&mut env, &ctx));
    let w = string(&mut env, &word);
    let r = with(h, String::new(), |e| {
        encode(&e.endings_for(&c, &w, max.max(0) as usize))
    });
    out(&mut env, Some(r))
}

#[no_mangle]
pub extern "system" fn Java_com_dessalines_thumbkey_prediction_RustEngine_nativeCanonical<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    h: jlong,
    word: JString<'l>,
) -> jstring {
    let w = string(&mut env, &word);
    let r = with(h, None, |e| e.canonical(&w));
    out(&mut env, r)
}

#[no_mangle]
pub extern "system" fn Java_com_dessalines_thumbkey_prediction_RustEngine_nativeIsLearned<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    h: jlong,
    word: JString<'l>,
) -> jboolean {
    let w = string(&mut env, &word);
    if with(h, false, |e| e.is_learned(&w)) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}
