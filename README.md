# Narra

An Android book reader that reads your books aloud in a natural neural voice, entirely on the phone.

- **Formats:** PDF, EPUB, MOBI / AZW / AZW3 (DRM-free), TXT
- **Languages:** English and Spanish (detected per book, switchable in the player)
- **Voice:** two neural engines running through sherpa-onnx, switchable in the player: Kokoro ("Natural", the default) and Supertonic 3 ("Fast", for phones where Kokoro cannot keep up). Free, offline, no account, no data leaves the phone
- **Player:** follows along sentence by sentence, tap any sentence to jump, chapters, speed 0.7×–2×, sleep timer, lock-screen and headset controls, remembers your place

## Get the app (no computer needed after setup)

Every push to `main` builds the app on GitHub and publishes it under **Releases**.

1. On the phone, open this repository's **Releases** page and tap **Narra.apk** (about 530 MB, both voices are included).
2. Open the downloaded file. Android asks once to allow installs from the browser: allow it and tap Install.
3. Open Narra, tap **Add book**, pick a file.

New builds install over the old one and keep the library.

## Build it yourself

Needs JDK 17 and the Android SDK (Android Studio brings both).

```
./gradlew fetchVoiceEngine   # one time: downloads the voice engine and models (~500 MB)
./gradlew assembleRelease    # app/build/outputs/apk/release/app-release.apk
```

## How it is put together

| Part | Where |
| --- | --- |
| Book parsing (EPUB, MOBI, TXT, PDF text clean-up, sentence splitting) | `app/src/main/kotlin/com/narra/reader/parse` |
| Library storage, import, reading position | `.../data/Library.kt` |
| Voice engine wrapper | `.../tts/TtsEngine.kt` |
| Background playback, notification, sleep timer | `.../playback/PlaybackService.kt` |
| Screens (Jetpack Compose) | `.../ui` |

## Known limits

- Scanned PDFs (pictures of pages) have no text to read.
- Copy-protected (DRM) Kindle and EPUB books cannot be opened. Kindle books using HUFF/CDIC compression are not supported.
- Built for 64-bit ARM phones (anything from the last several years).
- The signing key in `keystore/` is public on purpose so every build can update the last one. Replace it before publishing to an app store.

## Licenses

App code: yours to use as you like. Voice runtime: sherpa-onnx (Apache-2.0). Voice models: Kokoro-82M (Apache-2.0) and Supertonic 3 by Supertone (OpenRAIL-M). PDF text extraction: PdfBox-Android (Apache-2.0).
