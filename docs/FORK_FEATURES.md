# Thumb-Key (Fork): every feature, and how each is checked

This is the full list of what the fork adds to upstream Thumb-Key, gathered from every request
made for it. Each line says how it is tested. "CI" means the emulator test in ci/keyboard_test.py
checks it on every build; "unit" means a JVM unit test in app/src/test; "manual" means it is only
checked by hand on a phone.

## Must never change
- Settings backups from upstream Thumb-Key 6.1.0 (Room DB v31) import unchanged: no schema change,
  fork settings live in SharedPreferences ("predictions", "fork_settings"). (CI: settings DB built
  from upstream's schema, layouts and sizes match upstream pixel for pixel in scenarios A and B)
- Upstream privacy protections: no INTERNET permission, no logs of typed text, passwords kept out
  of clipboard history, no key popups or swipe trail in password boxes. (CI: permissions check)
- Learned words and shortcuts stay on the phone: excluded from cloud backup and device transfer.
- Numbered releases v6.1.0-fork.N, versionCode 194000+N, for Obtainium. Only builds that pass every
  check are released.

## Typing help
1. Suggestion row above the keys, Gboard style, with the best guess in the middle. (CI)
2. Autocorrect on space. (CI, unit)
3. A stray "i" typed in place of a space is fixed ("helloiworld" -> "hello world"). (CI, unit)
4. After an autocorrect, longer forms of the word are offered ("quick" -> quicker, quickly). (CI, unit)
5. Backspace straight after an autocorrect puts back what was typed. (CI, unit)
6. Personal dictionary: words used most are ranked first; counts stay on the phone. (unit)
7. Two prediction modes with a switch: light (word list, spelling matching, learned word pairs)
   and AI (a small on-device next-word model). (CI, unit)
8. No learning and no suggestions in password boxes; no learning in incognito boxes
   (IME_FLAG_NO_PERSONALIZED_LEARNING). (CI)
9. Works in boxes that ask for no suggestions (Instagram), like Gboard. (CI)
10. Australian English by default (colour, organise). (unit)
11. Export and import of learned words, 5 MB import limit. (unit)
11a. The settings backup zip also holds the learned words, shortcuts and fork settings in a
    thumbkey-fork/ folder; restoring merges learned words keeping the larger counts. Backups
    without the folder import as before. The fork's settings and words are restored before the
    database (whose restore restarts the app). A fork backup with the triple position or the
    thumbkey-fork/ folder may not restore into upstream Thumb-Key. (unit: BackupZipTest; CI,
    scenario N, through a receiver that only debug builds have)
12. Text shortcuts, for example "addr" expands to a saved address. (CI, unit)
13. Password manager logins (Bitwarden and others) as chips in the suggestion row, through
    Android's inline autofill. (CI, with a stand-in password manager)

## Look and layout
14. Suggestion row height slider (24-72). (CI)
15. Suggestion row width and word count depend on the keyboard position: 35% and 3 words when
    centred, left or right; full width and 5 words in the dual position. Each has its own slider.
    (CI)
16. Suggestion row text size slider (auto, or 10-28). (CI)
17. Number row (1-0) above the keys, on by default, switch in Look and feel. In the dual position
    it runs once across the whole screen. (CI)
18. Dual versions of the symbols and compose layouts (ordinals 229, 230). (CI)
19. Choose which positions the move key cycles through. (CI)
19a. Suggestion row and number row text sized like the keys' labels, whatever the system font
    size; checked on a tablet-sized screen (2800x1752 at 340 dpi). (CI, scenarios L and M)
19b. Triple position: keyboards at both sides and in the middle (position ordinal 5, after
    Floating, so upstream's saved positions keep their numbers). (CI, scenario M)
19c. Side offset (0-400 dp, Look and feel): moves the keyboard in from both edges. (CI, scenario M)

## Updates
20. A pop-up on the first open after each update with the version and what changed, from
    app/src/main/assets/FORK_RELEASES.md. (CI)

## Speed and battery
21. Typing must not cost noticeably more CPU, memory or frame time than upstream Thumb-Key, and
    each fork build must be no worse than the one before. (CI: benchmark scenario)
