# HORUS Audio Suite — Manual Icon Editing & Canva Replacement Guide
# دليل تعديل واستبدال أيقونات مشغل الفيديو و IPTV يدوياً عبر Canva

> **الهدف / Purpose:** كل أيقونات مشغل الفيديو و IPTV في HORUS مبنية كملفات **SVG نظيفة وقابلة للتعديل في Canva أو Figma** مع نسخة مطابقة لها بصيغة **Android Vector Drawable XML**. تقدر تعدّل أي أيقونة وتستبدلها بدون ما تلمس سطر كود Kotlin واحد!

---

## 1. Master Icon Inventory / جدول الأيقونات الكامل

- **Canvas / ViewBox:** `24 × 24 px` (`24 × 24 dp` on Android)
- **Stroke Standard:** `2 px` rounded caps & joins (`stroke-linecap="round"`, `stroke-linejoin="round"`)
- **Color Standard:** Pure white `#FFFFFF` vector paths so Android Compose tints them automatically (`#FFFFFF`, Horus Gold `#E0B94A`, Cyber Cyan `#5CD6E6`, or Light Mode `#1D2029`).
- **Editable SVG Folder (for Canva/Figma):** `assets/horus_editable_icons/`
- **Live Android Drawable Folder (used by app):** `android/HorusAudioCompanion/app/src/main/res/drawable/`

| # | Icon Name | Editable SVG Path | Android Drawable XML Path | Dimensions | Where It Appears in UI / مكانها في الواجهة |
| :-: | :--- | :--- | :--- | :--- | :--- |
| 1 | `ic_player_play` | `assets/horus_editable_icons/ic_player_play.svg` | `res/drawable/ic_player_play.xml` | `24×24 dp` | Bottom transport bar — Play button (تشغيل) |
| 2 | `ic_player_pause` | `assets/horus_editable_icons/ic_player_pause.svg` | `res/drawable/ic_player_pause.xml` | `24×24 dp` | Bottom transport bar — Pause button (إيقاف مؤقت) |
| 3 | `ic_player_lock` | `assets/horus_editable_icons/ic_player_lock.svg` | `res/drawable/ic_player_lock.xml` | `24×24 dp` | Top control bar — Lock touch gestures (قفل الشاشة) |
| 4 | `ic_player_unlock` | `assets/horus_editable_icons/ic_player_unlock.svg` | `res/drawable/ic_player_unlock.xml` | `24×24 dp` | Floating unlock button shown while locked (فتح القفل العائم) |
| 5 | `ic_player_aspect` | `assets/horus_editable_icons/ic_player_aspect.svg` | `res/drawable/ic_player_aspect.xml` | `24×24 dp` | Bottom/top bar — Aspect Ratio cycle `Fit / Fill / Zoom / 16:9` (أبعاد الشاشة) |
| 6 | `ic_player_subtitles` | `assets/horus_editable_icons/ic_player_subtitles.svg` | `res/drawable/ic_player_subtitles.xml` | `24×24 dp` | Top bar — Subtitles & Sync Offset (`-10s..+10s`) dialog (الترجمة ومزامنتها) |
| 7 | `ic_player_audio_track` | `assets/horus_editable_icons/ic_player_audio_track.svg` | `res/drawable/ic_player_audio_track.xml` | `24×24 dp` | Top bar — Audio Track selector dialog (مسارات الصوت) |
| 8 | `ic_player_speed` | `assets/horus_editable_icons/ic_player_speed.svg` | `res/drawable/ic_player_speed.xml` | `24×24 dp` | Top bar — Playback Speed (`0.5x..2.0x`) control (سرعة التشغيل) |
| 9 | `ic_player_pip` | `assets/horus_editable_icons/ic_player_pip.svg` | `res/drawable/ic_player_pip.xml` | `24×24 dp` | Top bar — Picture-in-Picture mode (صورة داخل صورة) |
| 10 | `ic_player_iptv_list` | `assets/horus_editable_icons/ic_player_iptv_list.svg` | `res/drawable/ic_player_iptv_list.xml` | `24×24 dp` | Top bar — Opens IPTV Channel & Group Drawer (قائمة قنوات IPTV) |
| 11 | `ic_player_horus_boost` | `assets/horus_editable_icons/ic_player_horus_boost.svg` | `res/drawable/ic_player_horus_boost.xml` | `24×24 dp` | Top bar — Opens HORUS Audio Studio Quick Drawer (استوديو الصوت و MaxBoost) |
| 12 | `ic_music_album_default` | `assets/horus_editable_icons/ic_music_album_default.svg` | `res/drawable/ic_music_album_default.xml` | `24×24 dp` | Music Player — Fallback embedded album artwork emblem (صورة ألبوم افتراضية) |
| 13 | `ic_music_queue` | `assets/horus_editable_icons/ic_music_queue.svg` | `res/drawable/ic_music_queue.xml` | `24×24 dp` | Music Player — Reorderable Playback Queue toggle (قائمة الانتظار) |
| 14 | `ic_music_sleep_timer` | `assets/horus_editable_icons/ic_music_sleep_timer.svg` | `res/drawable/ic_music_sleep_timer.xml` | `24×24 dp` | Music Player — Sleep Timer selector (`Off/5m/15m/30m/60m`) (مؤقت النوم) |
| 15 | `ic_music_folder` | `assets/horus_editable_icons/ic_music_folder.svg` | `res/drawable/ic_music_folder.xml` | `24×24 dp` | Music Library — Folders tab icon (المجلدات) |
| 16 | `ic_music_shuffle` | `assets/horus_editable_icons/ic_music_shuffle.svg` | `res/drawable/ic_music_shuffle.xml` | `24×24 dp` | Music Player — Shuffle toggle (تشغيل عشوائي) |
| 17 | `ic_music_repeat` | `assets/horus_editable_icons/ic_music_repeat.svg` | `res/drawable/ic_music_repeat.xml` | `24×24 dp` | Music Player — Repeat toggle (تكرار) |
| 18 | `ic_boost_gauge` | `assets/horus_editable_icons/ic_boost_gauge.svg` | `res/drawable/ic_boost_gauge.xml` | `24×24 dp` | MaxBoost & Audio Studio — Gain & Headroom Gauge header icon (عداد التعزيز والـ Limiter) |

