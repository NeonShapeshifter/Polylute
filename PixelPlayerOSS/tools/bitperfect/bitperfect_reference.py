#!/usr/bin/env python3
"""Reproducible PCM reference and USB-transfer manifest tooling.

Requires only Python plus local ffmpeg/ffprobe for decoding source media.
The USB expectation follows Decent's documented integer widening: signed
16-bit samples are shifted left 16 and packed 24-bit samples left 8 when the
endpoint uses 32-bit slots.

`compare` also understands the start silence every new USB stream carries (the driver primes its URB ring with zero frames before
the first sample, see `compare`); that part needs the source audio, because the manifests hold only hashes.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import pathlib
import random
import subprocess
import sys
import wave

BLOCK_BYTES = 1024 * 1024


def _hashes(data: bytes, block_bytes: int = BLOCK_BYTES) -> tuple[str, list[str]]:
    return (
        hashlib.sha256(data).hexdigest(),
        [hashlib.sha256(data[i:i + block_bytes]).hexdigest()
         for i in range(0, len(data), block_bytes)],
    )


def widen_samples(pcm: bytes, source_bits: int, slot_bits: int) -> bytes:
    if source_bits == slot_bits:
        return pcm
    if slot_bits != 32 or source_bits not in (16, 24):
        raise ValueError(f"unsupported transport mapping {source_bits}->{slot_bits}")
    width = source_bits // 8
    if len(pcm) % width:
        raise ValueError("canonical PCM is not sample aligned")
    # A left shift by 8 or 16 bits of a little-endian sample only moves its bytes up and zero-fills the bottom, so the
    # widened stream is the source bytes dropped into the top bytes of each 4-byte slot (no per-sample loop: ~100 MB in
    # well under a second). Signed or not does not matter for a pure byte move.
    output = bytearray((len(pcm) // width) * 4)
    for byte in range(width):
        output[4 - width + byte::4] = pcm[byte::width]
    return bytes(output)


def decode_pcm(path: pathlib.Path, source_bits: int) -> bytes:
    codec = {16: "pcm_s16le", 24: "pcm_s24le", 32: "pcm_s32le"}[source_bits]
    muxer = {16: "s16le", 24: "s24le", 32: "s32le"}[source_bits]
    return subprocess.check_output([
        "ffmpeg", "-hide_banner", "-loglevel", "error", "-i", str(path),
        "-map", "0:a:0", "-f", muxer, "-acodec", codec, "-",
    ])


def probe(path: pathlib.Path) -> dict:
    raw = subprocess.check_output([
        "ffprobe", "-v", "error", "-select_streams", "a:0",
        "-show_entries", "stream=codec_name,sample_rate,channels,bits_per_sample,bits_per_raw_sample",
        "-of", "json", str(path),
    ])
    stream = json.loads(raw)["streams"][0]
    return {
        "codec": stream.get("codec_name"),
        "sample_rate_hz": int(stream["sample_rate"]),
        "channels": int(stream["channels"]),
        "reported_bits_per_sample": int(stream.get("bits_per_raw_sample") or stream.get("bits_per_sample") or 0),
    }


def analyze(path: pathlib.Path, source_bits: int, slot_bits: int) -> dict:
    metadata = probe(path)
    canonical = decode_pcm(path, source_bits)
    frame_bytes = (source_bits // 8) * metadata["channels"]
    if len(canonical) % frame_bytes:
        raise ValueError("decoded PCM is not frame aligned")
    usb = widen_samples(canonical, source_bits, slot_bits)
    canonical_sha, canonical_blocks = _hashes(canonical)
    usb_sha, usb_blocks = _hashes(usb)
    low_nonzero = 0
    samples = len(canonical) // (source_bits // 8)
    if source_bits == 24:
        low_nonzero = sum(canonical[i] != 0 for i in range(0, len(canonical), 3))
    return {
        "schema": 1,
        "source": str(path),
        "source_file_sha256": hashlib.sha256(path.read_bytes()).hexdigest(),
        **metadata,
        "source_bits": source_bits,
        "canonical_format": f"s{source_bits}le",
        "canonical_pcm_bytes": len(canonical),
        "pcm_frames": len(canonical) // frame_bytes,
        "canonical_pcm_sha256": canonical_sha,
        "canonical_block_bytes": BLOCK_BYTES,
        "canonical_block_sha256": canonical_blocks,
        "low_8_nonzero_percent": round(100 * low_nonzero / samples, 6) if source_bits == 24 else None,
        "usb_slot_bits": slot_bits,
        "usb_mapping": "identity" if source_bits == slot_bits else f"signed_{source_bits}_shift_left_{32-source_bits}",
        "expected_usb_bytes": len(usb),
        "expected_usb_sha256": usb_sha,
        "expected_usb_block_bytes": BLOCK_BYTES,
        "expected_usb_block_sha256": usb_blocks,
    }


def _sample_pattern(bits: int, frame: int, channel: int, rng: random.Random) -> int:
    limits = [0, 1, -1, (1 << (bits - 1)) - 1, -(1 << (bits - 1)),
              0x55 if bits == 16 else 0x555555, -0x56 if bits == 16 else -0x555556]
    if frame < len(limits):
        value = limits[(frame + channel) % len(limits)]
    else:
        value = rng.randrange(-(1 << (bits - 1)), 1 << (bits - 1))
    if bits == 24 and frame >= len(limits):
        value = (value & ~0xff) | ((frame * 73 + channel * 151) & 0xff)
        if value >= (1 << 23):
            value -= 1 << 24
    return value


def generate_wav(path: pathlib.Path, bits: int, rate: int, seconds: int, seed: int) -> None:
    rng = random.Random(seed)
    width = bits // 8
    with wave.open(str(path), "wb") as output:
        output.setnchannels(2)
        output.setsampwidth(width)
        output.setframerate(rate)
        block = bytearray()
        for frame in range(rate * seconds):
            for channel in range(2):
                value = _sample_pattern(bits, frame, channel, rng)
                block.extend(value.to_bytes(width, "little", signed=True))
            if len(block) >= 256 * 1024:
                output.writeframesraw(block)
                block.clear()
        if block:
            output.writeframesraw(block)


# Longest silence the driver can put before the first sample of a stream, in ms, plus a small margin. Derivation (decent-usb-audio-driver,
# src/main/jni): `primeRingForResume` submits silence up to the plan's start lead, USB_TRANSPORT_START_LEAD_MS = 128 ms
# (`usb-pcm-packetizer.h`), in whole chunks of `silenceChunkFrames` = rate/1000 + 1 frames, so at most 128 ms + one chunk
# (about 129.1 ms at any rate: 6174 frames at 48 kHz, 5670 at 44.1, 12319 at 96, 24704 at 192 on 2026-12-03). The 128-URB ring
# (USB_TRANSPORT_RING_URBS, 128 ms of wire time) is why the lead is that long; it cannot hold more than that, so nothing
# longer is ever primed at a start. 130 ms is that bound plus ~1 ms of margin. A user "rate switch pre-roll" (250/500/1000 ms, off by
# default) queues silence of its own: measure with `--max-lead-ms 1000` when it was on. Silence anywhere other than before the
# first sample (a recovery restart's priming mid-track, a pause) is never accepted: it is a difference.
DEFAULT_MAX_LEAD_MS = 130


def compare_strict(reference: dict, capture: dict) -> dict:
    """The original check: the capture is the reference payload, byte for byte, from its first byte."""
    checks = {
        "sample_rate": capture.get("sample_rate_hz") == reference.get("sample_rate_hz"),
        "channels": capture.get("channels") == reference.get("channels"),
        "slot_bits": capture.get("slot_bits") == reference.get("usb_slot_bits"),
        "frame_count": capture.get("frames") == reference.get("pcm_frames"),
        "byte_count": capture.get("bytes") == reference.get("expected_usb_bytes"),
        "requested_byte_count": capture.get("expected_bytes") == reference.get("expected_usb_bytes"),
        "capture_target_reached": capture.get("target_reached") is True,
        "payload_sha256": capture.get("sha256") == reference.get("expected_usb_sha256"),
        "block_sha256": capture.get("block_sha256") == reference.get("expected_usb_block_sha256"),
        "single_format": capture.get("format_changed") is False,
    }
    passed = all(checks.values())
    if passed and reference["source_bits"] == reference["usb_slot_bits"]:
        verdict = "USB OUT PAYLOAD MATCH VERIFIED (BYTE-IDENTICAL PCM LAYOUT)"
    elif passed:
        verdict = "USB OUT PAYLOAD MATCH VERIFIED (SIGNIFICANT-BIT PERFECT MAPPING)"
    else:
        verdict = "NOT VERIFIED"
    return {"passed": passed, "verdict": verdict, "checks": checks}


def _model_hash(zero_bytes: int, usb: memoryview, start: int, end: int, zeros: memoryview, digest=None):
    """Hash of capture bytes [start, end) under the model: `zero_bytes` of zeros, then the track payload, then zeros forever."""
    h = digest or hashlib.sha256()

    def zeros_run(count: int) -> None:
        while count > 0:
            step = min(count, len(zeros))
            h.update(zeros[:step])
            count -= step

    pos = start
    if pos < zero_bytes:
        stop = min(end, zero_bytes)
        zeros_run(stop - pos)
        pos = stop
    track_end = zero_bytes + len(usb)
    if pos < end and pos < track_end:
        stop = min(end, track_end)
        h.update(usb[pos - zero_bytes:stop - zero_bytes])
        pos = stop
    if pos < end:
        zeros_run(end - pos)
    return h


def _find_leading_zero_frames(usb: memoryview, zeros: memoryview, first_block_len: int, first_block_sha: str,
                              frame_bytes: int, sample_rate: int, cap_frames: int):
    """Smallest z in 0..cap_frames whose zeros(z frames)+track gives capture block 0, and how it was found, or (None, None).

    The manifest has only hashes, so the only way is to hash candidates (1 MiB each). The driver primes whole chunks of
    rate/1000 + 1 frames, so those multiples go first (about 130 hashes: milliseconds); only if none matches does every
    frame get hashed (at most ~25 000 x 1 MiB at 192 kHz, about 10 s at 2.4 GB/s).
    """
    chunk = sample_rate // 1000 + 1
    tried = set()
    stages = (("driver chunk multiple", range(0, cap_frames + 1, chunk)), ("every frame", range(cap_frames + 1)))
    for name, candidates in stages:
        for z in candidates:
            if z in tried:
                continue
            tried.add(z)
            h = _model_hash(z * frame_bytes, usb, 0, first_block_len, zeros)
            if h.hexdigest() == first_block_sha:
                return z, name
    return None, None


def _leading_silence_info(frames: int, sample_rate: int, frame_bytes: int, cap_frames: int, max_lead_ms: float, how):
    return {
        "frames": frames,
        "ms": round(frames * 1000 / sample_rate, 3) if sample_rate else None,
        "bytes": frames * frame_bytes,
        "cap_frames": cap_frames,
        "cap_ms": max_lead_ms,
        "found_by": how,
    }


def _compare_aligned(reference: dict, capture: dict, usb_pcm, max_lead_ms: float) -> dict:
    """capture == zeros(z frames) + reference payload (+ trailing zeros), the capture possibly ending inside the payload."""
    rate = reference.get("sample_rate_hz") or 0
    frame_bytes = (reference.get("channels") or 0) * (reference.get("usb_slot_bits") or 0) // 8
    expected = reference.get("expected_usb_bytes") or 0
    n = capture.get("bytes") or 0
    block = capture.get("block_bytes") or BLOCK_BYTES
    shas = capture.get("block_sha256") or []
    requested = capture.get("expected_bytes")
    checks = {
        "sample_rate": capture.get("sample_rate_hz") == rate,
        "channels": capture.get("channels") == reference.get("channels"),
        "slot_bits": capture.get("slot_bits") == reference.get("usb_slot_bits"),
        "single_format": capture.get("format_changed") is False,
        "whole_frames": frame_bytes > 0 and n % frame_bytes == 0 and capture.get("frames") == n // frame_bytes,
        "block_layout": block == BLOCK_BYTES and len(shas) == -(-n // BLOCK_BYTES),
        # stopped at the payload size (target reached) or stopped by hand (0): a different target is not this track
        "capture_request": (requested == 0) or (requested == expected and capture.get("target_reached") is True and n == expected),
    }
    out = {"aligned_checks": checks, "leading_silence": None, "track_frames_not_covered": None, "trailing_zero_frames": None}

    def fail(code: str, why: str, **extra) -> dict:
        out.update({"passed": False, "verdict": f"NOT VERIFIED ({why})", "verdict_code": code, **extra})
        return out

    if not all(checks.values()):
        return fail("NOT_VERIFIED", "capture metadata does not describe this track: " + ", ".join(k for k, v in checks.items() if not v))
    if usb_pcm is None:
        return fail("NOT_VERIFIED_NEEDS_SOURCE",
                    "strict match failed; whether it is the track after leading silence needs the source audio: "
                    "pass --source TRACK or --usb-pcm RAWFILE, the manifests hold only hashes")
    usb = memoryview(usb_pcm)
    checks["source_matches_reference"] = len(usb) == expected and hashlib.sha256(usb).hexdigest() == reference.get("expected_usb_sha256")
    if not checks["source_matches_reference"]:
        return fail("NOT_VERIFIED", "the source given is not the one the reference was made from")

    cap_frames = int(rate * max_lead_ms / 1000)
    zeros = memoryview(bytes(BLOCK_BYTES))
    z, how = _find_leading_zero_frames(usb, zeros, min(BLOCK_BYTES, n), shas[0], frame_bytes, rate, cap_frames) if n else (0, "empty")
    if z is None:
        return fail("NOT_VERIFIED", f"block 0 is not zeros + the track for any lead of 0..{cap_frames} frames ({max_lead_ms} ms)",
                    leading_silence=_leading_silence_info(0, rate, frame_bytes, cap_frames, max_lead_ms, None))
    info = _leading_silence_info(z, rate, frame_bytes, cap_frames, max_lead_ms, how)
    out["leading_silence"] = info

    zero_bytes = z * frame_bytes
    track_end = zero_bytes + expected
    first_bad = None
    for index, want in enumerate(shas):
        start, end = index * BLOCK_BYTES, min((index + 1) * BLOCK_BYTES, n)
        if _model_hash(zero_bytes, usb, start, end, zeros).hexdigest() != want:
            first_bad = index
            break
    if first_bad is not None:
        start = first_bad * BLOCK_BYTES
        end = min(start + BLOCK_BYTES, n)
        if end > track_end:
            # The capture runs past the track and the block that holds its end also holds something that is not silence (the next
            # track, say): the blocks before it match, the last one cannot be judged from block hashes.
            covered = max(0, min(start, track_end) - zero_bytes) // frame_bytes
            out.update({"passed": False, "verdict_code": "PARTIAL",
                        "verdict": f"PARTIAL (leading silence {info['ms']} ms, then the track is exact up to frame {covered} of "
                                   f"{expected // frame_bytes}; the capture goes on past the track with data that is not silence)",
                        "track_frames_verified": covered, "track_frames_not_covered": expected // frame_bytes - covered,
                        "first_unmatched_block": first_bad})
            return out
        at = max(start, zero_bytes) - zero_bytes
        return fail("NOT_VERIFIED", f"block {first_bad} differs after {info['ms']} ms of leading silence (track frame ~{at // frame_bytes})",
                    first_mismatch_block=first_bad, leading_silence=info)
    full = _model_hash(zero_bytes, usb, 0, n, zeros).hexdigest() == capture.get("sha256")
    checks["payload_sha256"] = full
    if not full:
        return fail("NOT_VERIFIED", "every block matches but the full-payload sha256 does not: the manifest is inconsistent", leading_silence=info)

    uncovered = max(0, track_end - n) // frame_bytes
    trailing = max(0, n - track_end) // frame_bytes
    out["track_frames_not_covered"] = uncovered
    out["trailing_zero_frames"] = trailing
    parts = [f"after {info['ms']:.1f} ms of leading silence" if z else "no leading silence"]
    if uncovered:
        parts.append(f"last {uncovered} track frames ({uncovered * 1000 / rate:.1f} ms) not covered by the capture")
    if trailing:
        parts.append(f"{trailing} frames ({trailing * 1000 / rate:.1f} ms) of trailing silence")
    mapping = "BYTE-IDENTICAL PCM LAYOUT" if reference["source_bits"] == reference["usb_slot_bits"] else "SIGNIFICANT-BIT PERFECT MAPPING"
    out.update({"passed": True, "verdict_code": "EXACT_AFTER_LEADING_SILENCE" if z else "EXACT",
                "verdict": "EXACT (" + "; ".join(parts) + ")", "mapping": mapping})
    return out


def compare(reference: dict, capture: dict, usb_pcm=None, max_lead_ms: float = DEFAULT_MAX_LEAD_MS) -> dict:
    """Compare a capture manifest with a reference manifest.

    The strict result (`compare_strict`: the capture is the payload from byte 0) is always computed and kept under "strict"; its
    "checks" stay at the top level too. When it passes the verdict is the old one with verdict_code "EXACT".

    Otherwise the capture may be the payload preceded by whole zero frames, the stream-start silence (the driver primes the URB ring
    with zeros before the first sample, so a capture is `zeros + track`), up to `max_lead_ms` (DEFAULT_MAX_LEAD_MS, with its derivation).
    Silence is accepted only before the first sample and only as whole zero frames; any other difference, or zeros inside the music, fails.
    A capture stopped at `expected_bytes` ends that many frames short of the track's end; that is accepted and reported in
    "track_frames_not_covered". A capture with expected_bytes 0 (stopped by hand) may end before the track's end or after it
    (trailing zeros, "trailing_zero_frames"). Finding the silence has to hash candidates, which needs the track's USB payload
    bytes `usb_pcm` (what `analyze` hashes: decode + widen); without them a strict failure is NOT_VERIFIED_NEEDS_SOURCE.

    verdict_code (machine readable): EXACT, EXACT_AFTER_LEADING_SILENCE, PARTIAL, NOT_VERIFIED, NOT_VERIFIED_NEEDS_SOURCE.
    """
    strict = compare_strict(reference, capture)
    result = {**strict, "strict": {"passed": strict["passed"], "verdict": strict["verdict"]}}
    if strict["passed"]:
        rate = reference.get("sample_rate_hz") or 0
        frame_bytes = reference["channels"] * reference["usb_slot_bits"] // 8
        result.update({"verdict_code": "EXACT",
                       "leading_silence": _leading_silence_info(0, rate, frame_bytes, int(rate * max_lead_ms / 1000), max_lead_ms, "strict"),
                       "track_frames_not_covered": 0, "trailing_zero_frames": 0})
        return result
    result.update(_compare_aligned(reference, capture, usb_pcm, max_lead_ms))
    return result


def load_usb_pcm(reference: dict, source: pathlib.Path | None, usb_pcm_file: pathlib.Path | None):
    """The track's USB payload bytes: a raw file already in USB layout, or the source decoded and widened as `analyze` does."""
    if usb_pcm_file is not None:
        return usb_pcm_file.read_bytes()
    if source is not None:
        return widen_samples(decode_pcm(source, reference["source_bits"]), reference["source_bits"], reference["usb_slot_bits"])
    return None


