# AnyBoard

A custom Android keyboard (IME) written in Kotlin, no third-party dependencies. Made for people who type English and Bangla every day: a Gboard-style toolbar and menu, full control over layouts, dictionary and editing tools.

- Package `com.anyapps.anyboard`, minSdk 23, targetSdk 34, version 0.3
- All icons are drawn with Canvas (`Icons.kt`), there are no image assets.
- Debug APK: GitHub Actions (`.github/workflows/build.yml`, `gradle assembleDebug`, artifact `AnyBoard-debug`) on every push or by hand.

---

## ⛔ PROTECTED REQUIREMENTS - READ FIRST (for every human and every AI assistant)

These are the owner's deliberate, hand-made choices. Some of them were lost once by a "clean-up" and had to be recovered.

**HARD RULE: do not remove, merge, move, rename, "simplify", "tidy up" or "fix" anything on this list without asking the owner first and getting a clear yes.** This holds even if it looks redundant, odd, unused or like a bug. If a refactor would touch one of them, stop and ask.

Every item is marked in the code with the comment tag `OWNER REQUIREMENT [Rn]`. Find them all with:

```
grep -rn "OWNER REQUIREMENT" app/src/main/java
```

Also protected: anything whose comment says "on purpose" or "not a bug" (for example the hold actions x = cut and a = select all in `Layouts.HOLD`).

| # | Requirement | Where |
|---|---|---|
| R1 | **Symbols.** The symbol plate (3rd row `~ : ; √ _ - = + [ ]`, 4th row `" ' ° © \ < > / ?` + backspace, extras such as `× ★`, `№`, `∞ ‰`, `↑ ← ↓ →`, `$` / `৳` behind their keys) and the symbols behind the letter keys (`Layouts.SYM`: q..p and a..l follow the plate by position; `∆ { }` on j k l; `\ / ?` on v b m) keep exactly these positions. A symbol is not added behind a second letter key. Avro and Bijoy (plain and shifted) read the same table through their `hint` letter. | `Layouts.kt` |
| R2 | **Digit keys** keep their long-press fractions and superscripts (`NUMALT`). | `Layouts.kt` |
| R3 | **Bijoy follows the basic hardware Bijoy keyboard layout.** The shifted Bijoy plate carries the same long-press symbols as the English key at that position. | `Layouts.kt` (`BJ1..BJ3`, `bijoyKey`) |
| R4 | **Key map (tricky letters list), Avro / Bijoy tabs:** the active tab is clearly visible (solid blue, white bold text). The inactive tab keeps the plain default button look. | `KeyMapActivity.kt` |
| R5 | **Select plate arrows** (changed 13 Dec 2026 on the owner's request; the old rule was "no double tap"): Up / Down tap = one visual line, double tap = previous / next line break, hold = first / last character of the text. Left / Right tap = one character, double tap = end / start of the word (letters, digits and `_`; a space or any other symbol ends it), hold = start / end of the visual (word-wrapped) line. With Select on, the same moves grow or shrink the selection from a fixed anchor. | `AnyBoardService` joystick block (`arrowTile`, `joyChar`, `joyWord`, `joyLine`, `joyPara`, `joyDoc`, `joyEdge`) |
| R6 | **Pin badge:** every pinned text and every pinned picture shows the pin icon in its top-right corner (an overlay, so a long text cannot push it out). | `AnyBoardService.card`, `thumbCell` |
| R7 | **Unpin:** a pinned text OR picture returns to the clipboard as if just copied (new time, top of the list, kept for the normal 6 hours, then forgotten like any copy). | `AnyBoardService.unpinClip` | (14 Dec 2026: an unpinned PICTURE now keeps 60 minutes instead of 6 hours, see R13; text keeps 6 hours.)
| R8 | **"More suggestions" plate (down arrow on the suggestion bar):** every tile row is as high as a keyboard key row, never stretched to fill the plate; a long list scrolls. | `AnyBoardService.moreView`, `keyRowH` |
| R9 | **Main menu plate:** tiles are 25 % bigger than before (`MENU_SCALE` = 0.55 x 1.25 = 0.6875). | `AnyBoardService.MENU_SCALE` |
| R10 | **Language popup** (long-press Space): a divider line between its options. | `AnyBoardService.onSpaceHold` |
| R11 | **Select plate columns:** joystick, then column A (Backspace on top, Select all at the bottom, nothing between), then column B (Cut, Copy, Paste). Column A sits right beside column B, not at the far left. Three rows each, so nothing is squeezed or wrapped; the joystick gave up a little width for them. | `AnyBoardService.editView` |
| R12 | **Clipboard text cards fill their whole column** (half the plate) for short and long text alike. The pin badge is small (about 2/3 of the first size). | `AnyBoardService.card`, `clipView`, `thumbCell` |
| R13 | **Screenshots in the clipboard are only those of the last 60 minutes, at most 5** (changed 14 Dec 2026 on the owner's request; was 6 hours / 10). The age is checked again every time the plate is drawn, so an expired screenshot never stays visible. Pinned pictures stay until unpinned. Copied text still keeps 6 hours. | `AnyBoardService.clipView` (`recentShots`, `freshLive`, `shotLife`, `SHOT_MAX`) |
| R14 | **Toolbar icons:** the Clipboard and Select icons are a bit wider than the others, the three lines inside the clipboard are centred, and every icon is sized from its button (`min(width, height)`), so it follows the toolbar height. The Float icon stays as it is. | `Icons.kt` (`CLIP`, `IBEAM`, `IconView`) |
| R15 | **Digits 1-0 have long-press symbols on the number row and on the symbol plate**, in English, Avro and Bijoy; 0 gives `⁰ ⁿ ∅ °`. In the Bangla modes the Latin digit comes first. | `Layouts.NUMALT` |
| R17 | **Suggestions read the WHOLE word.** With the cursor inside a word, the suggestion bar and the arrow list use the letters on both sides of the cursor, and picking a suggestion replaces the whole word (the right part is not left behind and no stray space cuts it off). A space is added after the picked word unless the next character is already a space / new line or a closing mark (. , ; : ! ? ) ] } " ' ।) — changed on owner request, because some apps report a hidden character after the cursor. | `AnyBoardService.curWord`, `wordAfter`, `pick` |
| R16 | **Every letter key has symbols.** z x c n carry currencies `€ £ ¥ ₹ ¢`, typographic quotes `“ ” ‘ ’ „`, maths `≤ ≥ π µ` and `¿ ¡ § †`, shared by Avro and Bijoy. | `Layouts.SYM` |

