#!/usr/bin/env python3
"""Read-only, bounded characterization of terminal Samsung SEF on test JPEGs.

This recognizes a strict SEFH/SEFT layout only. It never writes media, decodes
private payloads, certifies absence of grouping metadata or proves Gallery
behavior. HEIC, other trailer layouts and malformed data remain unclassified.
Reference: ExifTool Samsung.pm (Samsung Trailer parsing and observed tag names).
"""
import argparse
import hashlib
import json
import os
import stat
import struct

MAX_BYTES = 512 * 1024 * 1024
MAX_DIRECTORY = 65535
MAX_ENTRIES = 256
MAX_NAME = 256
KNOWN = {
    0x09E0: (b"Burst_Shot_Info", "burst_info"),
    0x09E1: (b"BurstShot_Best_Photo_Info", "burst_best_photo"),
    0x0A01: (b"Image_UTC_Data", "utc"),
    0x0A30: (b"MotionPhoto_Data", "motion_photo"),
}


def read_at(stream, offset, length):
    stream.seek(offset)
    data = stream.read(length)
    if len(data) != length:
        raise ValueError("short read")
    return data


def classify(stream, size):
    if size < 2 or read_at(stream, 0, 2) != b"\xff\xd8":
        return {"status": "unsupported_not_jpeg"}
    if size < 4 or read_at(stream, size - 4, 4) != b"SEFT":
        return {"status": "no_terminal_seft"}
    if size < 8:
        return {"status": "unclassified_seft"}
    try:
        length, = struct.unpack("<I", read_at(stream, size - 8, 4))
        start = size - 8 - length
        if not 12 <= length <= MAX_DIRECTORY or start < 2:
            raise ValueError("directory bounds")
        directory = read_at(stream, start, length)
        version, count = struct.unpack_from("<II", directory, 4)
        if directory[:4] != b"SEFH" or version != 101 or not 1 <= count <= MAX_ENTRIES:
            raise ValueError("unsupported directory header")
        if length != 12 + count * 12:
            raise ValueError("unsupported directory size")
        spans, flags = [], set()
        for index in range(count):
            at = 12 + index * 12
            zero, kind, distance, block_size = struct.unpack_from("<HHII", directory, at)
            pos = start - distance
            if zero != 0 or pos < 2 or not 8 <= block_size <= distance:
                raise ValueError("block bounds")
            end = pos + block_size
            if any(pos < right and left < end for left, right in spans):
                raise ValueError("overlapping blocks")
            spans.append((pos, end))
            header = read_at(stream, pos, 8)
            if header[:4] != directory[at:at + 4]:
                raise ValueError("block type disagreement")
            name_size, = struct.unpack_from("<I", header, 4)
            if not 1 <= name_size <= MAX_NAME or name_size > block_size - 8:
                raise ValueError("name bounds")
            name = read_at(stream, pos + 8, name_size)
            if kind in KNOWN:
                expected, flag = KNOWN[kind]
                if name != expected:
                    raise ValueError("known type/name disagreement")
                flags.add(flag)
            elif any(name == expected for expected, _ in KNOWN.values()):
                raise ValueError("known name/type disagreement")
        return {"status": "recognized_terminal_sef", "entries": count,
                "flags": sorted(flags)}
    except (ValueError, struct.error):
        return {"status": "unclassified_seft"}


def identity(info):
    return (info.st_dev, info.st_ino, info.st_size, info.st_mtime_ns, info.st_ctime_ns)


def inspect_file(path):
    # Refuse symlinks/nonregular files; compare the opened object to the path.
    # Nonblocking open avoids waiting on a raced FIFO before the fstat check.
    before = os.stat(path, follow_symlinks=False)
    if not stat.S_ISREG(before.st_mode) or not 2 <= before.st_size <= MAX_BYTES:
        raise ValueError("unsupported file")
    fd = os.open(path, os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0) | getattr(os, "O_NONBLOCK", 0))
    with os.fdopen(fd, "rb") as stream:
        opened = os.fstat(stream.fileno())
        if not stat.S_ISREG(opened.st_mode) or identity(opened) != identity(before):
            raise ValueError("file changed")
        report = classify(stream, opened.st_size)
        stream.seek(0)
        digest = hashlib.sha256()
        remaining = opened.st_size
        while remaining:
            block = stream.read(min(65536, remaining))
            if not block:
                raise ValueError("file changed")
            digest.update(block)
            remaining -= len(block)
        if stream.read(1) or identity(os.fstat(stream.fileno())) != identity(opened) or \
                identity(os.stat(path, follow_symlinks=False)) != identity(opened):
            raise ValueError("file changed")
    return {**report, "size": opened.st_size, "sha256": digest.hexdigest()}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("files", nargs="+", help="explicit disposable fixture files only")
    args = parser.parse_args()
    if len(args.files) > 50:
        parser.error("at most 50 explicit files")
    results = []
    for index, path in enumerate(args.files):
        try:
            results.append({"fixture": index + 1, **inspect_file(path)})
        except (OSError, ValueError):
            results.append({"fixture": index + 1, "status": "unreadable_or_changed"})
    print(json.dumps(results, sort_keys=True))
    return 0 if all(r["status"] in {"recognized_terminal_sef", "no_terminal_seft"} for r in results) else 1


if __name__ == "__main__":
    raise SystemExit(main())
