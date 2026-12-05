# Security Policy — HORUS Audio Suite

## Supported Versions
| Version | Supported |
|---|---|
| `4.0.x` (`main`) | Yes |
| `< 4.0.0` | No |

## Core Security & Privacy Guarantees
- **No `INTERNET` Permission (Android):** `HorusAudioCompanion` requests zero network permissions and performs no telemetry uploads.
- **Read-Only Earbud Policy:** No undocumented GATT writes, DFU, or firmware flashing on commercial earbuds.
- **Declarative Device Packs:** External packs cannot execute code (`allow_code_adapters=False` by default).

## Reporting a Vulnerability
Please report security vulnerabilities privately to the maintainer (**Eng/Abbas AboAlatta — CyberHorus Tech**) via GitHub Private Security Advisories rather than opening a public issue.
- Initial acknowledgement target: within **72 hours**.
- Triage and remediation plan target: within **7 days**.
- Coordinated disclosure after a patched release and SHA-256 verification are available.