Earlier requests that must also stay (details in the sections below): toolbar 1.1 x the bottom row, `°` `√` `_` on the symbol plate (also Bijoy), wide cross key on the plate, floating mode with the regular key proportions, the Select plate layout (right column Backspace / Cut / Copy / Paste / Select all, joystick at 4/5 size), static top-left 4-square icon, learned-words file, pins file, large built-in dictionary with Banglish help.

---

## Use case

| Mode | What it is |
|---|---|
| English | QWERTY with number row, long-press alternates, optional swipe typing |
| Bijoy | Bangla Bijoy layout (hasant key, vowel keys switch to full vowels after hasant) |
| Avro | Phonetic typing: Latin letters become Bangla (`Avro.kt`, rule based) |

Long-press Space for the language menu (English, Avro, Bijoy as enabled in Settings, plus an Auto-correct switch). The toolbar gives one-tap access to Select (cursor joystick), Float, Clipboard, Voice and more; everything else is in the menu plate (the 4-square button at the top left).

## Source map (`app/src/main/java/com/anyapps/anyboard`)

| File | Role |
|---|---|
| `AnyBoardService.kt` | The IME service: panel (toolbar + body), plates (menu, select, clipboard, suggestions list, emoji, resize), shift logic, suggestions, floating and one-hand modes |
| `KeyboardView.kt` | Draws keys, touch handling, long-press popups, key preview, haptics; `GateLayout`, `CornerView` (floating grips) |
| `Layouts.kt` | Rows and keys for English / Bijoy / Avro and the symbol plate (R1-R3). `ext = true` = the strip under the key also counts as that key |
| `Icons.kt` | Canvas icons, `IconView`, `FracBg` |
| `Dict.kt` | Built-in word lists plus ONE user file `anyboard_learned.txt` (`[English]` / `[Bangla]` sections; `typed = right`, a bare word = a correct word). Indexed lookups, auto-correct, learning |
| `Avro.kt`, `KeyMap.kt`, `KeyMapActivity.kt` | Phonetic engine and the key map screen (R4) |
| `Prefs.kt`, `SettingsActivity.kt`, `LearnedActivity.kt` | Settings and the learned-words editor |
| `Store.kt`, `Backup.kt`, `PinProvider.kt` | Clipboard history, pinned items, backup file `AnyApps/AnyBoard/anyboard_pins.txt` (learned words: `AnyApps/AnyBoard/anyboard_learned.txt`), image sharing |
| `VoiceActivity.kt`, `PermActivity.kt` | Voice fallback, photo-permission prompt |
| `assets/` | `en_words.txt`, `bn_words.txt`, `en_autocorrect.txt`, `bn_autocorrect.txt` (seed of the learned-words file) |

