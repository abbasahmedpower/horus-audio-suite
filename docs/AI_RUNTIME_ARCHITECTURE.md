# HORUS AI Runtime Architecture (OMNI Phase 3)

**Status:** `TESTED` (JVM Unit & Regression Tests: `32/32` `:earbuds-core` + `48/48` `:app` PASS, including real native ONNX Runtime `1.19.2` model load & inference on deterministic test fixture) + `OBSERVED` (Android 16 / SDK 36 USB install & zero-crash cold launch on `23117RA68G`)

---

## 1. Runtime Architecture (Matches Actual Source)

```mermaid
flowchart LR
  UI_LAB["Tab 4 LAB_SETTINGS: DiagnosticsScreen -> HorusAiRuntimeCard"]
  UI_BOOST["Tab 1 BOOST: BoostHeroScreen -> HorusAudioPathAndSplCard"]
  VM["HorusViewModel (Hilt)"]
  MBVM["MaxBoostViewModel (Hilt)"]
  HUB["HorusAiRuntimeHub (@Singleton in AppModule)"]
  REG["AiModelPackRegistry (filesDir/ai_models)"]
  ORT["OnnxRuntimeAiBackend (onnxruntime-android:1.19.2)"]
  LRT["LiteRtAiBackend (litert:1.4.2)"]
  DSP["DspHybridNativeBackendAdapter (Heuristic Fallback)"]
  BRAIN["HorusSessionBrain.inspectAudioPath() (Read-Only)"]
  SPL["HorusSplAndExposureGuard"]

  UI_LAB --> VM
  UI_BOOST --> VM
  VM --> HUB
  HUB --> ORT
  HUB --> LRT
  HUB --> DSP
  REG --> HUB
  VM --> BRAIN
  VM --> SPL
  MBVM --> BRAIN
```

---

## 2. Separate Runtime Lifecycles (`HorusNeuralRuntimeBackends.kt`)

HORUS never collapses backend availability, model readiness, capability policy, and active inference into one flag:
- **Backend Lifecycle (`AiBackendLifecycleState`):** `BACKEND_AVAILABLE`, `BACKEND_INITIALIZING`, `BACKEND_READY`, `UNSUPPORTED_RUNTIME`, `BACKEND_FAILED`, `BACKEND_RELEASED`.
- **Model Lifecycle (`AiModelLifecycleState`):** `MODEL_NOT_FOUND`, `MODEL_VALIDATING`, `MODEL_LOADING`, `MODEL_READY`, `MODEL_RELEASED`, `MODEL_INVALID`, `MODEL_UNSUPPORTED`.
- **Capability State (`AiCapabilityDecisionState`):** `CAPABILITY_AVAILABLE`, `UNSUPPORTED_TASK`, `DISABLED_BY_USER`, `DSP_FALLBACK`.
- **Inference Lifecycle (`AiInferenceLifecycleState`):** `INFERENCE_IDLE`, `INFERENCE_QUEUED`, `INFERENCE_ACTIVE`, `INFERENCE_SUCCEEDED`, `INFERENCE_FAILED`, `INFERENCE_CANCELLED`.

---

## 3. Backends & Ownership

1. **`OnnxRuntimeAiBackend`** (`app/src/main/java/com/horus/audiocompanion/ai/HorusNeuralRuntimeBackends.kt`)
   - Dependency: `com.microsoft.onnxruntime:onnxruntime-android:1.19.2` (JVM tests: `com.microsoft.onnxruntime:onnxruntime:1.19.2`).
   - Single `OrtEnvironment` + single `OrtSession` under lock, CPU execution provider (`intraOpNumThreads = 1`, `interOpNumThreads = 1`).
   - Validates actual `session.inputNames`, `session.outputNames`, and `TensorInfo` shapes against `AiModelManifest`.
   - Sanitizes `NaN`/`±Inf` input samples before `OnnxTensor.createTensor(...)`, closes `OnnxTensor` and `OrtSession.Result` via `use {}`, and records real latency in ms.
2. **`LiteRtAiBackend`** (`app/src/main/java/com/horus/audiocompanion/ai/HorusNeuralRuntimeBackends.kt`)
   - Dependency: `com.google.ai.edge.litert:litert:1.4.2` (`org.tensorflow.lite.Interpreter`, `TensorFlowLite.runtimeVersion()`).
   - Single `Interpreter` under lock, CPU default (`setNumThreads(1)`), inspects real `getInputTensor(0)` / `getOutputTensor(0)` metadata.
   - Reports `UNSUPPORTED_RUNTIME` truthfully on host JVMs where Android native `.so` cannot execute.
3. **`HorusAiRuntimeHub` (`AppModule.kt:175-199`)**
   - Single `@Singleton` owner injected into `HorusViewModel`.
   - User toggle (`setUserRuntimeEnabled(Boolean)`) defaults strictly to **`false` (`OFF`)**.
   - Never activates microphone capture or Desktop LAN Bridge.
   - Disabling cancels active inference and unloads model sessions cleanly.
4. **Bounded Audio Front-End (`HorusAiAudioFrontEnd.kt`)**
   - `HorusSpscAudioRingBuffer`: fixed power-of-two `FloatArray`, `AtomicLong` indices, drop-newest overflow policy, `NaN`/`±Inf` sanitization, zero allocations in `offer`/`poll`.
   - `Horus48kTo16kResampler`: stateful 15-tap Hann-windowed sinc low-pass FIR (`fc = 6.8 kHz < 8 kHz` Nyquist) 3:1 decimator.
   - Reports `AiPcmInputSourceState.INPUT_SOURCE_UNAVAILABLE` when no HORUS-owned PCM producer is attached.
