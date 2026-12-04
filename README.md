# Scribe

Scribe is a small, privacy-first voice input keyboard for Android. I wrote it
mostly for personal use because I wanted a good voice keyboard for the latest
GrapheneOS.

When Scribe is selected, it listens while the keyboard is visible and inserts
speech into the focused text field. Streaming models show live composing text.
Non-streaming models wait for a pause and then insert the whole segment.

Speech recognition is provided by
[Sherpa-ONNX](https://github.com/k2-fsa/sherpa-onnx) and runs entirely on
the device.

## Current scope

- Multilingual dictation, depending on the selected model
- Streaming and non-streaming Sherpa-ONNX models, including Chinese–English X-ASR
- Delete, enter, and return-to-previous-keyboard controls
- Android 16 (API 36) or newer (ARM64)
- No transcript history, cloud services, or conventional keyboard

This is an intentionally minimal, personal-use project rather than a polished
general-purpose keyboard.

## Setup

1. Install and open Scribe.
2. Enable it in Android's keyboard settings.
3. Grant microphone permission.
4. Search the model picker and download a model. The first download becomes
   active automatically. The first non-streaming install also downloads the
   shared Silero voice activity model.
5. Select Scribe as the current keyboard and start speaking.

To switch models, open Scribe's setup app, download the other model if needed,
and tap **Use**. Installed models stay on the device. The new selection takes
effect the next time the keyboard opens. Internet access is needed only for
model downloads; both recognition modes and model switching work without it.

The picker is generated from Sherpa's upstream examples and release metadata,
not maintained as a separate model list. It displays the CPU models for which
those sources provide an Android-compatible configuration and a matching release
archive. It isn't a browser for every asset in Sherpa's releases.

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

The generated model snapshot is checked in; regular builds don't need a Sherpa
source checkout. To refresh it, run `tools/generate-sherpa-catalog.py` with
Python 3.11+ and the pinned Sherpa source in `~/Projects/sherpa-onnx`, or pass
`--sherpa` with the checkout path. Update the generator's pinned source along
with the runtime version. Don't edit individual generated entries by hand.

## License

Scribe is licensed under the [GNU GPLv3](LICENSE). See
[THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md) for dependency attribution.