## Keys and hold actions

- Letter long-press shows symbols (R1, R16) then accents (English) or Bangla extras (Avro / Bijoy). Digits show fractions / powers, 0 shows `⁰ ⁿ ∅ °` (R2, R15), also on the symbol plate.
- Shift tapped on purpose ("power"): z x c v y a get undo / cut / copy / paste / redo / select all on hold (each key shows its word; **x = cut and a = select all on purpose**), the number row shows its symbols, Space reads "Clipboard". Long-press Enter opens emoji.
- The clipboard opens from the toolbar icon or Shift + long-press Space (there is no hold action 4).

## Layout and sizing rules

- **Bar height.** `barH()` (Settings, 20-48 dp, default 32) is the empty row under the keys (regular) and the grip row (floating). The toolbar is `toolH()` = 1.1 x `barH()` (`TOOLBAR_RATIO`). The upper half of the bottom row still acts as Space / Enter / ?123 (`KeyboardView.keyAt`).
- **Body height** = key rows (50 dp x Keyboard height %, x0.8 in landscape) + `barH()`. `keyRowH()` returns one key row's height (used by R8). Plates fill the body; the toolbar is outside it.
- **Floating mode** keeps the regular portrait proportions and only scales with width (`floatRatio()`).
- **Menu plate** (R9): up to 3 items in one row, 4-8 in two, more in three; tile = 4:3, `MENU_SCALE` of the biggest size that fits.
- **Toolbar buttons** have no background unless their plate / mode is on or they are pressed. Each is `TB_W` = 44 dp wide.

## Clipboard rules

- Text copies stay 6 hours (`sixHours()`), max 40 unpinned; pinned items stay until unpinned or deleted. Same text (ignoring `\r\n` and end spaces) is listed once and keeps its pin.
- Unpinning an item re-adds it as a fresh copy (R7): text or picture, top of the list, forgotten after the normal 6 hours. Pictures are pinned by file path (nothing is copied).
- Text cards sit in two columns (each under the shorter one) and fill their column (R12). Image tray: pinned pictures first, then unpinned pictures still inside their 6 hours, then up to 10 screenshots of the last 6 hours (R13; looked up in the background; only visible thumbnails are decoded).
- Clipboard capture runs from the service listener while AnyBoard is the active keyboard. Sensitive clips (API 33+) are skipped.

## Dictionary and typing

- English list about 8,750 common words and forms (rank = line number), Bangla about 3,600. One user file `anyboard_learned.txt` (re-read whenever the keyboard appears, it replaces what is in memory, so a deleted line is forgotten).
- Learning: a fix from the suggestion bar, a tap on the typed (left) suggestion, Backspace right after an auto-correction, or the same unknown word typed 3 times (6 if it looks like a typo). Auto-correct never touches a mid-sentence Capitalised word or an ALL-CAPS word.
- `word ,` becomes `word, `; a double space after a word becomes `. ` (not in password / e-mail / web-address fields). Backspace undoes an auto-correction.
- Suggestion bar: the down arrow opens up to 10 more matches (`viewMode 8`, `moreView()`, R8).

## Pinned items file (`Backup.kt`)

A header line, then one block per pinned item. Text: `>>> TEXT <time>` until the next line starting with `>>> `; picture: one line `>>> IMAGE <time> <path>`. A text line that itself starts with `>>>` is saved with one extra leading space and un-escaped when read. Every pin change goes `saveClips()` -> `clips.dat` -> (800 ms later) `Backup.sync()`; reads / writes are synchronized and atomic; a pending write is flushed when the keyboard closes. Restored texts are created pinned.

