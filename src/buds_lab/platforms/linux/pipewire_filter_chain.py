"""PipeWire filter-chain configuration generator for Linux desktop (Debian/Fedora/Arch).

Generates a reversible user-session PipeWire SPA filter-chain snippet using HORUS's
canonical 10-band EQ frequencies, headroom preamp, and MaxBoost gain.
Never mutates system files without explicit user action.
"""
from __future__ import annotations

from typing import Sequence

CANONICAL_BAND_CENTERS_HZ: tuple[float, ...] = (
    31.25, 62.5, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0
)


def generate_pipewire_filter_chain_conf(
    bands_db: Sequence[float],
    preamp_db: float = 0.0,
    boost_db: float = 0.0,
    sink_name: str = "horus_maxboost_sink",
) -> str:
    if len(bands_db) != 10:
        raise ValueError(f"Expected 10 EQ bands, got {len(bands_db)}")
    total_gain_db = max(-24.0, min(12.0, float(preamp_db) + float(boost_db)))

    nodes_lines: list[str] = []
    links_lines: list[str] = []
    prev_node = None

    nodes_lines.append(
        f'                {{ type = builtin label = bq_highshelf name = "preamp" '
        f'control = {{ "Freq" = 20.0 "Q" = 0.707 "Gain" = {total_gain_db:.2f} }} }}'
    )
    prev_node = "preamp"

    for idx, (freq, gain) in enumerate(zip(CANONICAL_BAND_CENTERS_HZ, bands_db)):
        clamped_gain = max(-24.0, min(24.0, float(gain)))
        node_name = f"eq_band_{idx}"
        nodes_lines.append(
            f'                {{ type = builtin label = bq_peaking name = "{node_name}" '
            f'control = {{ "Freq" = {freq:.2f} "Q" = 1.41 "Gain" = {clamped_gain:.2f} }} }}'
        )
        links_lines.append(f'                {{ output = "{prev_node}:Out" input = "{node_name}:In" }}')
        prev_node = node_name

    nodes_block = "\n".join(nodes_lines)
    links_block = "\n".join(links_lines)

    return f"""# HORUS Audio Suite — User-session PipeWire filter-chain (~/.config/pipewire/pipewire.conf.d/99-horus-eq.conf)
context.modules = [
    {{
        name = libpipewire-module-filter-chain
        args = {{
            node.description = "HORUS Audio MaxBoost Sink"
            media.name = "HORUS Audio MaxBoost Sink"
            filter.graph = {{
                nodes = [
{nodes_block}
                ]
                links = [
{links_block}
                ]
            }}
            audio.channels = 2
            audio.position = [ FL FR ]
            capture.props = {{
                node.name = "{sink_name}"
                media.class = Audio/Sink
            }}
            playback.props = {{
                node.name = "{sink_name}.output"
                node.passive = true
            }}
        }}
    }}
]
"""
