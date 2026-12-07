# HORUS Audio Security & Privacy Policy

- **Author:** Eng. Abbas AboAlatta (CyberHorus Tech)
- **Network Access (Android):** **No `INTERNET` permission** is declared in `AndroidManifest.xml`.
- **Storage Least Privilege:** Uses scoped `READ_MEDIA_AUDIO`, `READ_MEDIA_VIDEO`, `READ_MEDIA_VISUAL_USER_SELECTED`, `READ_EXTERNAL_STORAGE (maxSdkVersion=32)`, and Storage Access Framework (SAF). `MANAGE_EXTERNAL_STORAGE` is strictly forbidden.
- **Microphone Transparency:** `RECORD_AUDIO` is requested only in-context for Experimental Transparency Monitor and validated inline via `ContextCompat.checkSelfPermission`.
- **Declarative Device Packs:** `DeviceAdapterRegistry(allow_code_adapters=False)` prevents arbitrary Python execution from third-party device packs.
- **Identifier Redaction:** Raw MAC addresses in `research_archive/gatt_dump.txt` are redacted (`XX:XX:XX:XX:XX:XX`) and guarded by `tests/test_security_hardening.py`.
- **Supply Chain CI:** `.github/workflows/ci.yml` runs `gitleaks`, blocking `pip-audit`, `cyclonedx-py` SBOM generation, `if-no-files-found: error`, and Android lint/unit/release builds.
