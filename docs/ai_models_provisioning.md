# HORUS AI Models Provisioning & Validation Guide (Phase 3)

## 1. App-Private Model Directory
- Path: `context.filesDir/ai_models` (`/data/data/com.horus.audiocompanion/files/ai_models`)
- Package ID: `com.horus.audiocompanion` (debuggable builds only for `run-as` provisioning).
- **Security Policy:** Model files are untrusted data, never executable plugins. Arbitrary `.so` libraries or native code are strictly prohibited.

## 2. Versioned Model Manifest (`AiModelManifest`)
Defined in `app/src/main/java/com/horus/audiocompanion/ai/HorusNeuralRuntimeBackends.kt`:
- `manifestVersion`: `Int` (current: `1`)
- `modelId`, `displayName`, `modelVersion`, `fileName`
- `format`: `AiModelPackFormat.ONNX` (`.onnx`) or `AiModelPackFormat.TFLITE` (`.tflite`)
- `backendType`: `HorusAiBackendType.SHERPA_ONNX` or `HorusAiBackendType.LITERT_TFLITE`
- `capability`: `HorusAiCapability`
- `sourceUrl`, `sourceRevision`, `license`
- `expectedSha256Hex`, `maxBytes`
- `sampleRateHz` (`8000..48000`), `channelCount`
- `inputNames`, `outputNames`, `inputShape`, `outputShape`, `allowDynamicBatch`
- `preprocessingNote`, `postprocessingNote`, `minRuntimeVersion`, `limitations`, `isTestOnlyFixture`

## 3. Mandatory Validation Pipeline (`AiModelPackRegistry` + Backend Loader)
1. Non-empty ID/filename, path-traversal (`..`, `/`, `\`) rejection, canonical-path / symlink escape check (`canonicalFile.path.startsWith(modelsDir.canonicalFile.path + File.separator)`).
2. Extension & backend-format compatibility check.
3. File-size bounds check (`0 < size <= maxBytes` and `<= memoryBudgetBytes`).
4. Streaming SHA-256 verification using a fixed 8 KB buffer (low-RAM safe).
5. Format validation:
   - `.tflite`: verifies `TFL3` FlatBuffer header + real `Interpreter` tensor inspection.
   - `.onnx`: no fake fixed magic-byte rule; validated directly by `OrtEnvironment.createSession(...)` + `session.inputInfo` / `session.outputInfo`.
6. Tensor name, rank, and dimension contract verification against `AiModelManifest`.

## 4. Verified Test-Only Fixture (Executed in `HorusOmniPhase3AiRuntimeTest`)
- **Model ID:** `horus_test_relu_v1` (`isTestOnlyFixture = true`)
- **Format / Runtime:** ONNX IR v7 / opset 13 (`Relu`), `com.microsoft.onnxruntime:onnxruntime:1.19.2` (CPU)
- **License:** MIT (generated deterministically in unit test)
- **Verified Tensor Contract:** Input `input_x` `FLOAT [1, 4]` → Output `output_y` `FLOAT [1, 4]`
- **Verified Test Vector:** `[-2.5, 0.0, 3.25, NaN]` → sanitized `NaN` count = `1`, output = `[0.0, 0.0, 3.25, 0.0]`.
- **Limitation:** Test-only fixture proving ONNX Runtime session load, metadata validation, sanitization, and real execution. Does NOT represent a production VAD or audio-classification model.

## 5. Reproducible Provisioning Tool (`tools/provision_ai_models.ps1`)
Verified production model package provisioned in Phase 4:
- **Upstream Repository:** `https://github.com/breizhn/DTLN` (MIT License)
- **Pinned Immutable Commit:** `1de1f15a8b5b7e1c44905618ff2ef70ca8277fbc`
- **Model Architecture:** 2-stage 16 kHz streaming speech enhancer (`blockLen=512`, `blockShift=128`, 8.0 ms hop; stage 1 STFT magnitude mask LSTM + stage 2 time-domain LSTM).
- **Verified Model Files (Individual SHA-256 Verified on Host AND Device):**
  - `dtln_model_1.onnx` — `1,458,237` B — `22b91cae3855e5a0620e66a917ca6c82c58db0e842c770f58d86751c5e8d4ae3`
  - `dtln_model_2.onnx` — `2,510,010` B — `e20c92f9233fccf29cddf86970d0d0161a03aebccc26d6f4d5639c4d5ec2e639`
  - `dtln_model_1.tflite` — `1,459,944` B — `91281a38e80fe9fd330e28eda7e16fe4e483ee5199a3e687a099939013c25de0`
  - `dtln_model_2.tflite` — `2,515,804` B — `7ae37ec802862d8a65b5cdabfbcbbe22caaf7cd39e79adf574d15837d1520830`
- **Run Command:**
  ```powershell
  powershell.exe -ExecutionPolicy Bypass -File tools\provision_ai_models.ps1 -DeviceSerial qwwkus4tca9xvwj7
  ```
- **Atomic Activation & Safety:** Downloads into `F:\Temp\horus_models`, verifies host size & SHA-256, pushes into device staging `files/ai_models_stage`, recomputes device-side `sha256sum` for every file, and atomically swaps into `files/ai_models` only after 100% match (preserving prior `files/ai_models` on failure; never calls `pm clear` or uninstall).
- **Release Build Limitation:** `run-as` is unavailable on non-debuggable release builds; release model provisioning requires an in-app user-initiated download or Storage Access Framework (SAF) import with SHA-256 + manifest verification.
- **Unsupported / Missing Model Behavior:** Missing models report `MODEL_NOT_FOUND`; corrupt or incompatible models report `MODEL_INVALID` or `MODEL_UNSUPPORTED` without crashing.