def main() -> int:
    parser = argparse.ArgumentParser()
    sub = parser.add_subparsers(dest="command", required=True)
    gen = sub.add_parser("generate")
    gen.add_argument("output_dir", type=pathlib.Path)
    gen.add_argument("--seconds", type=int, default=12)
    ana = sub.add_parser("analyze")
    ana.add_argument("source", type=pathlib.Path)
    ana.add_argument("--source-bits", type=int, required=True, choices=(16, 24, 32))
    ana.add_argument("--usb-slot-bits", type=int, default=32, choices=(16, 24, 32))
    ana.add_argument("--output", type=pathlib.Path)
    cmp_parser = sub.add_parser("compare")
    cmp_parser.add_argument("reference", type=pathlib.Path)
    cmp_parser.add_argument("capture", type=pathlib.Path)
    cmp_parser.add_argument("--output", type=pathlib.Path)
    src = cmp_parser.add_mutually_exclusive_group()
    src.add_argument("--source", type=pathlib.Path,
                     help="the track the reference was made from; needed to find the stream-start silence (hashes only in the manifests)")
    src.add_argument("--usb-pcm", type=pathlib.Path, help="the track's payload already in USB slot layout (raw file) instead of --source")
    cmp_parser.add_argument("--max-lead-ms", type=float, default=DEFAULT_MAX_LEAD_MS,
                            help=f"longest leading silence accepted (default {DEFAULT_MAX_LEAD_MS}: the driver's 128 ms start lead + one chunk)")
    args = parser.parse_args()

    if args.command == "generate":
        args.output_dir.mkdir(parents=True, exist_ok=True)
        matrix = [(16, 44100), (24, 48000), (24, 96000), (24, 192000)]
        manifests = []
        for bits, rate in matrix:
            wav = args.output_dir / f"bp-vector-{bits}bit-{rate}hz.wav"
            generate_wav(wav, bits, rate, args.seconds, 0xD5_84_2026 + bits + rate)
            manifest = analyze(wav, bits, 32)
            out = wav.with_suffix(".reference.json")
            out.write_text(json.dumps(manifest, indent=2) + "\n")
            manifests.append(str(out))
        print(json.dumps({"generated": manifests}, indent=2))
        return 0

    if args.command == "analyze":
        result = analyze(args.source, args.source_bits, args.usb_slot_bits)
    else:
        reference = json.loads(args.reference.read_text())
        capture = json.loads(args.capture.read_text())
        strict = compare_strict(reference, capture)
        usb = None if strict["passed"] else load_usb_pcm(reference, args.source, args.usb_pcm)
        result = compare(reference, capture, usb, args.max_lead_ms)
    rendered = json.dumps(result, indent=2) + "\n"
    if args.output:
        args.output.write_text(rendered)
    print(rendered, end="")
    return 0 if result.get("passed", True) else 1


if __name__ == "__main__":
    raise SystemExit(main())
