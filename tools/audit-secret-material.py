#!/usr/bin/env python3
"""Redacted signature inventory of every Git blob reachable from one commit.

No network, credential store, environment values, working-tree or raw matches.
This is a bounded signature/path check, not proof that no secret exists.
"""
import argparse
import json
import re
import subprocess
import tempfile
from pathlib import Path

PATTERNS = {
    "private-key": rb"-----BEGIN (?:RSA |EC |DSA |OPENSSH |ENCRYPTED )?PRIVATE KEY-----",
    "github-token": rb"\b(?:gh[pousr]_[A-Za-z0-9]{30,}|github_pat_[A-Za-z0-9_]{45,})\b",
    "aws-key-id": rb"\b(?:AKIA|ASIA)[A-Z0-9]{16}\b",
    "google-api-key": rb"\bAIza[A-Za-z0-9_-]{35}\b",
    "slack-token": rb"\bxox[baprs]-[A-Za-z0-9-]{15,}\b",
    "openai-style-key": rb"\bsk-(?:proj-)?[A-Za-z0-9_-]{32,}\b",
    "jwt": rb"\beyJ[A-Za-z0-9_-]{12,}\.eyJ[A-Za-z0-9_-]{12,}\.[A-Za-z0-9_-]{20,}\b",
    "literal-credential": rb"\b(?:password|passwd|secret|api[_-]?key|access[_-]?token|client[_-]?secret)\s*(?:=|:)\s*[\"'][^\"'$\r\n{}]{12,}[\"']",
    "credential-url": rb"https?://[^/\s:@]+:[^/\s@]+@",
}
COMPILED = {name: re.compile(pattern, re.I if name == "literal-credential" else 0)
            for name, pattern in PATTERNS.items()}
SENSITIVE_NAMES = {b"id_rsa", b"id_dsa", b"id_ecdsa", b"id_ed25519", b".env",
                   b"credentials.json", b"service-account.json", b"local.properties"}
SENSITIVE_SUFFIXES = (b".jks", b".keystore", b".p12", b".pfx", b".key")
MAX_BLOB = 64 * 1024 * 1024
MAX_TOTAL = 6 * 1024 * 1024 * 1024


def git(repo, *args, data=None):
    return subprocess.run(["git", "-C", str(repo), *args], input=data,
                          stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True).stdout


def signature_types(data):
    return sorted(name for name, pattern in COMPILED.items() if pattern.search(data))


def sensitive_path(path):
    name = path.rsplit(b"/", 1)[-1].lower()
    return name in SENSITIVE_NAMES or name.endswith(SENSITIVE_SUFFIXES)