## History

- **Earlier sessions:** toolbar height, `°` `√` `_` on the plate, wide cross key, floating proportions, landscape bottom row, Select joystick fixes, larger dictionary, learned-words file, Avro key map, bars that scale with the keyboard, menu / toolbar polish, pins file fixes.
- **14 Dec 2026 (suggestion picks, same `AnyBoard.zip`; version number left at 0.3):** the owner reported that tapping a suggested word sometimes pasted nothing in all three modes, and that Avro was much worse. All in `AnyBoardService.kt`, each place has a `CHANGE [14 Dec 2026 ...]` comment with WHAT / WHY / WHEN and the OLD code.
  - *Taps that did nothing (all modes):* the suggestion bar was rebuilt whenever the suggestions changed, also between finger-down and finger-up, which removed the touched cell so no click came; and a press slightly longer than a tap fired the long-press "forget this word" and cancelled the click. *Fix:* the cell now picks on finger-up, the bar is not rebuilt while a finger is down on a cell (`suggDownAt` / `barDirty`), and the long-press forget on suggestions is removed (owner choice: no forgetting a learned word with one action; words can still be removed in "Edit learned words").
  - *Avro:* (1) apps that do not report their composing region made `onUpdateSelection` wipe the typed letters on every key, so the next letter replaced the one before; now the letters are kept while the converted word still stands right before the caret. (2) when the letters are dropped on purpose the old composing text is finished first, so later letters do not overwrite a word that stands elsewhere. (3) picking a suggestion used `commitText` only, which replaces the word only if the editor still holds it as composing text; now the word is made plain text, removed explicitly and the choice typed in, in one batch (no doubled word, no lost tap).
  - *English / Bijoy:* delete + commit + space now run as one batch after finishing any composing text, so an app's own composing region cannot undo part of it.
  - *When:* every tap on a suggestion. *Not compiled or run here.*
- **14 Dec 2026 (files folder, same `AnyBoard.zip`; version number left at 0.3):**
  - *What:* the app's shared files (pins file `anyboard_pins.txt`, learned words `anyboard_learned.txt`) are now read and written in `<phone storage>/AnyApps/AnyBoard/`. Before: `<phone storage>/AnyBoard/`. The path is one constant, `Backup.SHARED_DIR`, used by `Backup.autoFile()` and `LearnedFile.shared()`; the Settings text shows the new place.
  - *Why:* the owner moved the AnyBoard folder into a common folder `AnyApps` that holds the files of every app of the AnyApps family; the installed app must look where the files really are now.
  - *When:* every time the pins file or the learned-words file is opened or saved. If a file is missing in the new place but still exists in the old `AnyBoard/` folder, it is copied over once (the old one is left alone). Files inside the app's private area (`clips.dat`, `seen_words.txt`) are unchanged.
- **14 Dec 2026 (screenshots, same `AnyBoard_fixed_4` zip; version number left at 0.3):**
  - *What:* unpinned screenshots are remembered for 60 minutes only and at most 5 are shown (unpinned pictures already in the tray count toward the 5). R7 / R13 were changed to match. Copied text keeps 6 hours.
  - *Why:* the owner asked for a short, fresh screenshot tray, and screenshots were seen after their time was up.
  - *Cause of the stale screenshots:* (1) the tray drew the list kept in memory from an earlier lookup without checking age, and a later lookup that found fewer or no pictures only added to the tray and never removed the old ones; (2) unpinned picture clips were checked for age only when the keyboard started; (3) the suggestion-bar chip kept its remembered screenshot until the next lookup. *Fix:* each screenshot's time is now remembered (`shotTimes`), the age is checked every time the plate or chip is drawn, and a lookup first removes the live pictures drawn before. *When:* every time the clipboard plate or suggestion bar is drawn. See the `CHANGE [14 Dec 2026 ...]` comments.
