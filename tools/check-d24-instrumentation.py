#!/usr/bin/env python3
"""Require one exact completed AndroidJUnitRunner method, not count-only evidence."""
import sys
from pathlib import Path


def check(report, klass, method):
    pending = {}
    stages = []
    result_seen = False
    terminal_seen = False
    for line in report.splitlines():
        if line.startswith('INSTRUMENTATION_STATUS: '):
            if result_seen or terminal_seen:
                raise ValueError('status after completion')
            key, sep, value = line.removeprefix('INSTRUMENTATION_STATUS: ').partition('=')
            if sep and key in ('class', 'test'):
                if key in pending:
                    raise ValueError('duplicate method identity field')
                pending[key] = value
        elif line.startswith('INSTRUMENTATION_STATUS_CODE:'):
            if result_seen or terminal_seen or pending != {'class': klass, 'test': method}:
                raise ValueError('unexpected or incomplete method identity')
            expected = ('INSTRUMENTATION_STATUS_CODE: 1', 'INSTRUMENTATION_STATUS_CODE: 0')
            if len(stages) >= len(expected) or line != expected[len(stages)]:
                raise ValueError('unexpected instrumentation status')
            stages.append(line)
            pending.clear()
        elif line.startswith('OK ('):
            if pending or len(stages) != 2 or result_seen or terminal_seen or line != 'OK (1 test)':
                raise ValueError('unexpected test summary')
            result_seen = True
        elif line.startswith('INSTRUMENTATION_CODE:'):
            if pending or len(stages) != 2 or not result_seen or terminal_seen or line != 'INSTRUMENTATION_CODE: -1':
                raise ValueError('unexpected instrumentation terminal code')
            terminal_seen = True
        elif line.startswith(('FAILURES!!!', 'INSTRUMENTATION_FAILED:', 'INSTRUMENTATION_ABORTED:')):
            raise ValueError('contradictory failure evidence')
    if pending or len(stages) != 2 or not result_seen or not terminal_seen:
        raise ValueError('incomplete instrumentation evidence')


if __name__ == '__main__':
    try:
        if len(sys.argv) != 4:
            raise ValueError('usage: check-d24-instrumentation.py REPORT CLASS METHOD')
        check(Path(sys.argv[1]).read_text(), sys.argv[2], sys.argv[3])
    except (ValueError, OSError) as exc:
        sys.exit(f'D24_INSTRUMENTATION_EVIDENCE_REFUSED: {exc}')
    print(f'D24_INSTRUMENTATION_EXACT_METHOD {sys.argv[2]}#{sys.argv[3]}')
