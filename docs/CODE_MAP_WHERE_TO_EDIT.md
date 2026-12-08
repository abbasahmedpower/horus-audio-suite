# HORUS Audio Suite — Developer Navigation & Manual Extension Map
# خريطة الكود والتعديل اليدوي — "منين يروح على فين"

> **الهدف / Purpose:** دليل عملي سريع (عربي + إنجليزي) للمهندس **عباس أبو العطا (CyberHorus Tech)** عشان تعرف في ثواني أي ميزة أو شاشة أو فلتر صوت أو بروتوكول بلوتوث مكانه فين بالظبط، وإزاي تعدّل عليه أو تضيف ميزة جديدة بدون ما تكسّر أي حاجة.

---

## 1. End-to-End Data & Audio Flow / مسار البيانات والصوت من الواجهة للهاردوير

```text
[1. Compose UI Screen / Floating Pill]
        │  User tap / slider / gesture
        ▼
[2. ViewModel (StateFlow<UiState>)]
        │  Validates bounds & persists prefs
        ▼
[3. Coordinator (AudioSessionCoordinator / HorusSessionCoordinator)]
        │  Prevents Music / Video / FindBuds / Transparency from colliding on AudioFocus
        ▼
[4. Audio / Media / BLE Controller]
   ├── Path A (In-App PCM DSP — مضمون 100%):
   │     HorusAudioManager / HorusPcmPlayer / HorusMedia3AudioProcessor
   │       └── Rust FFI (desktop/horus-desktop/crates/horus-core/src/rust_dsp_bridge.rs)
   │             • Lock-free AtomicU32/AtomicBool params
   │             • Zero heap allocation on audio thread
   │             • Mandatory -1.0 dBTP limiter + NaN/Inf sanitizer
   │             • Reports Requested vs Actual Applied Gain vs Limiter Reduction
   ├── Path B (External App Best-Effort — حسب الـ OEM):
   │     HorusAudioManager / HorusVolumeBoostEngine / HorusLoudnessEnhancerAdapter
   │       └── Android AudioEffect (LoudnessEnhancer / Equalizer)
   ├── Path C (System Fallback):
   │     AudioManager.STREAM_MUSIC (HorusSystemVolumeController)
   └── Out-of-Band Device Plane (Read-Only SafetyGate):
         BleScannerManager + FastPairDecoder + FirmwareAnalyzer
           └── Android BluetoothGatt (Read-Only; 0x7F = Unavailable, NEVER 0%)
```

---

## 2. Master Directory Map — "أروح فين لما أحتاج أعدّل إيه؟"

### 2.1 Single Version Source of Truth (توحيد رقم الإصدار)
| الملف / File Path | الدور / Role |
| :--- | :--- |
| `VERSION` | المصدر الوحيد لرقم الإصدار (`9.0.0`). Gradle بيقرأه تلقائياً. |
| `android/HorusAudioCompanion/app/build.gradle.kts` | بيقرأ `../../VERSION` ويولّد `versionName` و `versionCode`. |
| `pyproject.toml` | إصدار تطبيق الديسكتوب بايثون (`version = "9.0.0"`). |
| `desktop/horus-desktop/crates/horus-core/Cargo.toml` | إصدار نواة Rust (`version = "9.0.0"`). |
| `desktop/horus-desktop/crates/horus-ui/Cargo.toml` | إصدار CLI/Desktop Rust (`version = "9.0.0"`). |
| `tests/test_version_consistency.py` | اختبار أوتوماتيكي يتأكد إن كل الملفات متطابقة في الإصدار. |