- **14 Dec 2026 (owner choice, same `AnyBoard_fixed_4` zip; version number left at 0.3):** two one-tap buttons were removed from Settings: "Forget words the keyboard learned" (section 3) and "Clear clipboard history (keeps pinned items)" (clipboard section). *Why:* the owner does not want learned words or the clipboard history wiped explicitly by one tap. *When:* now and for good; the code was deleted (not commented out) and a short `OWNER CHOICE` comment stands in its place in `SettingsActivity.kt`. Learned words can still be removed on purpose by deleting a line in "Edit learned words"; unpinned clipboard items still expire after 6 hours. Not touched: the Delete entry in the clipboard long-press menu and the long-press on a suggestion that forgets that one word (ask if these should go too).
- **14 Dec 2026 (chained double taps + selection flicker, same `AnyBoard_fixed_4` zip; version number left at 0.3):**
  - *Chained double taps:* in `arrowTile`, a quick series of taps is now one step followed by double taps (`lastDown = now` after a double tap; it was reset to 0, so the series alternated step / double tap). *Why:* the owner wanted continuous tapping to act as several double taps. *When:* any tap within 260 ms of the previous one.
  - *Selection highlight flicker (mitigation, not confirmed on a phone):* the one thing every select way shares (Select plate, Space double-tap slide, Space swipe) is `setSelection` -> `onUpdateSelection` -> `refreshSugg()`. That asked the editor for text twice and rebuilt the bar views on every step. Now, while text is selected, `onUpdateSelection` clears the bar once and reads nothing; otherwise the refresh is delayed 60 ms (`suggRun`) so quick steps make one refresh. *When:* every selection update that is not typing. Comment block `CHANGE [14 Dec 2026, selection highlight flicker]` in `onUpdateSelection`. If the flicker stays, it comes from the app's own selection toolbar / highlight restarting on each `setSelection`, which the keyboard cannot change.
