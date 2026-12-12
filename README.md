# AnyBoard

A custom Android keyboard (IME) written in Kotlin with no third-party dependencies. It is built for people who type English and Bangla every day and want a Gboard-style toolbar and menu with full control over the layouts, the dictionary and the editing tools.

- Package: `com.anyapps.anyboard`, minSdk 23, targetSdk 34, version 0.3
- All icons are drawn with Canvas (`Icons.kt`); there are no image assets.
- Debug APK is built by GitHub Actions (`.github/workflows/build.yml`: `gradle assembleDebug`, artifact `AnyBoard-debug`). It runs on every push or by hand.

## Use case

One keyboard for three typing styles, with phone-style editing tools:

| Mode | What it is |
|---|---|
| English | QWERTY with number row, long-press alternates, optional swipe typing |
| Bijoy | Bangla Bijoy layout (hasant key, vowel keys switch to full vowels after hasant) |
| Avro | Phonetic typing: Latin letters become Bangla (`Avro.kt`, rule based) |

Long-press Space to switch between the modes. The toolbar above the keys gives one-tap access to Select (cursor joystick), Float, Clipboard, Voice typing and more. Everything else lives in the menu plate (the 4-square button at the top left).

## Source map (`app/src/main/java/com/anyapps/anyboard`)

| File | Role |
|---|---|
| `AnyBoardService.kt` | The IME service: builds the panel (toolbar + body), plates (menu, select, clipboard, emoji, resize), shift logic, suggestions, floating and one-hand modes |
| `KeyboardView.kt` | Draws the keys, touch handling, long-press popups, key preview, haptics; plus `GateLayout` and `CornerView` (floating-mode grips) |
| `Layouts.kt` | Rows and keys for English / Bijoy / Avro and the symbol plate. `ext = true` means the strip under the keys also counts as that key |
| `Icons.kt` | Canvas icons, `IconView`, and `FracBg` (a background painted smaller than its view) |
| `Dict.kt` | Built-in word lists plus ONE user file, `anyboard_learned.txt` (sections `[English]` and `[Bangla]`, shared by Bijoy and Avro; each line `typed = right`, a bare word = a correct word). Indexed lookups, auto-correct, learning on the go |
| `Avro.kt`, `KeyMap.kt`, `KeyMapActivity.kt` | Phonetic engine and the "key map / learn" screen |
| `Prefs.kt`, `SettingsActivity.kt` | Settings (9 sections: set up, typing, words and files, feedback, look, size and spacing, toolbar and menu, voice typing, pinned items file) |
| `Store.kt`, `Backup.kt`, `PinProvider.kt` | Clipboard history, pinned items, backup file `AnyBoard/anyboard_pins.txt`, image sharing |
| `VoiceActivity.kt`, `PermActivity.kt` | Voice fallback (Google speech input) and the photo-permission prompt |
| `assets/` | `en_words.txt` (about 8,750 everyday words and their forms, most common first: the line number is the rank), `bn_words.txt` (about 3,600), `en_autocorrect.txt`, `bn_autocorrect.txt` (first-run seed of the learned-words file) |

## Layout and sizing rules (read before touching the UI)

- **Bar height.** `barH()` (Settings → Bar height, 20–48 dp, default 32) is the height of the empty row under the keys in regular mode and of the grip row in floating mode. The TOOLBAR above the keys is `toolH()` = 1.1 × `barH()` (`TOOLBAR_RATIO`), in regular and floating mode and while resizing the floating keyboard. The upper half of the bottom row still acts as Space / Enter / ?123 (`KeyboardView.keyAt`).
- **Body height** = key rows (50 dp × Keyboard height %, ×0.8 in landscape) + `barH()` (the bottom row). Plates fill the whole body; the toolbar is outside it.
- **Floating mode** keeps the regular portrait proportions and only scales with width (`floatRatio()`).
- Shift tapped on purpose ("power"): z x c v y get undo / copy / paste / redo on hold, the number row shows symbols, Space becomes Clipboard.

## What was done

