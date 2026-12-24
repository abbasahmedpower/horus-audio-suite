# HORUS MASTER NORTH STAR — Binding Architectural & Engineering Governance Charter

- **Product:** HORUS Audio Suite (`com.horus.audiocompanion`)
- **Owner:** Eng. Abbas Abu Al-Ata — CyberHorus Tech
- **Repository:** `D:\projects and VS\projects\buds-ble-lab`
- **Status:** Binding Governance Charter for all HORUS engineering, diagnostics, hardware research, reverse-engineering, audio/DSP, and firmware work.

---

## 1. Product Identity

HORUS is an evidence-driven universal TWS repair, diagnostics, hardware research, reverse-engineering, and firmware engineering platform spanning:
- Apple AirPods and Beats
- Xiaomi / Redmi
- Samsung Galaxy Buds
- Huawei FreeBuds
- OnePlus / OPPO / realme Buds
- Sony
- JBL
- Generic / unbranded and unknown TWS earbuds and charging cases

**Core Truthfulness Rule:** No manufacturer, product family, or capability is supported without model-specific empirical evidence.

---

## 2. Six Integrated Engineering Domains

### Domain A — Universal Device Intelligence
- Track exact manufacturer, model, hardware revision, chipset, firmware revision, Bluetooth transport, supported profiles, identity evidence, known hardware components, and per-capability states.
- Distinguish exact model + revision, exact model with unknown revision, related/probable model, unknown device, and conflicting identity evidence.
- **Never** derive exact device identity from Bluetooth advertised name alone.

### Domain B — Complete Earbud & Charging Case Inventory
- Model-specific **earbud components**: SoC, RF/antenna, battery cell, protection IC, charging IC, PMIC, speaker driver, microphones, touch/proximity/Hall/IMU sensors, flex cables, connectors, charging contacts, LEDs, buttons.
- Model-specific **charging case components**: battery cell, protection IC, charging controller, PMIC, main controller, USB-C port, charging contacts, lid/Hall/reed sensor, LEDs, button, wireless charging coil, earbud communications interface.
- Record designator, part number, package, role, datasheet, hardware revision, board location, identification method (`IDENTIFIED_BY_MARKING`, `DOCUMENTED_BY_SCHEMATIC`, `VISUALLY_INFERRED`, `FUNCTION_INFERRED`, `EXPERIMENTALLY_CONFIRMED`, `UNKNOWN`), evidence level, compatibility, failure symptoms, diagnostics, repairability, and replacement availability.
- **Never** invent part numbers from unclear photos or unconfirmed guesses.

### Domain C — Intelligent Hardware Diagnostics
- **Level 0:** Software telemetry (connectivity, battery/freshness, RSSI, audio route, codec, mic/speaker availability, exposed firmware metadata).
- **Level 1:** Safe functional tests (strictly low-level capped acoustic test signals — never unsafe acoustic exposure; privacy-safe read-only metering; stability/seating/charging checklists).
- **Level 2:** Visual board/microscope inspection with honest confidence limits.
- **Level 3:** Instrument-assisted measurements with equipment, range, method, and revision provenance — **never** probe unknown pins.
- **Level 4:** Board-level repair assistance — **never** equate a symptom match with a confirmed IC defect.

### Domain D — Hardware Reverse Engineering
- Maintain PCB archives, hardware revision diffs, chip marking databases, datasheets, pinouts, placement maps, known-good reference boards, block diagrams, connector maps, measurements, fault signatures, and repair history.
- Future validated external tools (USB microscope, measurement gear, debug fixtures) remain strictly model-specific and evidence-gated.

### Domain E — Firmware Preservation & Engineering
Track 14 separate firmware capabilities independently:
1. Identification
2. Official acquisition
3. OTA package preservation
4. Readback research
5. Partial logical backup
6. Complete device backup
7. Offline binary analysis
8. Cross-version comparison
9. Integrity & signature verification
10. Offline modification research
11. Reproducible rebuild
12. Compatibility validation
13. Recovery research
14. Authorized installation *(ONLY when proven safe with verified prerequisites and recovery path)*

- Preserve immutable originals with SHA-256 provenance strictly separated from derived analysis.
- Strictly separate artifact classes: `OTA_PACKAGE`, `OTA_CAPTURE`, `PARTIAL_DEVICE_READBACK`, `COMPLETE_DEVICE_IMAGE`, and `RESTORATION_CAPABLE_IMAGE`.

