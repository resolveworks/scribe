# Scribe

Scribe is a small, privacy-first voice input keyboard for Android. I wrote it
mostly for personal use because I wanted a good voice keyboard for the latest
GrapheneOS.

When Scribe is selected, it listens while the keyboard is visible and inserts
speech into the focused text field. Partial results appear as composing text;
finished lines are committed automatically.

Speech recognition is provided by
[Sherpa-ONNX](https://github.com/k2-fsa/sherpa-onnx) and runs entirely on
the device.

## Current scope

- English (en-US) dictation
- Live partial transcription
- Delete, enter, and return-to-previous-keyboard controls
- Android 16 (API 36) or newer
- Two downloadable English models, selectable in setup
- No transcript history, cloud services, or conventional keyboard

This is an intentionally minimal, personal-use project rather than a polished
general-purpose keyboard.

## Setup

1. Install and open Scribe.
2. Enable it in Android's keyboard settings.
3. Grant microphone permission.
4. Download Zipformer 20M (~45 MB) or Zipformer2 (~74 MB). The first download
   becomes active automatically.
5. Select Scribe as the current keyboard and start speaking.

To switch models, open Scribe's setup app, download the other model if needed,
and tap **Use**. Both downloads are kept on the device. The new selection takes
effect the next time the keyboard opens. Internet access is needed only for
model downloads; recognition and switching between installed models work offline.

## Privacy

Audio and transcripts are never logged, stored, or uploaded. The app's internet
permission is used only for model downloads.

## Build

Requires JDK 17 and the Android API 37 SDK.

```bash
./gradlew spotlessCheck test assembleDebug lintDebug
```

Gradle downloads the pinned Sherpa-ONNX Android AAR from the upstream GitHub
release. The ARM64 APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

## License

Scribe is licensed under the [GNU GPLv3](LICENSE). See
[THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md) for dependency attribution.
