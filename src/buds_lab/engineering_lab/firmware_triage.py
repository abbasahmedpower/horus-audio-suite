"""Read-only streaming firmware triage engine (immutable SHA-256, bounded size, safe Ghidra argv)."""
from collections import Counter
from dataclasses import dataclass
import hashlib
import math
from pathlib import Path
import re

MAX_FIRMWARE_BYTES = 128 * 1024 * 1024  # 128 MiB safety cap

MAGIC_INDICATORS: dict[bytes, str] = {
    b"\x7fELF": "ELF container indicator (verify architecture via ELF header)",
    b"AIRO": "Possible Airoha header indicator (unverified without full header parse)",
    b"BES": "Possible BES marker indicator (unverified)",
    b"JL": "Possible JieLi marker indicator (unverified)",
}


@dataclass(frozen=True)
class FirmwareTriageReport:
    file_path: str
    size_bytes: int
    sha256: str
    block_size: int
    block_count: int
    entropy_mean: float
    high_entropy_blocks: int
    low_entropy_blocks: int
    magic_indicators: list[str]
    strings_sample: list[str]
    interpretation_note: str


def shannon_entropy(chunk: bytes) -> float:
    if not chunk:
        return 0.0
    counts = Counter(chunk)
    n = len(chunk)
    return -sum((c / n) * math.log2(c / n) for c in counts.values())


def triage_firmware_file(
    path: str | Path,
    block_size: int = 4096,
    max_bytes: int = MAX_FIRMWARE_BYTES,
) -> FirmwareTriageReport:
    fw_path = Path(path)
    if not fw_path.is_file():
        raise FileNotFoundError(f"Firmware file not found: {fw_path}")
    size = fw_path.stat().st_size
    if size > max_bytes:
        raise ValueError(f"Firmware file exceeds resource limit ({size} > {max_bytes} bytes)")

    hasher = hashlib.sha256()
    entropies: list[float] = []
    high_blocks = 0
    low_blocks = 0
    header_window = bytearray()
    strings_found: list[str] = []

    with fw_path.open("rb") as fh:
        while True:
            chunk = fh.read(block_size)
            if not chunk:
                break
            hasher.update(chunk)
            if len(header_window) < 8192:
                header_window.extend(chunk[: 8192 - len(header_window)])
            e = shannon_entropy(chunk)
            entropies.append(e)
            if e > 7.5:
                high_blocks += 1
            elif e < 1.0:
                low_blocks += 1
            if len(strings_found) < 40:
                for m in re.findall(rb"[\x20-\x7e]{6,64}", chunk):
                    strings_found.append(m.decode("ascii", errors="ignore"))
                    if len(strings_found) >= 40:
                        break

    mean_e = round(sum(entropies) / max(len(entropies), 1), 4)
    hits = [desc for magic, desc in MAGIC_INDICATORS.items() if magic in header_window]
    note = (
        "High mean entropy (>7.5) is an indicator of possible compression or encryption, NOT proof of corruption or malware."
        if mean_e > 7.5
        else "Entropy and magic matches are triage indicators only; verify container headers before disassembly."
    )
    return FirmwareTriageReport(
        file_path=str(fw_path),
        size_bytes=size,
        sha256=hasher.hexdigest(),
        block_size=block_size,
        block_count=len(entropies),
        entropy_mean=mean_e,
        high_entropy_blocks=high_blocks,
        low_entropy_blocks=low_blocks,
        magic_indicators=hits,
        strings_sample=strings_found,
        interpretation_note=note,
    )


def build_ghidra_headless_argv(
    analyze_headless_path: str | Path,
    project_dir: str | Path,
    firmware_path: str | Path,
    post_script: str = "ExportFunctions.java",
) -> list[str]:
    """Build a safe subprocess argv list (no shell string interpolation)."""
    headless = Path(analyze_headless_path)
    fw = Path(firmware_path)
    if not re.fullmatch(r"[A-Za-z0-9_.-]+\.(java|py)", post_script):
        raise ValueError(f"Unsafe post-script name: {post_script}")
    return [
        str(headless),
        str(Path(project_dir)),
        "HorusLabReadOnly",
        "-import",
        str(fw),
        "-readOnly",
        "-postScript",
        post_script,
        "-deleteProject",
    ]
