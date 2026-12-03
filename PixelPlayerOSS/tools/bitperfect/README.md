# Bit-perfect validation tools

Generate deterministic 12-second WAV vectors and host reference manifests:

```sh
python3 tools/bitperfect/bitperfect_reference.py generate /tmp/bitperfect-vectors
```

Analyze any source into canonical PCM and the expected Decent USB slot layout:

```sh
python3 tools/bitperfect/bitperfect_reference.py analyze track.flac \
  --source-bits 24 --usb-slot-bits 32 --output track.reference.json
```

Compare that reference with a manifest pulled from PixelPlayer's debug-only
observer:

```sh
python3 tools/bitperfect/bitperfect_reference.py compare \
  track.reference.json track.capture.json --output track.comparison.json
```

## Start silence

Every new USB stream (a start, a rate switch) begins with about 128 ms of zero frames before the first sample. This is on purpose: the
driver primes its 128-URB ring with silence (`primeRingForResume`, start lead `USB_TRANSPORT_START_LEAD_MS` = 128 ms, in whole chunks of
rate/1000 + 1 frames, so at most ~129 ms: 6174 frames at 48 kHz, 5670 at 44.1, 12319 at 96, 24704 at 192) so a late wake-up of the writer
does not run the bus dry. The captured payload is therefore `zero frames + track`, and when the capture stops at `expected_bytes` the
last frames of the track fall outside it, as many as the silence.

`compare` understands this. The strict check (capture == payload from byte 0) still runs and is kept in the JSON under `strict`; when
it fails, `compare` looks for whole zero frames before the first sample, up to `--max-lead-ms` (default 130: the driver's lead plus ~1 ms;
use 1000 if the optional rate-switch pre-roll, 250/500/1000 ms, was on). Zeros anywhere else, or any changed sample, still fail.
The manifests hold only hashes, so the silence is found by hashing candidates against block 0 and that needs the track's audio:

```sh
python3 tools/bitperfect/bitperfect_reference.py compare track.reference.json track.capture.json \
  --source track.flac            # or --usb-pcm payload.bin (the track already in USB slot layout)
```

The JSON carries `verdict_code` (`EXACT`, `EXACT_AFTER_LEADING_SILENCE`, `PARTIAL`, `NOT_VERIFIED`, `NOT_VERIFIED_NEEDS_SOURCE`),
`leading_silence` (frames, ms), `track_frames_not_covered` (cut tail) and `trailing_zero_frames` (a hand-stopped capture,
`expected_bytes` 0, may end before or after the track). A 100 MB track takes under a second when the lead is a driver chunk multiple
(the usual case) and about 11 s at worst (every frame hashed, 192 kHz). A capture that runs on into another track is `PARTIAL`
(blocks up to the track's end are verified, the rest cannot be judged from block hashes). Several tracks in one capture are not supported.

The observer hashes only audio bytes from URBs accepted by
`USBDEVFS_SUBMITURB`. It is not an external electrical USB capture. It is
disabled by default and can only be controlled by the shell-protected receiver
present in debug builds. Raw music is never written; only aggregate and 1 MiB
block hashes are persisted in app-private storage.