### 2.2 `audio_studio` (الصوت، المعادل 10-Band EQ، الـ Boost، الـ Limiter، الـ ENC)
| الملف / File Path | الكلاس / الدالة الأساسية | المدخلات والمخرجات / Inputs & Outputs |
| :--- | :--- | :--- |
| `desktop/horus-desktop/crates/horus-core/src/rust_dsp_bridge.rs` | `HorusDspHandle`, `horus_dsp_set_params`, `horus_dsp_process_f32` | **In:** interleaved `f32` PCM + lock-free atomic `gain_db`/`ceiling_dbtp`/`bypass`. **Out:** protected PCM (`<= -1.0 dBTP`) + `DspTelemetrySnapshot` (`requested_gain_db`, `actual_applied_gain_db`, `max_gain_reduction_db`, `limited_samples`, `hard_clipped_samples`, `sanitized_non_finite_samples`). |
| `android/.../audio/HorusAudioManager.kt` | `HorusAudioManager`, `processInAppPcm()`, `refreshTelemetrySnapshot()` | ينسّق Path A/B/C، يقرأ عدادات الصوت Lock-Free بدون لمس `_state.update` على thread الصوت، ويدير ENC و Overlay hook. |
| `android/.../audio/AudioSessionCoordinator.kt` | `AudioSessionCoordinator` (`typealias HorusSessionCoordinator`) | يمنع تعارض الـ AudioFocus بين Music/Video/FindBuds/Transparency ويوفر `stopAllSessions()` للتنظيف الكامل. |
| `android/.../audio/HorusDspEngine.kt` | `HorusDspMath`, `HorusDspPreset`, `HorusDspEngine` | حسابات الـ 10-Band Biquad EQ والـ Safe Preamp والـ Presets الجاهزة. |
| `android/.../audio/HorusPcmPlayer.kt` & `HorusMedia3AudioProcessor.kt` | `HorusPcmPlayer`, `HorusMedia3AudioProcessor` | تطبيق الـ DSP فعلياً على PCM داخل مشغل HORUS و Media3 ExoPlayer. |
| `android/.../audio/boost/HorusVolumeBoostEngine.kt` | `HorusVolumeBoostEngine` | منطق Path B (`LoudnessEnhancer`) وحالة الجلسات الخارجية. |
| `android/.../viewmodel/DspViewModel.kt` | `DspViewModel` (`selectPreset`, `updateBand`, `resetEqToZero`, `setDigitalGain`) | يربط شاشة الـ EQ بالـ Engine ويحفظ الحالة في `SavedStateHandle`. |
| `android/.../ui/EqStudioScreen.kt` & `ProductScreens.kt` | `EqStudioScreen`, `SoundProductScreen` | واجهة الـ 10-Band EQ، زر `Reset 0 dB`، وعرض `Requested` vs `Actual Applied` vs `Limiter Reduction`. |
| `android/.../ui/HorusNoiseControlCard.kt` | `HorusNoiseControlCard` | عرض واضح يفرق بين Hardware ANC (غير متاح عبر البلوتوث فقط) و ENC (عزل ميكروفون بالسوفتوير). |

### 2.3 `device_center` (البلوتوث، البطارية، Find Buds، فحص الفيرموير Read-Only)
| الملف / File Path | الكلاس / الدالة الأساسية | المدخلات والمخرجات / Inputs & Outputs |
| :--- | :--- | :--- |
| `android/.../bluetooth/FirmwareAnalyzer.kt` | `FirmwareAnalyzer`, `decodeBatteryByte()`, `analyzeObservableTouchAnomalies()`, `triageFirmwareImage()` | **Read-Only** محمي بـ `SafetyGatePolicy`. يفك بايت `0x7F` كـ `BatteryReading.Unavailable` (مش `0%`)، يحلل AVRCP/HID للتاتش المعلق، ويحسب SHA-256 و Shannon Entropy لملفات الفيرموير أوفلاين. |
| `android/.../bluetooth/FastPairDecoder.kt` | `FastPairDecoder` | فك باكتات Google Fast Pair `0xFE2C` للبطارية (يمين/شمال/العلبة). |
| `android/.../bluetooth/BleScannerManager.kt` | `BleScannerManager` | مسح BLE سلبي (Passive Scan) بدون كتابة GATT. |
| `android/.../capability/DeviceCapabilityRegistry.kt` | `DeviceCapabilityRegistry` | مصفوفة قدرات السماعات المدعومة (إيه اللي السماعة بتدعمه فعلياً). |
| `android/.../audio/FindBudsManager.kt` | `FindBudsManager` (`startFinding`, `stopFinding`, `close`) | تشغيل نغمة العثور (Phone Ringtone / Beacon)، رفع الصوت مؤقتاً ثم إرجاعه تلقائياً، ومؤقت أمان 30 ثانية + `Closeable` لمنع تسريب الـ Coroutines. |
| `android/.../ui/MultipointScreen.kt` & `BleScanScreen.kt` | `MultipointScreen`, `BleScanScreen` | شاشة الاتصال المتعدد وفحص أجهزة البلوتوث. |

