//! Thumb-Key (Fork)'s prediction engine in Rust. The keyboard calls it through JNI (jni.rs);
//! the Kotlin engine in app/src/main/java/.../prediction gives the same answers and stays as
//! the fallback.

pub mod dict;
pub mod engine;
#[cfg(feature = "jni")]
pub mod jni;
pub mod neural;
pub mod personal;
pub mod text;
pub mod util;
