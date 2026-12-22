## 6.1.0-fork.55

- The side offset is limited to a quarter of the screen width on each side, so a large offset on a phone can no longer squeeze the keys away.
- A settings restore stops before changing anything if your learned words cannot be saved.

## 6.1.0-fork.54

- Suggestion row text now keeps in step with the keys on any screen, including tablets with larger text set, and grows with the row when set to automatic.
- Number row digits are drawn the size of the other keys' labels, as far as the row leaves room.
- New triple position: keyboards at both sides of the screen and in the middle.
- New side offset in Look and feel moves the keyboard in from the left and right edges.
- Settings backups now also hold your learned words, shortcuts and the fork's own settings. Older backups still import.
- The suggestions settings screen has a box at the bottom to try the keyboard.

## 6.1.0-fork.49

- The word engine that suggests and corrects words now runs in Rust, and works out suggestions in about a third of the time. It gives the same suggestions and corrections as before, and your learned words carry over unchanged.

## 6.1.0-fork.44

- Rebuilt for speed: suggestions take about a fifth of the work per key press, the keys aren't redrawn when the suggestions change, nothing runs while the keyboard is hidden, and learned words save without slowing typing.
- Fewer wrong corrections: real words like Sundays and Americans stay as typed, cant becomes can't, and i'm becomes I'm.
- Learned words are saved safely even if the phone switches off mid-save.
- A word you put back with backspace after an autocorrect stays as you typed it from then on.
- Turning off Australian spelling now keeps US spellings like color.
- Enter learns the last word, and in boxes with several lines a new line corrects it like a space.
- Text shortcuts can include numbers and symbols, like a1.
- Tapping a suggestion in the middle of a word replaces the whole word.
- Suggestion row and number row settings show on the keyboard straight away.
- The phone build is optimised like the original app's release build.

## 6.1.0-fork.39

- The update pop-up lists recent changes on a fresh install, and says when an update only has small fixes.

## 6.1.0-fork.38

- A pop-up like this one now shows the first time you open the app after an update, with the version and what changed.

## 6.1.0-fork.37

- In the dual position, the number row now runs once across the whole screen, so every digit shows.

## 6.1.0-fork.36

- The number row is on by default.
- The emoji, clipboard and drawing screens keep the same height when the number row is on.

## 6.1.0-fork.35

- The suggestion row's width and word count now depend on where the keyboard sits: 35% and 3 words when centred, left or right, and full width with 5 words in the dual position. Each has its own sliders in Suggestions.
- New number row (1 to 0) above the keys, with a switch in Look and feel.

## 6.1.0-fork.34

- Dual versions of the symbols layout and the accent (compose) layout.
- Choose which positions the move key cycles through, in Look and feel.

## 6.1.0-fork.33

- The best suggestion always sits in the exact middle of the suggestion row.
- The row shows as many words as fit at the chosen text size, without cutting words short.

## 6.1.0-fork.30

- Settings for how many words the suggestion row shows and for its text size.

## 6.1.0-fork.29

- First numbered release, so Obtainium can find and install updates.