### Earlier sessions (from the project notes; check the code for exact state)
Requested and worked on before this README: a taller toolbar matching the bottom row, `°` and `√` on the left and `_` on the right of the symbol plate (also in Bijoy), a wider cross key in the symbol plate, floating mode with the same key proportions as regular mode, a fix for the bottom row being hidden in landscape, a fix for the Select joystick single-tap / long-press behaviour, symbol keys (`#`, `*`, `` ` ``, `×`, `;`) in both long-press hints and the symbol plate, and a much larger built-in dictionary for Bangla and English with Banglish help in Bijoy and Avro.

### Latest session: toolbar, menu and Select plate polish
1. **Toolbar height = bottom row height.** Already the same setting in code; now computed once (`barPx`) and shared. If they still look different on a device, check which mode (portrait, landscape, floating, one-hand) and compare with a screenshot.
2. **Top-left 4-square icon is static.** It no longer changes to a keyboard icon on other plates. Behaviour is unchanged: keys → opens menu, menu or any other plate → back to keys.
3. **Toolbar buttons have a precise width.** Every button is `TB_W` = 44 dp wide; the leftover width stays empty on the right. If too many are enabled they shrink to fit (not below 20 dp).
4. **Icon heights are equal.** Select (I-beam), Float, Clipboard, Voice, Gear, One-hand, Resize and List are all 1.8 units tall like Grid, Palette and Smile. The clipboard icon is wider (1.7 × 1.8). This also shows in the menu plate because both use `Icons.draw`.
5. **Menu plate tiles are 55 % of the old size** (`MENU_SCALE`). Names under the tiles keep the old cell width so long names are not cut off.
6. **Select plate.** Right column order is now Backspace, Cut, Copy, Paste, Select all. The joystick (4 arrows + Select) is 4/5 of its old size, centred (weights 0.1 / 0.8 / 0.1 in `editView()`). Right-column backgrounds are painted at 4/5 size with `FracBg`, while the touch area stays the full cell.

Tunable constants: `TB_W` and `MENU_SCALE` in `AnyBoardService.kt`; the `0.1f` / `0.8f` weights and the `FracBg(... 0.1f, 0.1f)` insets in `editView()`.

### Pinned items file (`Backup.kt`) - check and fixes
File format: a header line, then one block per pinned item. A text block starts with `>>> TEXT <time>` and runs until the next line that starts with `>>> `; a picture is one line `>>> IMAGE <time> <path>`. A text line that itself begins with `>>>` is saved with one extra leading space and un-escaped when read, so several texts can never merge. A model of this format was round-trip tested (multi-line, blank lines, fake markers, CRLF, Bangla); the Kotlin itself was not run.

Problems found and fixed:
1. The running keyboard loaded its clip list only once (service start). A restore or "clear history" done in Settings was invisible to it, and its next save overwrote the restored pins and then the pins file. `loadClips()` now also runs every time the keyboard opens (`onStartInputView`).
2. On a fresh install the first backup could replace the saved pins file with an empty one before it was read. `sync()` now writes the shared / chosen files only after `restoreOnce()` has read them (`restored` flag). Choosing an existing pins file in Settings reads it first.
3. The reader split lines on `\r` as well as `\n`, so a text containing `\r\n` came back changed. It now splits on `\n` only (and ignores a BOM).
4. Pin / unpin → file: every change goes `saveClips()` → `clips.dat` → (800 ms later) `Backup.sync()`, which writes pinned items only. Added: a pending write is flushed when the keyboard closes (`flushBackup`), `sync()` first retries a pending restore so it can't stay blocked, and `Store` reads/writes are synchronized and atomic (temp file + rename) so the backup thread cannot read a half-written list.
Restored texts are always created with `pin = true`.

### Third round: learned words, Avro, clipboard duplicates, bars, floating
- **Learned-words file** (`Dict.kt`: `LearnedFile`, `learnPair`; `LearnedActivity`; Settings section 3): one separate file, `AnyBoard/anyboard_learned.txt` next to the pins file (own app folder without file access), format `typed = actual word` with `[English] [Bijoy] [Avro]` sections. A pair is added when a word is fixed from the suggestion bar and it is a real mistake / short form (not a completion, not an existing word, no digits, not in password fields). Applied on Space and shown in the bar; English words typed without vowels (bngl) are offered by their consonants (bangla). Editable in Settings or any file editor (reloaded when the keyboard opens); saved on every learn, by "Save now", and copied to a place the user chooses (`learned_uri`). The old automatic `word = word` learning is removed (it saved typos). Long-press a suggestion removes its learned pair.
- **Avro** follows the Banglish key map (S=ষ, sh=শ, Y/z=য, G/J, oo/ee/ii, q, w=ঔ, C ঁ, t_/Tt ৎ, _i #i). In Avro the English letters as typed are the left suggestion. In-app key map updated.
- **Clipboard duplicates**: `Store.dedupe` (same text ignoring \r\n and end spaces, same picture path) keeps one item with the pin; a pinned screenshot is no longer repeated in the latest-screenshots row; the old `ANYBOARD-BACKUP` file (base64 texts) can be restored.
- **Bars** (toolbar, bottom row, floating grip) scale with the real keyboard size (`barHFor`). Floating width: 2/3 to 1x of the portrait keyboard.
- **Toolbar** buttons: fixed width, free space shared evenly. Menu tiles sit closer. Vibration about 2x. Hold on a = select all, x = cut (was a second copy).
- Not done on purpose: keyboard-side multi-step undo (apps keep their own undo stack; Ctrl+Z / Ctrl+Shift+Z already reach it).
- Shifted Bijoy plate carries the same long-press symbols as the English keys (`bijoyKey(..., hint)`). Clipboard plate stays open after a paste; the clipboard toolbar icon opens and closes it.

- Symbols: letter keys carry `< >` on g h, `∆ { }` on j k l, `\ / ?` on v b m (left to right); the symbol plate keeps `[` `]` with `{` `}` behind them. Bijoy dot key: face `।`, `.` behind.
- Toolbar icons that open a plate (Select, Clipboard, Resize, Emoji) toggle it. Clipboard capture runs from the service listener while AnyBoard is the active keyboard (also hidden); sensitive clips (API 33+) are skipped; Settings has a battery-optimization shortcut. Android 10+ does not let a non-default keyboard read the clipboard in the background.

## Known issues and risks
- Not compiled or run in the environment where the latest changes were written; build and test on a device.
- `Prefs.put()` ignores Float and Long values (only Boolean, Int, String are saved).
- Hold-to-repeat Backspace (`rep()`) could keep repeating if the Select plate is replaced while a finger is still down. Unlikely.
- The toolbar icons are hidden while the suggestion bar is showing (design choice).

## Build
```
gradle assembleDebug        # needs JDK 17, Gradle 8.7
# APK: app/build/outputs/apk/debug/app-debug.apk
```
Or push to GitHub and download the `AnyBoard-debug` artifact. Enable the keyboard in Android settings (Languages & input → On-screen keyboard) and open the AnyBoard app for Settings.


### Session of 12 Dec 2026
Done on request (the owner asked for each of these; nothing else was changed on purpose):
- **Symbol plate** now follows the owner's sketch. Row 3: `~ ; √ - = [ ] { } ∆` (`:` behind `;`, `_ — –` behind `-`, `+ ≠ ≈ ±` behind `=`). Row 4: `" ' ° © < > \ / ?`. Letter keys carry the symbol at the same position (q..p = row 3, a..l = row 4; z x c v b n m none). Table: `Layouts.SYM`.
- **Hold labels**: x says "cut", a says "all" (the behaviour was already cut / select all). Commented in `Layouts.HOLD` and `AnyBoardService.onHold` so nobody "fixes" it. Hold action 4 (clipboard) was removed: the clipboard opens from the toolbar icon or Shift + long-press Space.
- **Digits (1 to 0) have no long-press popup** any more (the fractions and powers are gone).
- **Dictionary rewritten.** Built-in English list: about 8,750 common words and their forms (was 82,600). One user file `anyboard_learned.txt` replaces `english.txt`, `bijoy.txt`, `avro.txt`; its top lines explain the format. The file is re-read each time the keyboard appears and REPLACES what is in memory, so a deleted line is forgotten. Lookups: sorted arrays + binary search (completions), first letter + length buckets (spelling fixes), first + last letter buckets (glide typing), hash sets (is it known), per-thread distance buffers.
- **Learning**: a fix from the suggestion bar, a tap on the typed (left) suggestion, Backspace right after an auto-correction, or the same unknown word typed 3 times (6 if it looks like a typo; counts kept in `seen_words.txt`) teaches the word. Auto-correct never touches a mid-sentence Capitalised word (names) or ALL-CAPS words.
- **Typing flow**: `word ,` becomes `word, ` and a double space after a word becomes `. ` (not in password / e-mail / web-address fields). Backspace undoes an auto-correction.
- **Suggestion bar**: a down arrow at the right end opens a list of up to 10 more matches (`viewMode 8`, `moreView()`).
- **Space long-press menu** has an Auto-correct switch (same setting as in Settings).
- **Select plate**: double tap Left / Right = jump by word, double tap Up / Down = jump to the previous / next Enter; with Select on, the selection stretches (`wordJump`, `paragraphJump`).
- **Clipboard plate**: text cards sit in two columns and each goes under the shorter column (no gaps); each card is as wide as its text. The image tray shows pinned pictures first, then up to 10 recent screenshots (last 24 h). The screenshot lookup runs on a background thread, only the thumbnails on screen are decoded, the thumbnail cache is a 12-entry LRU. Pinned pictures are listed newest first, also after a restore.
- **Toolbar** is 1.1 x the bottom row. Its icons have no background by default: an icon gets one while its plate / mode is on (clipboard, select, floating, one-hand, theme, resize, emoji, menu) and while it is pressed.
- **Shared helpers**: `roundedBg()` (was `rr()` in the service and `pill()` in the key view); `panelW()` is used everywhere (refreshBar repeated it). Duplicate Avro / Bijoy dot-key branches merged (the Bangla full stop stays on the key).
- **Failures are logged** (`Log.w`, tag `AnyBoard...`) instead of swallowed; if saving the clipboard list fails the user gets one toast and the old file stays.
- **App icon** is the keyboard drawing from `keyboard.svg` (`res/drawable/ic_launcher_fg.xml`); `Icons.kt` is the owner's newer version with the same drawing.

Not compiled in the authoring environment (no Kotlin compiler there): build with GitHub Actions and report errors.
