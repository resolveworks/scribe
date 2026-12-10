# Scribe

A privacy-first Android voice keyboard (IME) built on Sherpa-ONNX.
Deliberately an MVP — see the hard rules before adding scope.

## Scope / MVP

- A voice-input IME that starts listening when the keyboard opens, with a mic
  button to pause or resume. Streaming recognizers compose live hypotheses and
  commit at endpoints.
- A minimal Compose setup activity: enable the IME, grant the microphone
  permission, and download and select a speech model. Default Material 3
  look, dynamic system colors, no custom styling.
- On-device, multilingual recognition with the standard Sherpa Android runtime.
  Only Scribe's curated streaming catalogue is supported. Filter it by language.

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
    Resolve model paths into app-private storage.
  - `SpeechModels.kt`, `ModelSetup.kt` — direct official archive downloads,
    installation, selection, and process-scoped setup operations.
  - `DictationEngine.kt`, `RecognizerCache.kt` — one warm Sherpa recognizer per
    process. The IME starts/stops microphone sessions on the shared serial worker;
    inference runs on a separate decoder thread.
  - `ime/ImePolicies.kt` — pure policy helpers for editor actions and text
    edits; put new editing policy here, not in the service.
- `app/src/main/res/` — icons and `xml/input_method.xml` (one voice subtype,
  with no fixed language).

## Commands

```bash
./gradlew spotlessCheck test assembleDebug lintDebug
```

Debug APK: `app/build/outputs/apk/debug/app-debug.apk`.

## Release

Increment `versionCode` and set `versionName` in `app/build.gradle.kts` in a
version-bump commit on `main`. Tag that commit `v<versionName>`, push `main`
and the tag, then publish the GitHub release. Publishing triggers
`.github/workflows/release.yml`, which builds, signs, and uploads the APK.

Once GitHub confirms the release is published, report it and share the release
link. Do not wait for or poll GitHub Actions or the APK upload unless explicitly
asked. The signed APK may not be available yet.

## Authoritative references

- [Sherpa-ONNX](https://github.com/k2-fsa/sherpa-onnx) — use the Kotlin API
  and upstream examples at the release tag pinned in the version catalog.
- Local upstream checkout: `~/Projects/sherpa-onnx/`.

## Hard rules

- **Toolchain stays bleeding-edge.** Never downgrade AGP, Kotlin, Gradle,
  or libraries to fix something — find the current-API way.
- **Never call Sherpa on the main thread.** Load/release native recognizers
  on the shared dictation worker. One decoder thread handles inference; join it
  without a timeout before reusing or replacing the recognizer.
- **A hypothesis is not a final.** Compose partials, commit only recognized
  finals, and discard stale callbacks when the editor/session changes.
- **Never log or persist transcripts or audio.** Recognition is on-device;
  the INTERNET permission exists only for model downloads.
- **IME UI stays minimal:** one ComposeView from `onCreateInputView()`,
  standard Material 3 components, no Fragments or persistent UI state.
