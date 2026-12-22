# Moving Thumb-Key (Fork) to Rust: plan

Status: prepared, not started. Nothing here runs until the move is approved.

## Status (December 2026)

Done. The engine (word list, typo search, suggestions, corrections, longer forms, shortcuts, the AI
model) and a copy of the personal dictionary run in Rust, in `rust/predict`. The Kotlin
PersonalDictionary stays the one that saves: each change it makes is sent to the Rust copy as the
same journal line it writes to disk, and an import reloads the Rust copy whole. Kotlin keeps the
code that talks to the app (PredictionController) and the screens.

- `RustEngine.kt` implements `PredictionCore` over JNI; `PredictionStore` picks it when the library
  loads and falls back to the Kotlin `PredictionEngine` otherwise. `-PkotlinEngine=true` builds the
  Kotlin engine in its place, which the emulator benchmark uses to compare the two.
- `RustEngineTest` asks both engines the same ~2,700 questions in light and AI mode, Australian and
  US spelling, and requires identical answers; `cargo test` runs `engine_cases.tsv`.
- The workflow builds the library with cargo-ndk for arm64-v8a, armeabi-v7a and x86_64, with 16 KB
  page alignment.
- The keyboard counts how long it waits for the engine (`EngineTiming`, printed by
  `dumpsys activity service`), so the benchmark measures the engine's time on the device as well as
  the whole keyboard's CPU.

Measured on the emulator (run #48, the same typing three times with each build, taking turns),
the keyboard waited on the engine for 343, 471 and 396 µs per key with Rust against 1,125, 1,328
and 1,236 µs with Kotlin: about three times faster. The whole keyboard's CPU while typing was the
same within noise (229 to 237 ticks against 226 to 246), because drawing the keys and the bar in
Compose takes most of it. The APK is about 1.5 MB larger (the library for three processor types).
Memory was about 6 MB higher in that run; the word list's layout was then changed to one block
(`examples/memory.rs`: 3.2 MB kept instead of 4.4 MB, and 7 MB at most while loading instead of
12.6 MB).

The plan below is kept as it was written.

## What would move, and what wouldn't

Thumb-Key is an Android keyboard written in Kotlin with Jetpack Compose. Android draws keyboards
through its own Java/Kotlin APIs (InputMethodService, InputConnection, Compose), so the keyboard
screen, the settings screens and the connection to apps stay in Kotlin in any version of this app.
What can move is the part that does pure computation on every key press: the prediction engine.

| Part | Files | Moves? |
|---|---|---|
| Word list and typo search | prediction/WordDictionary.kt | Yes |
| Ranking, autocorrect, stray-i fix, endings | prediction/PredictionEngine.kt | Yes |
| Reading the text before the cursor | prediction/TextContext.kt | Yes |
| AI mode's next-word model | prediction/NeuralPredictor.kt | Yes |
| Learned words, pairs, shortcuts | prediction/PersonalDictionary.kt | Later (phase 2) |
| Saving learned words | prediction/PredictionStore.kt | No (Android files) |
| Keyboard connection, bar state | prediction/PredictionController.kt | No (Android APIs) |
| Keyboard screen, settings, layouts | ui/, keyboards/, db/ | No |

## The boundary

The controller only talks to the engine through `PredictionCore` (prediction/PredictionCore.kt).
Everything that crosses it is a string, a number, a list or a small value class:

- `suggest(ctx, max)`: the bar's words for the text before the cursor
- `correctionFor(ctx)`: what a space would put in place of the typed word
- `shortcutAt(ctx)`: a text shortcut and how many characters it replaces
- `endingsFor(ctx, word, max)`: longer forms after a correction
- `previousKey`, `canonical`, `isLearned`, `forget`, and the settings (mode, Australian spelling)

A Rust version implements the same interface behind JNI, generated with UniFFI
(https://mozilla.github.io/uniffi-rs/), and `PredictionStore` picks which one to build. The Kotlin
engine stays as the fallback, so a Rust build can be switched off in one line if it misbehaves.

`TextContext` and `Suggestion` are plain data classes and map one to one onto Rust structs.

## Checking a port gives the same answers

- `app/src/test/resources/engine_cases.tsv` lists inputs and the engine's expected answers, in a
  plain format any language can read. The Kotlin unit tests (EngineCasesTest) read it; a Rust port
  runs the same file with `cargo test`, and both must pass before a Rust build ships.
- The emulator benchmark (scenario Z in ci/keyboard_test.py) measures typing CPU, frames and
  memory of each build against upstream and the last release. A Rust build must beat the Kotlin one
  there, or it doesn't ship.

## Phases

1. **Engine in Rust** (WordDictionary, PredictionEngine, TextContext, NeuralPredictor). The word
   list becomes a precompiled binary trie asset that both versions can read, which also makes the
   first load faster. The personal dictionary stays in Kotlin and the Rust side asks it for counts
   through a small callback, or receives a snapshot of the counts after each change.
2. **Personal dictionary in Rust**, with the same journal format, so saved learned words carry
   over unchanged.
3. **Build**: cargo-ndk in the GitHub workflow for arm64-v8a and armeabi-v7a (the phone ABIs) and
   x86_64 (the emulator). Rust adds roughly 0.5 to 1 MB per ABI to the APK.

## What to expect, honestly

Measured on the JVM (the same bytecode Android runs), the rebuilt Kotlin engine takes about
0.1 to 0.4 ms per key press with the JIT warm, about five times faster than before the rebuild. A
Rust engine would likely be two to three times faster again, and steadier, since it makes no
garbage. But on the emulator benchmark most of the CPU per key press goes to drawing the keyboard
and the suggestion row in Compose, which stays in Kotlin whatever the engine is written in. So a
Rust engine would make typing noticeably faster only on slow phones or in AI mode; the benchmark
will say whether it's worth the extra build complexity before anything ships.
