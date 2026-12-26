# Opensolr Keys

The best keyboard for Android, built to be the fastest. Fully offline, free, open source, no ads.

[Google Play](https://play.google.com/store/apps/details?id=com.opensolr.keys) ·
[Download the APK](https://github.com/phpcip/opensolr-keys/releases/latest/download/opensolr-keys.apk) ·
[Documentation](https://opensolr.com/opensolr-keys-docs)

## What it does

- **No lag.** It answers every touch in under a millisecond, with no late frames, also on the first key after a pause (measured on a Poco F8 Ultra; the touch panel and the display of the phone add their own time).
- **Big keys** with slightly rounded corners and room between them, rows of equal height, round 123 and return keys, a number row, a balloon over the pressed key, and symbols and accents on a long press (Romanian diacritics first). A key with more behind a long press shows it. The symbol pages keep the same size as the letters.
- **A number pad** for every field that takes numbers. **ABC** on the bar opens the letters, **Numpad** brings the pad back.
- **Whole, split or floating.** On a tablet or an unfolded phone, a switch beside the hide button changes it, kept for landscape and for portrait. On a phone in landscape the keys float over the app. Move a floating keyboard by the bar on its top, resize it by its bottom left corner.
- **Autocorrect** for English and Romanian, offline: diacritics, contractions, typos, two words typed as one. Backspace undoes a correction and the × on a suggestion refuses it.
- **Your own words.** A correction you refused, a word you added with **+** on the bar or corrected by hand is kept, never corrected again and suggested first. The list is yours to edit.
- **Word suggestions** on the bar while you type.
- **Emoji**, with a Recent tab and search, and suggestions while you type, for words, emoticons (`:)`, `<3`) and names (`:facepalm`).
- **Paste and autofill.** The copied text waits on the bar, one tap from being pasted, and so do the suggestions of the autofill service (Android 11 or newer).
- **Login codes** from SMS, email and chat notifications, copied and typed into the code field that is open. Only if you give the app notification access in Android.
- **Shift as you tapped it.** It stays that way until the next letter. Two quick taps, with no letter between them, keep the capitals on.
- **Settings** for sound, vibration, key size and bottom offset. Hold the emoji button to open them. Settings, your words and recent emoji can be saved to a file and loaded on another phone.

## Install

Android 8.0 or newer. The app is free and needs no account.

1. Install it from [Google Play](https://play.google.com/store/apps/details?id=com.opensolr.keys), or download [opensolr-keys.apk](https://github.com/phpcip/opensolr-keys/releases/latest/download/opensolr-keys.apk) on your phone and allow the install when Android asks.
2. Open **Opensolr Keys** and, under **Setup**, tap **Enable keyboard** and switch it on.
3. Tap **Choose keyboard** and pick Opensolr Keys.

## Your data

The app has no network permission: nothing you type leaves the phone. No accounts, no analytics. Login codes are read only on the phone.

## Build from source

```
./gradlew assembleRelease
```

JDK 17 or newer and the Android SDK platform 36 are needed. Put a `signing.properties` next to `build.gradle.kts` to sign the release build (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`). Never commit it.

## Third party

Word and word-pair counts computed from the OPUS OpenSubtitles2018 corpora and the Leipzig Corpora Collection (news and Wikipedia), word forms from the Hunspell dictionaries in the LibreOffice dictionaries repository (ro_RO, en_US, en_GB). Key font [Inter](https://github.com/rsms/inter) Display Bold (SIL Open Font License), emoji data from [gemoji](https://github.com/github/gemoji) (MIT), emoji keywords also from the [Unicode CLDR](https://github.com/unicode-org/cldr) annotations (Unicode License) and [emojilib](https://github.com/muan/emojilib) (MIT). Licenses and notices in `third_party/`.
