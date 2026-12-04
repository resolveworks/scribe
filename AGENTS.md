# Scribe

A privacy-first Android voice keyboard (IME) built on Sherpa-ONNX.
Deliberately an MVP — see the hard rules before adding scope.

## Scope / MVP

- A voice-input IME, always listening while the keyboard is shown. Streaming
  recognizers compose live hypotheses and commit at endpoints. Non-streaming
  recognizers commit finalized speech segments detected by Sherpa's VAD.
- A minimal Compose setup activity: enable the IME, grant the microphone
  permission, and download and select a speech model. Default Material 3
  look, dynamic system colors, no custom styling.
- On-device, multilingual recognition with the standard Sherpa Android runtime.
  Downloads are limited to Scribe's curated streaming catalogue, filterable by
  language. Previously installed models remain usable.

Out of scope: broader settings screens, custom model imports, hardware-specific
runtimes, non-voice keyboards, transcript history, cloud services.

## Architecture / layout

- `app/src/main/kotlin/works/resolve/scribe/`
  - `ScribeInputMethodService.kt` — the IME host: starts a dictation session
    when the input view starts, reads the selected model on the single
    worker, and routes results only to the session's editor. `DictationState`
    drives the input view.
  - `MainActivity.kt`, `ui/setup/SetupScreen.kt`, `ui/ime/ImeKeyboard.kt`,
    `ui/theme/` — the Compose setup flow and minimal IME UI.
  - `ModelCatalog.kt`, `SpeechModel.kt`, `SherpaPresets.kt` — the local streaming
    catalogue and its CPU configs (bundled presets or explicit configurations).
    Resolve model paths into app-private storage and keep legacy installs usable.
  - `SpeechModels.kt`, `ModelSetup.kt` — direct official archive downloads,
    installation, selection, and process-scoped setup operations.
  - `DictationEngine.kt` — one `AudioRecord` capture path for Sherpa's streaming
    recognizer or offline recognizer plus Silero VAD. Decode on a separate
    thread; recognizer lifecycle and joins run on the service worker.
  - `ime/ImePolicies.kt` — pure policy helpers for editor actions and text
    edits; put new editing policy here, not in the service.
- `app/src/main/res/` — icons and `xml/input_method.xml` (one voice subtype,
  with no fixed language).

## Commands

```bash
./gradlew spotlessCheck test assembleDebug lintDebug
```

Debug APK: `app/build/outputs/apk/debug/app-debug.apk`.

## Authoritative references

- [Sherpa-ONNX](https://github.com/k2-fsa/sherpa-onnx) — use the Kotlin API
  and upstream examples at the release tag pinned in the version catalog.
- Local upstream checkout: `~/Projects/sherpa-onnx/`.

## Hard rules

- **Android 16 (API 36) floor** (minSdk = 36; compileSdk = targetSdk =
  newest). No compatibility branches, `Build.VERSION` guards, or lowering
  minSdk below 36.
- **Toolchain stays bleeding-edge.** Never downgrade AGP, Kotlin, Gradle,
  or libraries to fix something — find the current-API way.
- **Never call Sherpa on the main thread.** Load/release native recognizers
  and VAD on the service's serialized worker. One decoder thread handles
  inference; join it without a timeout before releasing or replacing them.
- **A hypothesis is not a final.** Compose partials, commit only recognized
  finals, and discard stale callbacks when the editor/session changes.
- **Never log or persist transcripts or audio.** Recognition is on-device;
  the INTERNET permission exists only for model downloads.
- **IME UI stays minimal:** one ComposeView from `onCreateInputView()`,
  standard Material 3 components, no Fragments or persistent UI state.
