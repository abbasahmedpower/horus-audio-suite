# Dolby Interoperability & Brand Boundaries

1. **HORUS AETHER != Dolby Atmos:** HORUS AETHER is a proprietary HORUS stereo-to-binaural renderer. It must never be labeled or marketed as Dolby Atmos.
2. **No Unauthorized Binaries or Bypass:** HORUS never bundles, modifies, or bypasses Dolby Access, protected bitstreams, or licensing.
3. **Genuine Interoperability Only:** On Windows, HORUS reads public `Get-AppxPackage` state to detect whether Dolby Access is installed and links users to `ms-settings:sound`; active renderer state remains `UNKNOWN` unless confirmed by the user or a documented public API.
