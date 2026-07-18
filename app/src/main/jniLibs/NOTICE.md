# Native runtime provenance

The native libraries in `arm64-v8a/` were extracted unchanged from the official
`sherpa-onnx 1.13.4` QNN Android demonstration APK for the Japanese Moonshine
base 5-second model.

- `libsherpa-onnx-jni.so` and `libonnxruntime.so` are used by sherpa-onnx.
- `libQnnHtp*.so` and `libQnnSystem.so` are Qualcomm QNN redistributable
  runtime components required to use the phone's HTP/NPU.
- Only the V81 HTP stub and skeleton needed by Snapdragon SM8850 are included.
- Speech and translation model weights are deliberately not bundled in the APK.

Upstream project: https://github.com/k2-fsa/sherpa-onnx

