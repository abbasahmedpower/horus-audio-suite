# HORUS Local Audio Library & Format Support

## Permissions & Privacy

- **Android 13+ (API 33+):** `android.permission.READ_MEDIA_AUDIO` (scoped strictly to audio).
- **Android 9–12 (API 28–32):** `android.permission.READ_EXTERNAL_STORAGE` with `android:maxSdkVersion="32"`.
- **Forbidden:** `MANAGE_EXTERNAL_STORAGE` is NEVER requested or declared. `INTERNET` permission remains absent.
- **In-Context Request:** Permission is requested only when the user taps **Scan Library** in the `Player` tab. The **Storage Access Framework (SAF)** file picker (`OpenMultipleDocuments`) remains available without storage permissions.

## Supported Decoding Path

`HorusMusicPlayer` decodes local URIs (`content://` from `MediaStore.Audio` or SAF) using Android platform `MediaExtractor` + `MediaCodec` + `AudioTrack` (`ENCODING_PCM_FLOAT`), supporting device-supported audio codecs including:

- MP3 (`audio/mpeg`)
- AAC / M4A (`audio/mp4`, `audio/aac`)
- FLAC (`audio/flac`)
- OGG Vorbis / Opus (`audio/ogg`, `audio/opus`)
- WAV / PCM (`audio/x-wav`, `audio/wav`)

## Library Indexing & Search

`LocalAudioLibraryRepository` queries `MediaStore.Audio.Media` (`IS_MUSIC != 0`, `DURATION > 0`) on `Dispatchers.IO` without copying audio files. `LocalAudioLibraryFilter.filterTracks` performs case-insensitive search across title, artist, album, and folder name.
