import hashlib
import json
import pathlib
import random
import struct
import sys
import tempfile
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).parent))
from bitperfect_reference import BLOCK_BYTES, DEFAULT_MAX_LEAD_MS, compare, compare_strict, widen_samples


class BitPerfectReferenceTest(unittest.TestCase):
    def test_16_to_32_preserves_signed_samples(self):
        source = b"\x00\x80\xff\x7f\x01\x00\xff\xff"
        widened = widen_samples(source, 16, 32)
        values = [int.from_bytes(widened[i:i+4], "little", signed=True) >> 16
                  for i in range(0, len(widened), 4)]
        self.assertEqual([-32768, 32767, 1, -1], values)

    def test_24_to_32_preserves_low_bits_and_negative_values(self):
        samples = [-8388608, -1, 0, 1, 0x123456, 8388607]
        source = b"".join(value.to_bytes(3, "little", signed=True) for value in samples)
        widened = widen_samples(source, 24, 32)
        recovered = [int.from_bytes(widened[i:i+4], "little", signed=True) >> 8
                     for i in range(0, len(widened), 4)]
        self.assertEqual(samples, recovered)
        self.assertTrue(all(widened[i] == 0 for i in range(0, len(widened), 4)))

    def _manifests(self, payload: bytes, source_bits=24):
        capture = {
            "sample_rate_hz": 96000, "channels": 2, "slot_bits": 32,
            "frames": len(payload) // 8, "bytes": len(payload),
            "expected_bytes": len(payload), "target_reached": True,
            "sha256": hashlib.sha256(payload).hexdigest(),
            "block_sha256": [hashlib.sha256(payload[i:i+BLOCK_BYTES]).hexdigest()
                              for i in range(0, len(payload), BLOCK_BYTES)],
            "format_changed": False,
        }
        reference = {
            "sample_rate_hz": 96000, "channels": 2, "source_bits": source_bits,
            "usb_slot_bits": 32, "pcm_frames": len(payload) // 8,
            "expected_usb_bytes": len(payload),
            "expected_usb_sha256": capture["sha256"],
            "expected_usb_block_sha256": capture["block_sha256"],
        }
        return reference, capture

    def test_identical_chunked_payload_passes(self):
        payload = bytes(range(256)) * 9000
        reference, capture = self._manifests(payload)
        result = compare(reference, capture)
        self.assertTrue(result["passed"])
        self.assertIn("SIGNIFICANT-BIT", result["verdict"])

    def test_changed_low_order_bit_fails(self):
        payload = bytearray(bytes(range(256)) * 50)
        reference, capture = self._manifests(bytes(payload))
        payload[8] ^= 0x01
        capture["sha256"] = hashlib.sha256(payload).hexdigest()
        self.assertFalse(compare(reference, capture)["passed"])

    def test_dropped_or_duplicated_frame_fails(self):
        payload = bytes(range(64)) * 20
        for changed in (payload[8:], payload[:8] + payload):
            reference, capture = self._manifests(payload)
            capture["bytes"] = len(changed)
            capture["frames"] = len(changed) // 8
            capture["sha256"] = hashlib.sha256(changed).hexdigest()
            self.assertFalse(compare(reference, capture)["passed"])

    def test_incomplete_capture_target_fails_even_when_prefix_metadata_matches(self):
        payload = bytes(range(64)) * 20
        reference, capture = self._manifests(payload)
        capture["target_reached"] = False
        result = compare(reference, capture)
        self.assertFalse(result["passed"])
        self.assertFalse(result["checks"]["capture_target_reached"])

    def test_channel_swap_and_24_to_16_truncation_fail(self):
        left = (0x123456 << 8).to_bytes(4, "little", signed=True)
        right = (-0x234567 << 8).to_bytes(4, "little", signed=True)
        payload = (left + right) * 20
        reference, capture = self._manifests(payload)
        swapped = (right + left) * 20
        capture["sha256"] = hashlib.sha256(swapped).hexdigest()
        self.assertFalse(compare(reference, capture)["passed"])
        truncated = b"".join(chunk[:3][:2] + b"\x00\x00" for chunk in
                             [payload[i:i+4] for i in range(0, len(payload), 4)])
        capture["sha256"] = hashlib.sha256(truncated).hexdigest()
        self.assertFalse(compare(reference, capture)["passed"])

    def test_unexplained_pre_roll_fails_but_documented_reference_can_include_it(self):
        payload = bytes(range(80))
        reference, capture = self._manifests(payload)
        preroll = b"\x00" * 8 + payload
        capture["bytes"] = len(preroll)
        capture["frames"] = len(preroll) // 8
        capture["sha256"] = hashlib.sha256(preroll).hexdigest()
        self.assertFalse(compare(reference, capture)["passed"])

    def test_same_slot_layout_is_byte_identity(self):
        payload = bytes(range(64))
        reference, capture = self._manifests(payload, source_bits=32)
        result = compare(reference, capture)
        self.assertTrue(result["passed"])
        self.assertIn("BYTE-IDENTICAL", result["verdict"])