- **13 Dec 2026 (joystick rewrite, same `AnyBoard_fixed_4` zip; version number left at 0.3):** the owner reported that all four Select plate arrows (not only Up and Left) sometimes did odd things, and asked for a well-built block with a fixed rule set. R5 was replaced (see Protected requirements).
  - *What:* one new block in `AnyBoardService.kt` (comment header `NEW [13 Dec 2026, joystick rewrite]`) with `arrowTile` (tap / double tap / hold), `joyChar`, `joyWord`, `joyLine`, `joyPara`, `joyDoc`, `joyEdge`, `joyGo`, `joyFrom`, `isWordCh`. The old `arrowTile`, `moveLine`, `lineJump` and the four button lines in `editView` are commented out (marked `OLD (commented out, not deleted)`), not removed.
  - *Why:* Android gives an input method no call for "where does the wrapped line start / end". Research (Android reference for `ArrowKeyMovementMethod` / `BaseMovementMethod`) found no ready-made snippet for an IME, only the editor's own actions (`up()` = one line, `lineStart()` / `lineEnd()`). So everything that depends on word wrap (visual line up / down, visual line start / end) is done by sending the editor its own DPAD_UP / DPAD_DOWN / MOVE_HOME / MOVE_END key (with Shift while selecting). Everything else (character, word, line break, text start / end) is computed from the text and the editor's LIVE selection and written with ONE `setSelection(anchor, end)`. The old arrows mixed cached caret numbers with these calls, which is why they misbehaved separately.
  - *When:* on every press of an arrow. Double tap = two presses within 260 ms; hold = 550 ms. The first press of a double tap already moves (no waiting), the double tap then works from there.
  - *Known limits:* (1) fast repeated tapping is one step followed by double taps (changed 14 Dec 2026 on the owner's request; before it alternated step / double tap); the window is `JOY_DBL_MS`. (2) "First / last line" for Up / Down is judged from the text (no line break and fewer than `JOY_EDGE_CHARS` = 28 characters to the text start / end), because the keyboard cannot see the wrapping; in a very narrow field this can jump to the text start / end one line early. (3) Not compiled or run here.
- **13 Dec 2026 (fix round, `AnyBoard_fixed_4`; version number left at 0.3):** three problems reported by the owner after testing `AnyBoard_fixed_3`. All three were changed in `AnyBoardService.kt`. Each changed place has a comment block right above it that starts with `CHANGE [13 Dec 2026, fix N ...]` and says WHAT / WHY / WHEN, the same as below (search the file for `CHANGE [`): `insertImage` (fix 1), `spaceIfAtEnd` (fix 2), `moveBy`, `moveByKey`, `moveLine`, `lineStart`, `arrowTile` (fix 3a-3d). Where useful the old behaviour is noted as OLD.
  1. **Picture from the clipboard plate pasted odd text in apps that do not take pictures.**
     - *What:* `insertImage()` no longer puts anything on the system clipboard when the app refuses the picture; it shows the short message "This app can't take pictures from the keyboard".
     - *Why:* the app refused `commitContent`, so the old fallback copied the picture's `content://` address to the clipboard. A later paste in such an app turned that address into plain text, which looked like random clipboard text.
     - *When:* it applies only when `commitContent` returns false (the target app does not accept images). Apps that accept pictures behave as before.
  2. **Tapping a suggestion did not add a space after the word.**
     - *What:* `spaceIfAtEnd()` now adds a space unless the next character is already a space / new line or a closing mark (`. , ; : ! ? ) ] } \" '` and `।`). R17 above was changed to match (owner request).
     - *Why:* the old rule added the space only when nothing at all followed the cursor. Many apps (web fields, chat boxes) report a hidden character after the cursor even at the end of the text, so the rule was never true there. The "never a second space, never before . ," protection is kept.
     - *When:* after every pick from the suggestion bar or the more-suggestions list, in English, Avro and Bijoy.
  3. **Select plate: Up and Left arrows acted oddly from time to time.** Two causes were found and fixed; the app was not run, so a third cause cannot be ruled out.
     - *Stale position:* `moveBy()` (Left / Right without Select) trusted its own remembered position for 600 ms. After Up / Down, a hold-jump or typing inside that time, the next Left jumped back to the old place. It now reads the editor's live caret on every press (`readSel`). `moveLine()` (Up / Down), `moveByKey()`, `lineStart()` and `lineEnd()` also use the live caret instead of the cached `selA` / `selB`, which can arrive late from `onUpdateSelection`.
     - *Slow taps:* an arrow held for 450 ms counts as a hold and jumps to the line / text start or end, so a slightly slow tap sometimes jumped. The hold time is now 550 ms and a pending hold is cancelled when a new press starts (`arrowTile`). (R5 was later replaced, see the joystick rewrite entry above.)
     - *When:* applies on every press of the Select plate arrows; the joystick was then rewritten, see the entry above.
- **13 Dec 2026 (learned words):** the owner's `anyboard_learned.txt` from the phone was checked against the bundled lists. 19 new lines were added to `assets/en_autocorrect.txt` (typos `blod fike okah shkuld sybol tge tgem uoy u mentfion chanes` and the real words `clipboard divider folly layout messed niche screenshots width` marked correct). Left out on purpose: `ur` and `ure` (could mean "your" or "you're"), the personal name `bishoy`, and six misspellings that had been saved as "correct" (`learnes probablu requirment sixe symbil tbing`). The seed is copied to a phone only when its learned-words file does not exist yet; an existing file keeps its own lines.
- **13 Dec 2026:** R11-R16 added (Select plate in two button columns, full-width clipboard cards with a small pin, unpin for pictures, screenshots limited to 6 hours, wider clipboard / select icons, digit symbols on the plate, symbols on z x c n). R17 (suggestions read the whole word). Bug fixes: picking a suggestion in the middle of a text no longer leaves a double space; `Prefs.put` no longer drops Float / Long values; hold-to-repeat (Backspace, arrows) stops if the plate is replaced while a finger is down; the Select plate no longer wraps into a lone second column on a short keyboard.
- **12 Dec 2026 (recovery):** three versions existed. The newest (functionality: suggestion list, toolbar, clipboard layout, dictionary, auto-correct switch, logging) had its symbol plate, behind-letter symbols and digit popups rearranged or removed. The symbol data of the "good" version was restored into it (R1-R3), the double tap on the Select plate was removed (R5), and R4, R6-R10 were added. Nothing else was changed on purpose.

## Known issues and risks

- **Not compiled or run** in the environment where the latest changes were written (no Kotlin compiler): build with GitHub Actions and report any error.
- Home / End read at most 5,000 characters around the caret (a single line longer than that stops there).

## Build

```
gradle assembleDebug        # JDK 17, Gradle 8.7
# APK: app/build/outputs/apk/debug/app-debug.apk
```

Or push to GitHub and download the `AnyBoard-debug` artifact. Enable the keyboard under Languages & input -> On-screen keyboard, then open the AnyBoard app for Settings.