### 2.4 `video_player` & `live_iptv` (مشغل الفيديو و IPTV)
| الملف / File Path | الكلاس / الدالة الأساسية | المدخلات والمخرجات / Inputs & Outputs |
| :--- | :--- | :--- |
| `android/.../media/video/HorusVideoModels.kt` | `VideoGestureState`, `SubtitleConfig`, `PlaybackSpeed` | موديلات الإيماءات (سحب الصوت/السطوع/التقديم)، الترجمة، سرعة التشغيل، ومزامنة A/V Sync. |
| `android/.../media/video/HorusVideoScreen.kt` | `HorusVideoScreen` | واجهة مشغل الفيديو (ستايل MX Player) + قفل الإيماءات + PiP + ربطها بمسار HORUS DSP. |
| `android/.../media/iptv/HorusIptvParser.kt` & `HorusIptvScreen.kt` | `HorusIptvParser`, `HorusIptvScreen` | تحليل قوائم M3U/M3U8 التي يضيفها المستخدم (بدون أي قوائم افتراضية). |

### 2.5 `music_player` (مشغل الموسيقى والمكتبة المحلية)
| الملف / File Path | الكلاس / الدالة الأساسية | المدخلات والمخرجات / Inputs & Outputs |
| :--- | :--- | :--- |
| `android/.../data/LocalAudioLibraryRepository.kt` | `LocalAudioLibraryRepository` | فهرسة وبحث ملفات الصوت المحلية بدعم كامل للعربي والإنجليزي (Unicode-safe). |
| `android/.../audio/HorusMusicPlayer.kt` | `HorusMusicPlayer` | إدارة قائمة التشغيل (Queue/Shuffle/Repeat) وربطها بـ `AudioSessionCoordinator`. |
| `android/.../service/HorusPlaybackService.kt` | `HorusPlaybackService` | خدمة التشغيل في الخلفية و `MediaSession`. |
| `android/.../viewmodel/PlayerViewModel.kt` | `PlayerViewModel` | تحكم واجهة الموسيقى، الـ EQ، و Find My Buds. |

### 2.6 Quick Floating Pill & Settings (الفقاعة العائمة والإعدادات والتحديثات)
| الملف / File Path | الكلاس / الدالة الأساسية | المدخلات والمخرجات / Inputs & Outputs |
| :--- | :--- | :--- |
| `android/.../QuickPanelActivity.kt` & `ui/QuickBoostScreen.kt` | `QuickPanelActivity`, `QuickBoostScreen` | نافذة الـ Quick Boost السريعة + حالة الـ Session Brain + تفعيل الفقاعة العائمة. |
| `android/.../service/QuickBoostOverlayService.kt` | `QuickBoostOverlayService` | خدمة الـ `WindowManager` Overlay العائمة (Opt-In بعد إذن `SYSTEM_ALERT_WINDOW`). |
| `android/.../ui/HorusSettingsScreen.kt` & `ui/HorusApp.kt` | `HorusSettingsScreen`, `HorusApp` | الإعدادات، About، فحص تحديثات GitHub، إرسال Feedback إلى `abbasahmedower@gmail.com` مع خيار تضمين عنوان الجهاز. |
| `android/.../data/HorusUpdateChecker.kt` | `HorusUpdateChecker` | فحص آخر إصدار من `https://github.com/abbasahmedpower/horus-audio-suite`. |
| `src/buds_lab/desktop_gui.py` | Desktop GUI (Python/Tk) | واجهة سطح المكتب لـ Windows و Linux. |

---

## 3. Step-by-Step Extension Recipes / وصفات جاهزة لإضافة ميزات جديدة بنفسك

### Recipe 1: إضافة EQ Preset جديد أو فلتر DSP في Rust و Kotlin
**How to add a new EQ preset or DSP filter:**
1. **في Kotlin (إضافة Preset جديد للـ 10-Band EQ):**
   - افتح `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/HorusDspEngine.kt`.
   - أضف عنصر جديد داخل `enum class HorusDspPreset` (مثلاً `PODCAST_VOICE`) وحدد مصفوفة الـ 10 قيم بـ dB (`floatArrayOf(...)` من `31Hz` لـ `16kHz`) و `defaultBoostDb`.
   - لو عايز يظهر في الصف السريع بـ `EqStudioScreen.kt` عدّل `.take(3)` أو اعرض كل `HorusDspPreset.entries`.
   - شغّل الاختبار: `.\gradlew.bat :app:testDebugUnitTest`.
2. **في Rust (إضافة فلتر جديد داخل `rust_dsp_bridge.rs`):**
   - افتح `desktop/horus-desktop/crates/horus-core/src/rust_dsp_bridge.rs`.
   - أضف معامل التحكم الجديد كـ `AtomicU32` (لأرقام `f32::to_bits()`) أو `AtomicBool` داخل `HorusDspHandle` — **ممنوع** استخدام `Mutex` أو `Vec::new()` داخل `process_in_place`.
   - أضف حالته الداخلية (زي `z1, z2` لفلتر Biquad) داخل `struct AudioThreadState`.
   - نفّذ المعالجة داخل `process_in_place` **قبل** مرحلة الـ `-1.0 dBTP` Limiter عشان الحماية تفضل شغالة دايماً.
   - أضف `#[test]` جديد في آخر الملف وشغّل:
     ```powershell
     $env:RUSTUP_HOME="F:\rustup"; $env:CARGO_HOME="F:\cargo"; cargo test --manifest-path "desktop\horus-desktop\Cargo.toml"
     ```

