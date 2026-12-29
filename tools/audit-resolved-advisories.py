#!/usr/bin/env python3
"""Read-only OSV review of the exact #301 Maven dependency-report inventory."""
import json
import re
import sys
from pathlib import Path
from urllib.request import Request, urlopen

BASE = "https://api.osv.dev/v1/"
COUNTS = {"debug": 142, "release": 137, "build": 116}
CANDIDATE = "174d25e37b93a02c53c1584468f05edd9828b7bb"
COORD = re.compile(r"[A-Za-z0-9_.+\-]+:[A-Za-z0-9_.+\-]+:[A-Za-z0-9_.+\-]+\Z")
ADVISORY = re.compile(r"[A-Za-z0-9_.\-]{1,160}\Z")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def load_inventory(doc):
    require(doc.get("candidate") == CANDIDATE and doc.get("job") == 162641552149,
            "unexpected evidence source")
    scopes = doc.get("scopes", {})
    require(set(scopes) == set(COUNTS), "missing or unexpected graph")
    coordinates = {}
    for scope, expected in COUNTS.items():
        rows = scopes[scope]
        require(isinstance(rows, list) and len(rows) == expected, "wrong graph count")
        require(all(isinstance(x, str) and COORD.fullmatch(x) for x in rows), "invalid coordinate")
        require(rows == sorted(set(rows)), "duplicate or unordered coordinates")
        for row in rows:
            coordinates.setdefault(row, []).append(scope)
    return dict(sorted(coordinates.items()))


def request(path, payload=None):
    data = None if payload is None else json.dumps(payload).encode("utf-8")
    req = Request(BASE + path, data=data, headers={"Content-Type": "application/json", "Accept": "application/json"})
    with urlopen(req, timeout=30) as response:
        require(response.status == 200 and response.geturl().startswith(BASE), "unexpected advisory endpoint response")
        raw = response.read(4 * 1024 * 1024 + 1)
    require(len(raw) <= 4 * 1024 * 1024, "oversize advisory response")
    return json.loads(raw)


def query_all(coordinates, fetch=request):
    found = {c: set() for c in coordinates}
    for start in range(0, len(coordinates), 50):
        pending = [(c, None) for c in coordinates[start:start + 50]]
        seen_tokens = set()
        for _ in range(8):
            if not pending:
                break
            queries = []
            for coord, token in pending:
                name, version = coord.rsplit(":", 1)
                query = {"package": {"ecosystem": "Maven", "name": name}, "version": version}
                if token:
                    query["page_token"] = token
                queries.append(query)
            result = fetch("querybatch", {"queries": queries})
            results = result.get("results") if isinstance(result, dict) else None
            require(isinstance(results, list) and len(results) == len(pending), "incomplete batch response")
            remaining = []
            for (coord, _), row in zip(pending, results):
                require(isinstance(row, dict) and not (set(row) - {"vulns", "next_page_token"}), "unexpected query result")
                vulns = row.get("vulns", [])
                require(isinstance(vulns, list), "invalid advisory list")
                for vuln in vulns:
                    vid = vuln.get("id") if isinstance(vuln, dict) else None
                    require(isinstance(vid, str) and ADVISORY.fullmatch(vid), "invalid advisory ID")
                    found[coord].add(vid)
                if "next_page_token" in row:
                    token = row["next_page_token"]
                    require(isinstance(token, str) and token and (coord, token) not in seen_tokens, "invalid/repeated page token")
                    seen_tokens.add((coord, token))
                    remaining.append((coord, token))
            pending = remaining
        require(not pending, "unconsumed advisory pages")
    return found


def scan(doc):
    coords = load_inventory(doc)
    found = query_all(list(coords))
    for coord, scopes in coords.items():
        print("OSV_COORDINATE " + json.dumps({"coordinate": coord, "scopes": scopes, "ids": sorted(found[coord])}, sort_keys=True), flush=True)
    ids = sorted(set().union(*found.values()))
    require(len(ids) <= 100, "advisory detail budget exceeded; explicit continuation required")
    for vid in ids:
        detail = request("vulns/" + vid)
        require(isinstance(detail, dict) and detail.get("id") == vid, "mismatched advisory detail")
        matched = [c for c in coords if vid in found[c]]
        names = {c.rsplit(":", 1)[0] for c in matched}
        affected = [a for a in detail.get("affected", []) if a.get("package", {}).get("ecosystem") == "Maven" and a.get("package", {}).get("name") in names]
        require(bool(affected) or bool(detail.get("withdrawn")), "advisory detail lacks matched Maven scope")
        print("OSV_ADVISORY " + json.dumps({"id": vid, "aliases": detail.get("aliases", []),
              "modified": detail.get("modified"), "withdrawn": detail.get("withdrawn"),
              "summary": detail.get("summary", "")[:500], "severity": detail.get("severity", []),
              "coordinates": matched, "affected": [{"package": a.get("package"), "ranges": a.get("ranges", []),
              "severity": a.get("severity", [])} for a in affected]}, sort_keys=True), flush=True)
    print("OSV_INVENTORY_COMPLETE " + json.dumps({"candidate": CANDIDATE, "queried": len(coords),
          "scopes": COUNTS, "matched_coordinates": sum(bool(v) for v in found.values()), "distinct_advisories": len(ids)}, sort_keys=True))
    print("OSV_LOOKUP_PASS (database coverage only; exploitability and risk disposition separate)")


def self_test():
    coords = ["a:b:1", "c:d:2"]
    replies = iter([{"results": [{"vulns": [{"id": "GHSA-test-1"}], "next_page_token": "next"}, {}]},
                    {"results": [{"vulns": [{"id": "GHSA-test-2"}]}]}])
    calls = []
    def fake(path, body):
        calls.append(body)
        return next(replies)
    assert query_all(coords, fake) == {coords[0]: {"GHSA-test-1", "GHSA-test-2"}, coords[1]: set()}
    assert calls[1]["queries"] == [{"package": {"ecosystem": "Maven", "name": "a:b"}, "version": "1", "page_token": "next"}]
    for response in ({"results": []}, {"results": [{"vulns": "bad"}, {}]},
                     {"results": [{"vulns": [{"id": "../bad"}]}, {}]},
                     {"results": [{"error": "failed"}, {}]}):
        try:
            query_all(coords, lambda *_: response)
        except ValueError:
            pass
        else:
            raise AssertionError("invalid response accepted")
    try:
        query_all(coords[:1], lambda *_: {"results": [{"next_page_token": "same"}]})
    except ValueError:
        pass
    else:
        raise AssertionError("repeated token accepted")
    try:
        load_inventory({"candidate": CANDIDATE, "job": 162641552149, "scopes": {}})
    except ValueError:
        pass
    else:
        raise AssertionError("missing inventory accepted")
    print("OSV_LOOKUP_SELFTEST=PASS")


if __name__ == "__main__":
    if sys.argv[1:] == ["--self-test"]:
        self_test()
    elif len(sys.argv) == 2:
        scan(json.loads(Path(sys.argv[1]).read_text()))
    else:
        raise SystemExit("usage: audit-resolved-advisories.py MANIFEST | --self-test")