class LeadingSilenceTest(unittest.TestCase):
    """The driver primes every new stream with zero frames before the first sample: capture = zeros + track (synthetic data only)."""
    RATE = 8000   # low rate keeps the "every frame" search (cap x 1 MiB of hashing) cheap; one test runs the device rates
    LEAD = 1026   # what the driver primes at 8 kHz: ceil(128 ms = 1024 frames / chunk 9) x 9, i.e. 128.25 ms
    FRAME = 8  # stereo, 32-bit slots
    TRACK_FRAMES = 3 * BLOCK_BYTES // 8 + 777   # a bit over 3 MiB: 4 blocks, the last one partial, track end not block aligned

    @classmethod
    def setUpClass(cls):
        rng = random.Random(0xB87)
        # low byte zero, like a 24-bit source in 32-bit slots; the top bytes are never all zero
        raw = bytearray(rng.randbytes(cls.TRACK_FRAMES * cls.FRAME))
        raw[0::4] = bytes(len(raw[0::4]))
        raw[3::4] = bytes((b | 1) for b in raw[3::4])
        cls.usb = bytes(raw)

    def _reference(self, usb=None):
        usb = self.usb if usb is None else usb
        sha = hashlib.sha256(usb).hexdigest()
        return {
            "sample_rate_hz": self.RATE, "channels": 2, "source_bits": 24, "usb_slot_bits": 32,
            "pcm_frames": len(usb) // self.FRAME, "expected_usb_bytes": len(usb),
            "expected_usb_sha256": sha,
            "expected_usb_block_sha256": [hashlib.sha256(usb[i:i + BLOCK_BYTES]).hexdigest() for i in range(0, len(usb), BLOCK_BYTES)],
        }

    def _capture(self, payload: bytes, expected_bytes=None, target_reached=None):
        return {
            "sample_rate_hz": self.RATE, "channels": 2, "slot_bits": 32, "frames": len(payload) // self.FRAME,
            "bytes": len(payload),
            "expected_bytes": len(payload) if expected_bytes is None else expected_bytes,
            "target_reached": (expected_bytes != 0) if target_reached is None else target_reached,
            "sha256": hashlib.sha256(payload).hexdigest(),
            "block_bytes": BLOCK_BYTES,
            "block_sha256": [hashlib.sha256(payload[i:i + BLOCK_BYTES]).hexdigest() for i in range(0, len(payload), BLOCK_BYTES)],
            "format_changed": False,
        }

    def _stopped_at_expected(self, lead_frames: int):
        """What the observer wrote for a track played after `lead_frames` of silence and stopped at the track's byte count."""
        stream = bytes(lead_frames * self.FRAME) + self.usb
        return self._capture(stream[:len(self.usb)], expected_bytes=len(self.usb), target_reached=True)

    def test_no_prefix_still_passes_strict(self):
        result = compare(self._reference(), self._capture(self.usb))
        self.assertTrue(result["passed"])
        self.assertEqual("EXACT", result["verdict_code"])
        self.assertTrue(result["strict"]["passed"])
        self.assertEqual(0, result["leading_silence"]["frames"])
        self.assertIn("SIGNIFICANT-BIT", result["verdict"])

    def test_zero_prefix_cut_at_expected_bytes_passes_and_reports_it(self):
        lead = self.LEAD
        capture = self._stopped_at_expected(lead)
        self.assertFalse(compare_strict(self._reference(), capture)["passed"])
        result = compare(self._reference(), capture, self.usb)
        self.assertTrue(result["passed"], result)
        self.assertEqual("EXACT_AFTER_LEADING_SILENCE", result["verdict_code"])
        self.assertEqual(lead, result["leading_silence"]["frames"])
        self.assertEqual(128.25, result["leading_silence"]["ms"])
        self.assertEqual(lead, result["track_frames_not_covered"])
        self.assertEqual(0, result["trailing_zero_frames"])
        self.assertIn("after 128.2 ms of leading silence", result["verdict"])
        self.assertFalse(result["strict"]["passed"])
        self.assertEqual("NOT VERIFIED", result["strict"]["verdict"])
        json.dumps(result)   # machine readable

    def test_driver_chunk_multiples_and_any_other_lead_are_both_found(self):
        for lead in (0, 1, 9 * 114, 777, 1040):
            result = compare(self._reference(), self._stopped_at_expected(lead), self.usb)
            self.assertTrue(result["passed"], (lead, result))
            self.assertEqual(lead, result["leading_silence"]["frames"])

    def test_zero_prefix_over_the_cap_fails(self):
        cap_frames = int(self.RATE * DEFAULT_MAX_LEAD_MS / 1000)
        self.assertTrue(compare(self._reference(), self._stopped_at_expected(cap_frames), self.usb)["passed"])
        result = compare(self._reference(), self._stopped_at_expected(cap_frames + 1), self.usb)
        self.assertFalse(result["passed"])
        self.assertEqual("NOT_VERIFIED", result["verdict_code"])
        # the same capture is fine when the caller says more silence is expected (a rate-switch pre-roll)
        self.assertTrue(compare(self._reference(), self._stopped_at_expected(cap_frames + 1), self.usb, max_lead_ms=200)["passed"])

    def test_one_changed_sample_fails(self):
        for where in (5 * self.FRAME + 4, 2 * BLOCK_BYTES + 12, len(self.usb) - 1):
            capture = bytearray(bytes(self.LEAD * self.FRAME) + self.usb)[:len(self.usb)]
            capture[min(where, len(capture) - 1)] ^= 0x01
            result = compare(self._reference(), self._capture(bytes(capture), len(self.usb), True), self.usb)
            self.assertFalse(result["passed"], where)
            self.assertEqual("NOT_VERIFIED", result["verdict_code"])

    def test_zeros_inside_the_music_fail(self):
        lead = self.LEAD
        stream = bytearray(bytes(lead * self.FRAME) + self.usb)
        middle = BLOCK_BYTES + 4096
        stream[middle:middle + 64 * self.FRAME] = bytes(64 * self.FRAME)
        result = compare(self._reference(), self._capture(bytes(stream[:len(self.usb)]), len(self.usb), True), self.usb)
        self.assertFalse(result["passed"])
        self.assertEqual("NOT_VERIFIED", result["verdict_code"])
        self.assertEqual(1, result["first_mismatch_block"])

    def test_a_dropped_frame_after_the_silence_fails(self):
        stream = bytes(self.LEAD * self.FRAME) + self.usb[:BLOCK_BYTES + 800] + self.usb[BLOCK_BYTES + 800 + self.FRAME:]
        result = compare(self._reference(), self._capture(stream[:len(self.usb)], len(self.usb), True), self.usb)
        self.assertFalse(result["passed"])

    def test_leading_silence_that_is_not_whole_frames_fails(self):
        stream = bytes(self.LEAD * self.FRAME + 4) + self.usb
        result = compare(self._reference(), self._capture(stream[:len(self.usb)], len(self.usb), True), self.usb)
        self.assertFalse(result["passed"])

    def test_nonzero_lead_in_fails(self):
        stream = bytearray(bytes(self.LEAD * self.FRAME) + self.usb)
        stream[100 * self.FRAME + 3] = 1   # a click inside the "silence"
        result = compare(self._reference(), self._capture(bytes(stream[:len(self.usb)]), len(self.usb), True), self.usb)
        self.assertFalse(result["passed"])

    def test_hand_stopped_capture_may_end_inside_the_track(self):
        stream = (bytes(self.LEAD * self.FRAME) + self.usb)[:2 * BLOCK_BYTES + 5000 * self.FRAME]
        result = compare(self._reference(), self._capture(stream, expected_bytes=0), self.usb)
        self.assertTrue(result["passed"], result)
        expected_uncovered = (len(self.usb) + self.LEAD * self.FRAME - len(stream)) // self.FRAME
        self.assertEqual(expected_uncovered, result["track_frames_not_covered"])

    def test_hand_stopped_capture_may_end_after_the_track_in_silence(self):
        stream = bytes(self.LEAD * self.FRAME) + self.usb + bytes(4000 * self.FRAME)
        result = compare(self._reference(), self._capture(stream, expected_bytes=0), self.usb)
        self.assertTrue(result["passed"], result)
        self.assertEqual(0, result["track_frames_not_covered"])
        self.assertEqual(4000, result["trailing_zero_frames"])

    def test_capture_running_into_the_next_track_is_partial_not_exact(self):
        rng = random.Random(7)
        stream = bytes(self.LEAD * self.FRAME) + self.usb + rng.randbytes(3000 * self.FRAME)
        result = compare(self._reference(), self._capture(stream, expected_bytes=0), self.usb)
        self.assertFalse(result["passed"])
        self.assertEqual("PARTIAL", result["verdict_code"])
        self.assertGreater(result["track_frames_not_covered"], 0)
        self.assertLessEqual(result["track_frames_verified"] + result["track_frames_not_covered"], self.TRACK_FRAMES)

    def test_zero_prefix_without_the_source_says_it_needs_it(self):
        result = compare(self._reference(), self._stopped_at_expected(self.LEAD))
        self.assertFalse(result["passed"])
        self.assertEqual("NOT_VERIFIED_NEEDS_SOURCE", result["verdict_code"])

    def test_wrong_source_is_refused(self):
        other = bytes(reversed(self.usb))
        result = compare(self._reference(), self._stopped_at_expected(self.LEAD), other)
        self.assertFalse(result["passed"])
        self.assertIn("source", result["verdict"])

    def test_target_not_reached_when_a_size_was_requested_fails(self):
        capture = self._stopped_at_expected(self.LEAD)
        capture["target_reached"] = False
        self.assertFalse(compare(self._reference(), capture, self.usb)["passed"])

    def test_format_change_is_not_a_single_track(self):
        capture = self._stopped_at_expected(self.LEAD)
        capture["format_changed"] = True
        self.assertFalse(compare(self._reference(), capture, self.usb)["passed"])

    def test_device_rates_find_the_driver_lead(self):
        # what the device measured on 2026-12-03 (rate: leading zero frames), found in the driver-chunk stage; the cap holds them all
        usb = self.usb[:BLOCK_BYTES + 4096]
        for rate, lead in ((44100, 5670), (48000, 6174), (96000, 12319), (192000, 24704)):
            reference = {**self._reference(usb), "sample_rate_hz": rate}
            capture = {**self._capture((bytes(lead * self.FRAME) + usb)[:len(usb)], len(usb), True), "sample_rate_hz": rate}
            result = compare(reference, capture, usb)
            self.assertTrue(result["passed"], (rate, result))
            self.assertEqual(lead, result["leading_silence"]["frames"])
            self.assertEqual("driver chunk multiple", result["leading_silence"]["found_by"])
            self.assertGreaterEqual(result["leading_silence"]["cap_frames"], lead)

    def test_widen_by_byte_move_equals_the_shift_definition(self):
        rng = random.Random(3)
        for bits in (16, 24):
            width = bits // 8
            pcm = rng.randbytes(width * 1000)
            expected = b"".join(
                struct.pack("<i", int.from_bytes(pcm[i:i + width], "little", signed=True) << (32 - bits))
                for i in range(0, len(pcm), width))
            self.assertEqual(expected, widen_samples(pcm, bits, 32))

    def test_small_single_block_capture(self):
        usb = bytes(range(1, 241)) * 3   # 720 bytes = 90 frames, far under one block
        reference = self._reference(usb)
        stream = bytes(10 * self.FRAME) + usb
        result = compare(reference, self._capture(stream, expected_bytes=0), usb)
        self.assertTrue(result["passed"], result)
        self.assertEqual(10, result["leading_silence"]["frames"])
        self.assertEqual(0, result["track_frames_not_covered"] + result["trailing_zero_frames"])


if __name__ == "__main__":
    unittest.main()