### Recipe 2: إضافة بروفايل سماعة بلوتوث جديدة أو Capability Parser
**How to add a new Bluetooth headset profile / capability parser:**
1. افتح `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/capability/DeviceCapabilityRegistry.kt` (وللديسكتوب: `src/buds_lab/core/capability_registry.py`).
2. أضف اسم الموديل / Model ID / OUI prefix وحدد القدرات **الحقيقية المثبتة فقط** (`supportsFastPair`, `supportsNativeAncRead`, `supportsMultipoint`).
3. لو السماعة بتبعت Characteristic قراءة جديدة (Read-Only):
   - أضف الـ UUID كـ `val CHAR_...` في `FirmwareAnalyzer.kt` (تحت `companion object`).
   - اقرأها عبر `blePort.readCharacteristic(...)` وتأكد إن أي قيمة غير متاحة (`0x7F` أو غير صالحة) ترجع `Unavailable` مش `0%`.
   - أضف unit test في `FirmwareAnalyzerTest.kt` وتأكد إن `SafetyGatePolicy` لسه `allowGattWrites = false`.

### Recipe 3: إضافة إيماءة (Gesture) أو خيار ترجمة/كوديك في مشغل الفيديو أو الموسيقى
**How to add a new gesture or subtitle/codec option in Video/Music Player:**
1. **للفيديو (Gesture / Subtitle / Speed / A-V Sync):**
   - أضف الحقل الجديد في `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/media/video/HorusVideoModels.kt`.
   - اربطه بالـ UI والـ pointer/drag handler في `HorusVideoScreen.kt` (تأكد إنه يحترم حالة `gestureLocked`).
   - أضف اختبار منطقي في `android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/media/video/HorusVideoControllerTest.kt`.
2. **للموسيقى (بحث / فلتر / قائمة تشغيل):**
   - عدّل منطق الفهرسة أو البحث في `data/LocalAudioLibraryRepository.kt` (حافظ على `Locale.ROOT` / Unicode normalization للعربي).
   - اربط الأمر الجديد في `viewmodel/PlayerViewModel.kt` ومرّره لـ `PlayerScreen` داخل `ui/HorusApp.kt`.

### Recipe 4: إضافة زر/إعداد جديد في Settings أو Quick Floating Pill
**How to add a new toggle/setting in Settings or Quick Floating Pill:**
1. **حفظ الإعداد بشكل دائم:** أضف `Preferences.Key` جديد في `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/data/HorusPreferencesRepository.kt`.
2. **عرضه في شاشة الإعدادات:**
   - افتح `ui/HorusSettingsScreen.kt`، أضف باراميتر الحالة و `onToggle...` (بدون لمبادات فاضية `{}`!).
   - مرّر الحالة والدالة الحقيقية من `ui/HorusApp.kt` (حوالي سطر 63).
3. **عرضه في الفقاعة العائمة (Floating Pill / QuickBoost):**
   - لـ Quick Panel الكامل: عدّل `ui/QuickBoostScreen.kt` و `QuickPanelActivity.kt`.
   - للفقاعة العائمة فوق التطبيقات: عدّل `service/QuickBoostOverlayService.kt` وتأكد من فك الـ View من `WindowManager` داخل `onDestroy()`.

---

## 4. Verification Commands / أوامر التأكد السريع بعد أي تعديل

```powershell
# 1. Rust DSP & Core Tests
$env:RUSTUP_HOME="F:\rustup"; $env:CARGO_HOME="F:\cargo"; $env:CARGO_TARGET_DIR="F:\Temp\horus-cargo-target"
cargo test --manifest-path "desktop\horus-desktop\Cargo.toml"

# 2. Android Compile + Unit Tests
$env:ANDROID_HOME="F:\Android\Sdk"; $env:GRADLE_USER_HOME="F:\.gradle"; $env:TEMP="F:\Temp"; $env:TMP="F:\Temp"
Set-Location "android\HorusAudioCompanion"
.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest --console=plain

# 3. Python Desktop & Version Consistency Tests
python -m unittest discover -s tests
```
