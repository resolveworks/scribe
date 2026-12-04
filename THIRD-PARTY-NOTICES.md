# Third-party notices

This project includes software developed by third parties under their own
license terms. The licenses below apply to those portions and are not
changed by this project's license (GPL-3.0).

- [Sherpa-ONNX](https://github.com/k2-fsa/sherpa-onnx) provides the Android
  speech recognition runtime, under the
  [Apache License 2.0](app/src/main/assets/licenses/Apache-2.0.txt).
- [ONNX Runtime](https://github.com/microsoft/onnxruntime) is statically linked
  into the Sherpa-ONNX Android library and is licensed under the
  [MIT License](app/src/main/assets/licenses/onnxruntime-MIT.txt).
- [Apache Commons Compress](https://commons.apache.org/proper/commons-compress/)
  reads the upstream model archives. It and its Commons dependencies are
  licensed under the [Apache License 2.0](app/src/main/assets/licenses/Apache-2.0.txt);
  see their [notices](app/src/main/assets/licenses/Apache-Commons-NOTICE.txt).
- Speech models are downloaded separately from the upstream
  [Sherpa-ONNX ASR releases](https://github.com/k2-fsa/sherpa-onnx/releases/tag/asr-models).
  Model terms and attribution vary; see the
  [upstream model documentation](https://k2-fsa.github.io/sherpa/onnx/pretrained_models/index.html).
- [Silero VAD](https://github.com/snakers4/silero-vad) is bundled as the
  [`silero_vad.onnx` asset from Sherpa-ONNX](https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx)
  under the [MIT License](app/src/main/assets/licenses/silero-vad-MIT.txt).
