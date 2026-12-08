"""Streaming read-only firmware triage analyzer (handles arbitrarily large binaries safely)."""
from __future__ import annotations

import hashlib
import math
import re
from dataclasses import dataclass
from pathlib import Path

STREAM_MAGICS: dict[bytes, str] = {
    b"\x41\x49\x52\x4f": "Airoha (heuristic)",
    b"BES": "BES (heuristic)",
    b"\x7fELF": "ELF",
    b"JL": "JieLi (heuristic)",
}

_ASCII_STR_RE = re.compile(rb"[\x20-\x7e]{6,64}")


@dataclass(frozen=True)
class StreamingFirmwareTriage:
    file_name: str
    size_bytes: int
    sha256: str
    entropy_mean: float
    high_entropy_blocks: int
    low_entropy_blocks: int
    total_blocks: int
    magic_hits: list[str]
    strings_sample: list[str]


def _block_entropy(chunk: bytes) -> float:
    n = len(chunk)
    if n == 0:
        return 0.0
    counts = [0] * 256
    for b in chunk:
        counts[b] += 1
    ent = 0.0
    for c in counts:
        if c > 0:
            p = c / n
            ent -= p * math.log2(p)
    return ent


def stream_triage_firmware(
    file_path: str | Path,
    block_size: int = 4096,
    read_chunk_size: int = 65536,
    max_strings: int = 40,
) -> StreamingFirmwareTriage:
    """Streams a firmware image in fixed chunks to compute SHA-256, block entropy, magic hits, and ASCII sample."""
    path = Path(file_path)
    if not path.is_file():
        raise FileNotFoundError(f"Firmware file not found: {path}")
    if block_size <= 0 or read_chunk_size <= 0:
        raise ValueError("block_size and read_chunk_size must be > 0")

    hasher = hashlib.sha256()
    total_size = 0
    header_window = bytearray()
    block_entropies: list[float] = []
    strings_sample: list[str] = []
    seen_strings: set[str] = set()
    remainder = b""

    with path.open("rb") as fh:
        while True:
            chunk = fh.read(read_chunk_size)
            if not chunk:
                break
            hasher.update(chunk)
            total_size += len(chunk)
            if len(header_window) < 8192:
                need = 8192 - len(header_window)
                header_window.extend(chunk[:need])

            if len(strings_sample) < max_strings:
                for m in _ASCII_STR_RE.finditer(chunk):
                    s = m.group(0).decode("ascii", errors="ignore")
                    if s not in seen_strings:
                        seen_strings.add(s)
                        strings_sample.append(s)
                        if len(strings_sample) >= max_strings:
                            break

            buf = remainder + chunk
            offset = 0
            while offset + block_size <= len(buf):
                block_entropies.append(_block_entropy(buf[offset : offset + block_size]))
                offset += block_size
            remainder = buf[offset:]

    if remainder:
        block_entropies.append(_block_entropy(remainder))

    magic_hits = [label for magic, label in STREAM_MAGICS.items() if magic in header_window]
    mean_ent = round(sum(block_entropies) / max(len(block_entropies), 1), 3)

    return StreamingFirmwareTriage(
        file_name=path.name,
        size_bytes=total_size,
        sha256=hasher.hexdigest(),
        entropy_mean=mean_ent,
        high_entropy_blocks=sum(1 for e in block_entropies if e > 7.5),
        low_entropy_blocks=sum(1 for e in block_entropies if e < 1.0),
        total_blocks=len(block_entropies),
        magic_hits=magic_hits,
        strings_sample=strings_sample,
    )
