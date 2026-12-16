# Opensolr Keys

A keyboard for Android that looks and feels like the iOS keyboard, and does nothing else.

- No network permission. Nothing you type ever leaves the phone.
- No accounts, no analytics, one library (AndroidX Autofill, the look of the autofill suggestions on the bar). One APK of about 13 MB, dictionaries included.
- Big keys with square corners, letters and digits all the same size, with the iOS layout and a number row, drawn in Inter Display Bold, a round return key, key preview and long-press symbols and accents (Romanian diacritics first).
- The 123 and #+= pages keep the same five rows as the letters, so the keyboard never changes size.
- A number pad for every field that takes numbers: large, equal square keys, the digits with minus, plus, period and comma, as tall as the letters. Slash and colon are held on a number's pad, star and hash on a phone number's, marked on their keys; dates and times have slash and colon in sight. **ABC** on the bar opens the letters, **Numpad** brings the pad back.
- On a tablet or an unfolded phone, a switch beside the hide button makes the keyboard whole, split in two halves or floating, kept for landscape and for portrait. On a phone in landscape the keys float over the app; a floating keyboard is moved by the bar on its top and resized by its bottom left corner.
- Every key with more behind a long press shows it: its symbol in the corner, or three small dots.
- Context-aware autocorrect from offline word and word-pair tables (English, Romanian): Romanian diacritics restored by context (`ca si` → `ca și`, and `este ca` is revised once the next word is known), English confusables (`their/there`, `its/it's`) and contractions (`dont` → `don't`), typos weighed by how near the keys are (`hwllo` → `hello`, `tommorow` → `tomorrow`), two words typed as one (`alot` → `a lot`, `nustiu` → `nu știu`). Backspace undoes a correction and the × on a suggestion refuses it.
- Your own words: a correction refused, a word added with **+** on the bar, a word corrected by hand and an unknown word in a text you sent are kept, never corrected again and suggested first; a typo of one is fixed to it. The list is yours to edit.
- Word suggestions on the bar while typing: the correction the space key would make, then the words the typed letters may be the start of, picked by the word before. The suggestion comes back for the word under the cursor and for a selection.
- Emoji picker with every Unicode emoji the phone can draw, a Recent tab and search, plus emoji suggestions while typing, in English and Romanian, for words (`hmm`, `oops`, `lol`, `multumesc`), emoticons (`:)`, `:))`, `<3`, `:P`) and `:names` (`:facepalm`).
- The copied text waits on the bar, one tap from being pasted, and so do the suggestions of the autofill service (Android 11 or newer).
- Login codes from SMS, email and chat notifications, copied and typed into the code field that is open. Only with notification access, which is yours to give in Android, and only on the phone.
- Emoji and hide buttons in the bottom corners: beside the gesture line with gesture navigation, above the bar when the phone or tablet navigates with buttons. Held, the emoji button raises the settings and a link to https://opensolr.com.
- The system tap sound with its own volume, a short key tap with its own strength (one for every character a held delete removes), key size and bottom offset. Settings, your words and recent emoji can be saved to a file and loaded on another phone.

## Build

```
./gradlew assembleRelease
```

Put a `signing.properties` next to `build.gradle.kts` to sign the release build (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`).

## Third party

Word and word-pair counts computed from the OPUS OpenSubtitles2018 corpora and the Leipzig Corpora Collection (news and Wikipedia), word forms from the Hunspell dictionaries in the LibreOffice dictionaries repository (ro_RO, en_US, en_GB); the build scripts are in `tools/dict/`. Key font [Inter](https://github.com/rsms/inter) Display Bold (SIL Open Font License), emoji data from [gemoji](https://github.com/github/gemoji) (MIT), emoji keywords also from the [Unicode CLDR](https://github.com/unicode-org/cldr) annotations (Unicode License) and [emojilib](https://github.com/muan/emojilib) (MIT); the build script and the hand-picked words and emoticons are in `tools/emoji/`. Licenses and notices in `third_party/`.
