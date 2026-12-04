# Scribe

A privacy-first Android voice keyboard (IME) built on Sherpa-ONNX.
Deliberately an MVP — see the hard rules before adding scope.

## Scope / MVP

- A voice-input IME, always listening while the keyboard is shown: live
  hypotheses are composing text, and recognizer endpoints commit segments.
- A minimal Compose setup activity: enable the IME, grant the microphone
  permission, and download and select a speech model. Default Material 3
  look, dynamic system colors, no custom styling.
- English (en-US), on-device streaming recognition only.

Out of scope: broader settings screens, custom model imports, other
languages, non-voice keyboards, transcript history, cloud services.

## Architecture / layout

- `app/src/main/kotlin/works/resolve/scribe/`
  - `ScribeInputMethodService.kt` — the IME host: starts a dictation session
    when the input view starts, reads the selected model on the single
    worker, and routes results only to the session's editor. `DictationState`
    drives the input view.
  - `MainActivity.kt`, `ui/setup/SetupScreen.kt`, `ui/ime/ImeKeyboard.kt`,
    `ui/theme/` — the Compose setup flow and minimal IME UI.
  - `SpeechModels.kt`, `ModelSetup.kt` — the pinned model catalog, on-device
    model files and selection, and process-scoped setup operations.
  - `DictationEngine.kt` — our `AudioRecord` capture feeds Sherpa's streaming
    recognizer on a separate decode thread; recognizer lifecycle and joins
    run on the service worker.
  - `ime/ImePolicies.kt` — pure policy helpers for editor actions and text
    edits; put new editing policy here, not in the service.
- `app/src/main/res/` — icons and `xml/input_method.xml` (single en-US
  voice subtype).

## Commands

```bash
./gradlew spotlessCheck test assembleDebug lintDebug
```

Debug APK: `app/build/outputs/apk/debug/app-debug.apk`.

## Authoritative references

- [Sherpa-ONNX](https://github.com/k2-fsa/sherpa-onnx) — use the Kotlin API
  and streaming examples at the release tag pinned in version catalog.
- Local upstream checkout: `~/Projects/sherpa-onnx/`.

## Hard rules

- **Android 16 (API 36) floor** (minSdk = 36; compileSdk = targetSdk =
  newest). No compatibility branches, `Build.VERSION` guards, or lowering
  minSdk below 36.
- **Toolchain stays bleeding-edge.** Never downgrade AGP, Kotlin, Gradle,
  or libraries to fix something — find the current-API way.
- **Never call Sherpa on the main thread.** Load/release the recognizer on
  the service's serialized worker. One decoder thread owns the stream;
  join it without a timeout before releasing or replacing its recognizer.
- **A hypothesis is not a final.** Compose partials, commit only recognized
  finals, and discard stale callbacks when the editor/session changes.
- **Never log or persist transcripts or audio.** Recognition is on-device;
  the INTERNET permission exists only for model downloads.
- **IME UI stays minimal:** one ComposeView from `onCreateInputView()`,
  standard Material 3 components, no Fragments or persistent UI state.