### Domain F — Firmware Repair & Reconstruction
- Compare and identify corruption, partitions, checksums, and signatures in isolated candidate images with per-segment provenance.
- Require exact model, hardware revision, firmware family, partition boundaries, segment semantics, verified source, integrity, signing compatibility, and device acceptance feasibility.
- **Never** transplant segments blindly across models or revisions; **never** overwrite factory calibration, unique device identity, keys, OTP, or protected data.
- Structural checks alone **NEVER** authorize flashing.

---

## 3. Universal Repair Intelligence Engine

Mandatory staged reasoning flow:
```text
USER SYMPTOM
  -> DEVICE IDENTIFICATION
  -> EVIDENCE COLLECTION
  -> SOFTWARE DIAGNOSTICS
  -> FUNCTIONAL TESTING
  -> VISUAL INSPECTION
  -> OPTIONAL INSTRUMENT MEASUREMENTS
  -> FAULT HYPOTHESES
  -> EVIDENCE RANKING
  -> REPAIR PLAN
  -> HUMAN APPROVAL
  -> REPAIR
  -> POST-REPAIR VALIDATION
  -> REPAIR REPORT
```

Every `FaultHypothesis` MUST carry:
- Suspected component
- Observed symptoms
- Supporting evidence
- Conflicting evidence
- Separate confidence score
- Alternative explanations
- Next diagnostic step
- Required equipment
- Risk class
- Human technician requirement

**Invariant:** Never present a fault hypothesis as a confirmed physical hardware defect.

---

## 4. Code vs Firmware vs Physical Replacement Distinction

Never conflate:
- **(A) Software Architecture Refactoring** (host Android/desktop code structure)
- **(B) Firmware Image Reconstruction** (embedded binary/partition engineering)
- **(C) Physical Component Replacement** (board-level hardware repair)

---

## 5. Universal Safety & Warning Engine

- **Risk Classes:** `INFORMATION`, `LOW`, `MODERATE`, `HIGH`, `CRITICAL`.
- **Mandatory 10-Point Warning Payload:** requested operation, target region/component, reason, evidence, failure modes, reversibility, backup classification (`F0..F4`), recovery path, required equipment, and human technician requirement.
- **Approval Controls:** Explicit confirmation screen and operation-specific single-use approval token for `HIGH`/`CRITICAL`; extra confirmation for destructive/irreversible actions; immutable redacted audit record; refuse unsafe operations while offering non-invasive alternatives.

---

## 6. Evidence & Claims Vocabulary

- **Per-Item States (never collapsed into a global "Fully Supported" flag):** `UNKNOWN`, `NOT_TESTED`, `OBSERVED`, `HYPOTHESIZED`, `EXPERIMENTAL`, `VALIDATED`, `VERIFIED`, `PARTIAL`, `UNSUPPORTED`, `STALE`, `BLOCKED`, `NEEDS_HUMAN`.
- **Separated Verification Domains:** `SOURCE_VERIFIED`, `UNIT_TEST_VERIFIED`, `BUILD_VERIFIED`, `RUNTIME_VERIFIED`, `DEVICE_VERIFIED`, `HARDWARE_VERIFIED`, `REPAIR_VERIFIED`, `RESTORATION_VERIFIED`.

---

## 7. Low-Memory & Resource-Aware Architecture

- Primary build/temp drive on Windows: `F:` (`F:\Temp`, `F:\.gradle`).
- Bounded-memory streaming firmware analysis, incremental hashing, chunked binary diff, bounded captures, and paginated history.
- Minimal Gradle module graph (`:earbuds-core` + `:app` unless a real isolation boundary is proven and explicitly approved).
- Sequential C1-only Gradle verification (`-Xmx1024m -XX:MaxMetaspaceSize=288m -XX:TieredStopAtLevel=1 -XX:+UseSerialGC -XX:-UseGCOverheadLimit`).

---

## 8. Product Architecture, 9. Repair Knowledge Base, 10. Incremental 16-WP Roadmap, 11. Measurable Quality Objectives & Final Principle

- Preserve existing HORUS architecture without duplicating registries, safety gates, or identity models.
- Build the repair history knowledge base without over-generalizing single repairs into universal claims.
- Execute incrementally across the 16-WP roadmap; hardware-dependent work packages (`WP07`, `WP08`, `WP12`, `WP14`–`WP16`) remain strictly gated until physical evidence and bench equipment exist.
- **Final Principle:** Evidence over assumption, safety over convenience, truthfulness over feature count.
