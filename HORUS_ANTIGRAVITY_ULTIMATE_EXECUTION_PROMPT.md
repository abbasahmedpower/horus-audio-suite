# HORUS Audio Suite — Master Engineering & Product Execution Specification

**Owner:** Eng. Abbas AboAlatta — CyberHorus Tech  
**Feedback:** `abbasahmedower@gmail.com`  
**Canonical Remote:** `https://github.com/abbasahmedpower/horus-audio-suite.git`  
**Single Source of Version:** `VERSION` (`9.0.0`)

## Binding Engineering Rules
1. **Evidence First:** Every capability and artifact carries explicit status (`IMPLEMENTED`, `UNIT_TESTED`, `INTEGRATION_TESTED`, `PHYSICALLY_VERIFIED`, `PACKAGED_NOT_INSTALL_TESTED`, `UNSUPPORTED`, `UNKNOWN`, `NOT_TESTED`, `BLOCKED`).
2. **Preserve Before Changing:** Always back up local changes and create a feature branch; never run `git reset --hard`, `git clean -fdx`, or force-push.
3. **No Fake Capabilities:** Never present phone-mic ENC as hardware ANC, never convert `0x7F` to `0%`, never claim unverified system-wide third-party DSP, and never fabricate artifacts or test results.
4. **Read-Only Hardware Default:** Bluetooth/GATT and firmware analysis are read-only by default. `DESTRUCTIVE_OR_FIRMWARE_WRITE` operations stay disabled behind the central `SafetyGate`.
5. **Local Windows Build Environment:** Always route Android/Gradle caches to `F:\Android\Sdk`, `F:\.gradle`, `F:\Temp` (due to limited space on `C:`), WiX CLI at `C:\Program Files\WiX Toolset v7.0\bin\wix.exe`, and nFPM at `F:\Android\Tools\nfpm\nfpm.exe`.
6. **Clean-Room & Licensing:** Never copy decompiled/JADX code or APK-ripped native libraries. Reference prototypes remain isolated in `horus_iot_project/engineering_lab_prototypes/`.
