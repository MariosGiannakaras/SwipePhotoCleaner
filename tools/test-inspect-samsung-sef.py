#!/usr/bin/env python3
import hashlib
import importlib.util
import io
import os
from pathlib import Path
import struct
import tempfile
import unittest

spec = importlib.util.spec_from_file_location("sef", Path(__file__).with_name("inspect-samsung-sef.py"))
sef = importlib.util.module_from_spec(spec)
spec.loader.exec_module(sef)


def fixture(entries):
    data = bytearray(b"\xff\xd8\xff\xd9")
    positions = []
    for kind, name, payload in entries:
        block = struct.pack("<HHI", 0, kind, len(name)) + name + payload
        positions.append((kind, len(data), len(block)))
        data.extend(block)
    start = len(data)
    directory = b"SEFH" + struct.pack("<II", 101, len(entries))
    directory += b"".join(struct.pack("<HHII", 0, kind, start - pos, size)
                          for kind, pos, size in positions)
    return bytes(data) + directory + struct.pack("<I", len(directory)) + b"SEFT"


def result(data):
    return sef.classify(io.BytesIO(data), len(data))


class SefTests(unittest.TestCase):
    def test_known_markers(self):
        data = fixture([(kind, name, b"synthetic") for kind, (name, _) in sef.KNOWN.items()])
        self.assertEqual(result(data), {"status": "recognized_terminal_sef", "entries": 4,
                                        "flags": ["burst_best_photo", "burst_info", "motion_photo", "utc"]})

    def test_unknown_not_proof_of_no_burst(self):
        self.assertEqual(result(fixture([(0xFFFF, b"VendorUnknown", b"x")])),
                         {"status": "recognized_terminal_sef", "entries": 1, "flags": []})

    def test_signature_is_not_directory_proof(self):
        self.assertEqual(result(b"\xff\xd8SEFT")["status"], "unclassified_seft")
        self.assertEqual(result(b"\xff\xd8\x00\x00\x00\x00SEFT")["status"], "unclassified_seft")
        self.assertEqual(result(b"\xff\xd8SEFT\xff\xd9")["status"], "no_terminal_seft")
        self.assertEqual(result(b"ftypheicSEFT")["status"], "unsupported_not_jpeg")

    def test_malformed_directory_and_entries(self):
        original = fixture([(0x09E0, b"Burst_Shot_Info", b"x"), (0x0A01, b"Image_UTC_Data", b"y")])
        start = len(original) - 8 - 36
        mutations = [(len(original)-8, 0xFFFFFFFF), (start+4, 102), (start+8, 0),
                     (start+8, 0xFFFFFFFF), (start+16, 0xFFFFFFFF), (start+20, 0xFFFFFFFF),
                     (start+28, struct.unpack_from("<I", original, start+16)[0]),
                     (8, 0xFFFFFFFF)]
        for offset, value in mutations:
            changed = bytearray(original)
            struct.pack_into("<I", changed, offset, value)
            with self.subTest(offset=offset, value=value):
                self.assertEqual(result(bytes(changed))["status"], "unclassified_seft")
        changed = bytearray(original)
        changed[6] ^= 1
        self.assertEqual(result(bytes(changed))["status"], "unclassified_seft")

    def test_type_name_disagreement(self):
        self.assertEqual(result(fixture([(0x09E0, b"wrong", b"x")]))["status"], "unclassified_seft")
        self.assertEqual(result(fixture([(0xFFFF, b"Burst_Shot_Info", b"x")]))["status"], "unclassified_seft")

    def test_readonly_and_rename_comparison(self):
        data = fixture([(0x09E0, b"Burst_Shot_Info", b"synthetic")])
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "fixture.jpg"
            path.write_bytes(data)
            before = path.stat()
            observed = sef.inspect_file(path)
            self.assertEqual(observed["sha256"], hashlib.sha256(data).hexdigest())
            self.assertEqual(path.read_bytes(), data)
            self.assertEqual(path.stat().st_mtime_ns, before.st_mtime_ns)
            self.assertEqual(path.stat().st_ctime_ns, before.st_ctime_ns)
            renamed = path.with_name("fixture_saved.jpg")
            path.rename(renamed)
            self.assertEqual(sef.inspect_file(renamed), observed)
            if hasattr(os, "symlink"):
                link = renamed.with_name("link.jpg")
                link.symlink_to(renamed)
                with self.assertRaises(ValueError):
                    sef.inspect_file(link)


if __name__ == "__main__":
    unittest.main(verbosity=2)
