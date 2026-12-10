# Scribe

Scribe is a small, privacy-first voice input keyboard for Android. I wrote it
mostly for personal use because I wanted a good voice keyboard for the latest
GrapheneOS.

When Scribe is selected, it starts listening as soon as the keyboard opens.
Tap the center microphone button to pause, and tap it again to resume. A short
haptic tap lets you know when the microphone is ready. Text appears in the
focused field as you speak and is committed when the recognizer detects the end
of a phrase.

Speech recognition is provided by
[Sherpa-ONNX](https://github.com/k2-fsa/sherpa-onnx) and runs entirely on
the device.

## Current scope

- Multilingual dictation, depending on the selected model
- A curated streaming Sherpa-ONNX model catalogue, including Mandarin–English X-ASR
- Delete, enter, and return-to-previous-keyboard controls
- Android 13 (API 33) or newer (ARM64)
- No transcript history, cloud services, or conventional keyboard

Scribe works only as a keyboard, not as a standalone speech recognition
provider for other apps. This is an intentionally minimal, personal-use project
rather than a polished general-purpose keyboard.

## Setup

1. Install and open Scribe.
2. Enable it in Android's keyboard settings.
3. Grant microphone permission.
4. Choose a language in the model picker and download a model. The first
   download becomes active automatically if no installed model is already active.
5. Select Scribe as the current keyboard and start speaking.

Once loaded, the model stays warm across keyboard switches while Android keeps
Scribe's process alive. Switching away stops dictation and closes the microphone;
returning starts a fresh session. If Android reclaims the process, the next
session loads the model again.

Turn on **Remove animations** in Android's accessibility settings to hide the
keyboard's live microphone halo. The microphone icon still shows its status,
and dictation and live text updates work as usual.

To switch models, open Scribe's setup app, download the other model if needed,
and tap **Use**. Installed models stay on the device. The new selection takes
effect the next time the keyboard opens. Internet access is needed only for
model downloads; browsing, recognition, and switching between installed models
work offline.

The [catalogue](app/src/main/kotlin/works/resolve/scribe/ModelCatalog.kt) ships
with Scribe. It lists 34 streaming variants and downloads their original
archives directly from Sherpa's official `asr-models` release on GitHub.
The language dropdown filters the list; it doesn't set the recognizer's
language. Only models in the catalogue can be selected. If your previous
selection was outside the catalogue, choose a supported model in setup. Scribe
doesn't delete old downloads.

The catalogue uses Sherpa's CPU configurations. Device testing is still needed
for both FP16 Mandarin Zipformer CTC variants and for Indonesian and Thai with
PengChengStarling, since Sherpa doesn't apply its original language prompts.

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