def scan(repo, ref, max_blob=MAX_BLOB, max_total=MAX_TOTAL):
    commit = git(repo, "rev-parse", "--verify", ref + "^{commit}").strip().decode("ascii")
    if git(repo, "rev-parse", "--is-shallow-repository").strip() != b"false":
        raise ValueError("full ancestry required; shallow checkout refused")
    current = set()
    path_candidates = set()
    for row in git(repo, "ls-tree", "-rz", "--full-tree", commit).split(b"\0"):
        if not row:
            continue
        meta, path = row.split(b"\t", 1)
        _, kind, oid = meta.split()
        if kind == b"blob":
            current.add(oid)
            if sensitive_path(path):
                path_candidates.add(oid)
    objects = sorted(set(git(repo, "rev-list", "--objects", "--no-object-names", commit).splitlines()))
    if not objects:
        raise ValueError("empty Git object inventory")
    meta = git(repo, "cat-file", "--batch-check=%(objectname) %(objecttype) %(objectsize)",
               data=b"\n".join(objects) + b"\n").splitlines()
    if len(meta) != len(objects):
        raise ValueError("incomplete object metadata")
    blobs = []
    for expected, line in zip(objects, meta):
        fields = line.split()
        if len(fields) != 3 or fields[0] != expected:
            raise ValueError("missing or mismatched Git object")
        if fields[1] == b"blob":
            blobs.append((expected, int(fields[2])))
    if not current.issubset({oid for oid, _ in blobs}):
        raise ValueError("current tree not fully represented in ancestry")
    hits = []
    skipped = []
    scanned = 0
    total = 0
    with subprocess.Popen(["git", "-C", str(repo), "cat-file", "--batch"],
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                          stderr=subprocess.DEVNULL) as process:
        try:
            for oid, size in blobs:
                if size > max_blob or total + size > max_total:
                    skipped.append({"blob": oid.decode(), "bytes": size, "current": oid in current})
                    continue
                process.stdin.write(oid + b"\n")
                process.stdin.flush()
                if process.stdout.readline().strip().split() != [oid, b"blob", str(size).encode()]:
                    raise ValueError("blob header mismatch")
                data = process.stdout.read(size)
                if len(data) != size or process.stdout.read(1) != b"\n":
                    raise ValueError("truncated blob")
                kinds = signature_types(data)
                if oid in path_candidates:
                    kinds.append("current-sensitive-filename")
                if kinds:
                    hits.append({"blob": oid.decode(), "current": oid in current, "types": kinds})
                scanned += 1
                total += size
        finally:
            process.stdin.close()
            if process.wait(timeout=30) != 0:
                raise ValueError("Git blob stream failed")
    return {"commit": commit, "objects": len(objects), "blobs": len(blobs),
            "current_blobs": len(current), "scanned": scanned, "bytes": total,
            "skipped": skipped, "candidates": hits}


def self_test():
    with tempfile.TemporaryDirectory() as tmp:
        repo = Path(tmp) / "repo"
        repo.mkdir()
        git(repo, "init", "-q")
        git(repo, "config", "user.name", "Synthetic test")
        git(repo, "config", "user.email", "test@example.invalid")
        token = b"gh" + b"p_" + b"A" * 36
        (repo / "historical.txt").write_bytes(b"prefix\x00" + token + b"\x00suffix")
        git(repo, "add", ".")
        git(repo, "commit", "-qm", "synthetic historical blob")
        old_oid = git(repo, "rev-parse", "HEAD:historical.txt").strip().decode()
        (repo / "historical.txt").unlink()
        (repo / "ordinary.txt").write_bytes(b"harmless")
        (repo / ".env").write_bytes(b"placeholder")
        git(repo, "add", "-A")
        git(repo, "commit", "-qm", "synthetic current tree")
        result = scan(repo, "HEAD")
        assert result["scanned"] == result["blobs"] == 3 and not result["skipped"]
        assert result["current_blobs"] == 2
        assert {"blob": old_oid, "current": False, "types": ["github-token"]} in result["candidates"]
        assert sum(c["current"] and c["types"] == ["current-sensitive-filename"] for c in result["candidates"]) == 1
        assert token.decode() not in json.dumps(result)
        limited = scan(repo, "HEAD", max_blob=8)
        assert limited["scanned"] == 1 and len(limited["skipped"]) == 2
        assert sensitive_path(b"dir/KEY.JKS") and not sensitive_path(b".env.example")
        assert not signature_types(b"password=\"$SECRET_PASSWORD\"")
        clone = Path(tmp) / "shallow"
        git(Path(tmp), "clone", "-q", "--depth", "1", repo.as_uri(), str(clone))
        try:
            scan(clone, "HEAD")
            raise AssertionError("shallow scan accepted")
        except ValueError as error:
            assert "shallow" in str(error)
    print("AUDIT_SECRET_SCAN_SELF_TEST_PASS cases=9")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ref", default="HEAD")
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()
    if args.self_test:
        self_test()
        return 0
    result = scan(Path.cwd(), args.ref)
    print("AUDIT_SECRET_SCAN " + json.dumps(result, sort_keys=True))
    if result["skipped"]:
        print("AUDIT_SECRET_SCAN_INCOMPLETE")
        return 2
    if result["candidates"]:
        print("AUDIT_SECRET_SCAN_REVIEW_REQUIRED")
        return 1
    print("AUDIT_SECRET_SCAN_NO_SIGNATURE_MATCH")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