---

## 2. How to Edit an Icon in Canva & Replace It Without Touching Kotlin Code
## خطوات التعديل في Canva والاستبدال اليدوي بدون لمس كود Kotlin

### الخطوة 1 — التعديل والتصدير من Canva (Step 1: Edit & Export in Canva)
1. افتح **Canva** واعمل تصميم جديد بمقاس مربع (مثلاً `240 × 240 px` عشان الرؤية الواضحة، أو استورد الـ SVG مباشرة).
2. ارفع الأيقونة الأصلية من مجلد:
   `assets/horus_editable_icons/ic_player_<name>.svg`
3. عدّل الشكل أو سُمك الخط كما تريد، وحافظ على:
   - خلفية شفافة تماماً (Transparent Background).
   - لون الأيقونة **أبيض صافي `#FFFFFF`** (عشان تطبيق HORUS يلوّنها أوتوماتيكياً بالذهبي أو الأبيض حسب الحالة).
   - هامش أمان `10%` من كل جانب.
4. اضغط **Share → Download → SVG** (لو مش متاح SVG في خطتك، صدّرها **PNG بخلفية شفافة** `96 × 96 px` ثم حوّلها بـ Inkscape/Figma أو Android Studio).

### الخطوة 2 — التحويل والاستبدال في أندرويد بدون تعديل Kotlin (Step 2: Drop-In Android Replacement)
**الطريقة الأسهل (Android Studio Vector Asset):**
1. افتح المشروع `android/HorusAudioCompanion` في Android Studio.
2. كليك يمين على `app/src/main/res/drawable` → **New → Vector Asset**.
3. اختر **Local file (SVG, PSD)** وحدد ملف الـ SVG المعدّل من Canva.
4. اكتب **نفس الاسم بالظبط** (مثلاً `ic_player_horus_boost`) مع مقاس `24dp × 24dp`.
5. اضغط **Next → Finish** ووافق على استبدال الملف القديم (`Overwrite`).

**أو الاستبدال اليدوي المباشر (Manual XML Path Swap):**
- افتح ملف `android/HorusAudioCompanion/app/src/main/res/drawable/ic_player_<name>.xml` بأي محرر نصوص، واستبدل قيمة `android:pathData="..."` بقيمة `d="..."` من ملف الـ SVG الجديد، مع إبقاء `android:viewportWidth="24"` و `android:viewportHeight="24"`.

### الخطوة 3 — إعادة البناء والتأكد (Step 3: Rebuild & Verify)
```powershell
$env:ANDROID_HOME="F:\Android\Sdk"; $env:GRADLE_USER_HOME="F:\.gradle"; $env:TEMP="F:\Temp"; $env:TMP="F:\Temp"
Set-Location "android\HorusAudioCompanion"
.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest
```
لا حاجة لتعديل أي ملف `.kt` طالما حافظت على نفس اسم ملف الأيقونة في `res/drawable/`!
