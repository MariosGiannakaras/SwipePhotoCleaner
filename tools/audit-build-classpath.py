#!/usr/bin/env python3
"""Diagnostic: compare resolved Gradle graphs and verify the build-only constraints."""
import importlib.util
import json
from pathlib import Path
import re
import sys

PINNED = {
    'com.google.guava:guava': '33.8.0-jre',
    'org.apache.commons:commons-lang3': '3.18.0',
    'org.bitbucket.b_c:jose4j': '0.9.6',
    'org.jdom:jdom2': '2.0.6.1',
    'org.bouncycastle:bcprov-jdk18on': '1.85',
    'org.bouncycastle:bcpkix-jdk18on': '1.85',
    'org.bouncycastle:bcutil-jdk18on': '1.85',
}
EDGE = re.compile(r'^(?:\|    |     )*(?:\+--- |\\--- )(.*)$')
COORD = re.compile(r'[A-Za-z0-9_.+\-]+:[A-Za-z0-9_.+\-]+:[A-Za-z0-9_.+\-]+\Z')

def parse_graph(text):
    result = set()
    for line in text.splitlines():
        match = EDGE.match(line)
        if not match:
            continue
        value = match[1]
        if 'FAILED' in value or value.endswith(' (n)'):
            raise ValueError('unresolved dependency: ' + value)
        if value.endswith(' (c)'):
            continue
        value = value.removesuffix(' (*)')
        parts = value.split(' -> ')
        if len(parts) == 1:
            coordinate = parts[0]
        elif len(parts) == 2:
            left = parts[0].split(':')
            if len(left) not in (2, 3) or any(not re.fullmatch(r'[A-Za-z0-9_.+\-]+', part) for part in left):
                raise ValueError('unrecognized requested coordinate: ' + value)
            coordinate = parts[1] if ':' in parts[1] else ':'.join(left[:2] + [parts[1]])
        else:
            raise ValueError('ambiguous edge: ' + value)
        if not COORD.fullmatch(coordinate):
            raise ValueError('unrecognized dependency edge: ' + value)
        result.add(coordinate)
    if not result:
        raise ValueError('empty graph')
    return result

def verify(scopes, expected):
    for scope in ('debug', 'release', 'build'):
        removed = sorted(set(expected[scope]) - scopes[scope])
        added = sorted(scopes[scope] - set(expected[scope]))
        print('BUILD_SECURITY_GRAPH_DELTA ' + json.dumps({'scope': scope, 'removed': removed, 'added': added}, sort_keys=True), flush=True)
        if scope != 'build' and (removed or added):
            raise ValueError('unexpected application runtime graph change: ' + scope)
    for name, version in PINNED.items():
        selected = {c.rsplit(':', 1)[1] for c in scopes['build'] if c.rsplit(':', 1)[0] == name}
        if selected != {version}:
            raise ValueError(f'expected {name}:{version}, selected {sorted(selected)}')


def self_test():
    assert parse_graph('+--- x:y:1 -> 2\n|    +--- a:b:3 (*)\n\\--- x:y:4 (c)\n') == {'x:y:2', 'a:b:3'}
    assert parse_graph('+--- a:b:1 -> c:d:2\n') == {'c:d:2'}
    # Actual run 52620853310: a Compose BOM supplies a versionless request.
    assert parse_graph('+--- androidx.compose.ui:ui-tooling -> 1.13.0\n') == {'androidx.compose.ui:ui-tooling:1.13.0'}
    assert parse_graph('|    +--- a:b -> c:d:2 (*)\n') == {'c:d:2'}
    for bad in ('', '+--- a:b:1 FAILED\n', '+--- a:b:1 (n)\n', '+--- unparsed\n', '+--- invalid -> 1\n', '+--- a:b\n'):
        try:
            parse_graph(bad)
        except ValueError:
            pass
        else:
            raise AssertionError('bad graph accepted')
    stable = {'a:b:1'}
    pins = {f'{name}:{version}' for name, version in PINNED.items()}
    expected = {'debug': list(stable), 'release': list(stable), 'build': sorted(pins)}
    verify({'debug': stable, 'release': stable, 'build': pins}, expected)
    for invalid in ({'debug': {'a:b:2'}, 'release': stable, 'build': pins},
                    {'debug': stable, 'release': stable, 'build': pins - {next(iter(pins))}}):
        try:
            verify(invalid, expected)
        except ValueError:
            pass
        else:
            raise AssertionError('invalid graph accepted')
    print('BUILD_SECURITY_PARSER_SELFTEST=PASS')


def main(directory):
    here = Path(__file__).resolve().parent
    expected = json.loads((here / 'audit-resolved-inventory.json').read_text())
    if expected['candidate'] != '174d25e37b93a02c53c1584468f05edd9828b7bb' or expected['job'] != 162641552149:
        raise ValueError('unexpected baseline inventory')
    scopes = {scope: parse_graph((directory / (scope + '.txt')).read_text()) for scope in ('debug', 'release', 'build')}
    verify(scopes, expected['scopes'])
    spec = importlib.util.spec_from_file_location('audit_osv', here / 'audit-resolved-advisories.py')
    osv = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(osv)
    coordinates = sorted(scopes['build'])
    matches = osv.query_all(coordinates)
    for coordinate in coordinates:
        print('BUILD_SECURITY_OSV ' + json.dumps({'coordinate': coordinate, 'ids': sorted(matches[coordinate])}, sort_keys=True), flush=True)
    print('BUILD_SECURITY_OSV_SUMMARY ' + json.dumps({'queried': len(coordinates), 'matched': sum(bool(v) for v in matches.values())}), flush=True)
    if any(matches.values()):
        raise ValueError('build classpath has database advisory matches; review before compile')
    print('BUILD_SECURITY_GRAPH_PASS (resolved Maven scope only; compilation and runtime separate)', flush=True)


if __name__ == '__main__':
    if sys.argv[1:] == ['--self-test']:
        self_test()
    elif len(sys.argv) == 2:
        main(Path(sys.argv[1]))
    else:
        raise SystemExit('usage: audit-build-classpath.py GRAPH_DIR | --self-test')
