#!/usr/bin/env python3
"""Fail-closed host classification of owned synthetic repair probe evidence."""
import re
import sys
from pathlib import Path

READER = 'REPAIR_READER_PROBE exact_row_bytes_identity=true alias_rejected=true'
JOURNAL = 'REPAIR_JOURNAL_PROBE durable_intent_reopened=true replay_rejected=true stage='
EXECUTOR = 'REPAIR_EXECUTOR_PROBE verified_stage=true replay_rejected=true owned_only=true'
RENAME_RECOVERY = 'REPAIR_RENAME_RECOVERY_PROBE durable_reopen=true corrupt_refused=true stale_refused=true exact_readonly=true replay_refused=true'
PATCH = 'DATE_FIXTURE_PATCH same_length=true original_mtime_restored=true exact_expected_bytes=true'
CAPTURE = '1593642600125'
INITIAL = '1625178600125'
NUM = r'[1-9][0-9]*'
DATE = rf'(?:null|{NUM})'
SHA = r'[0-9a-f]{64}'


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def match(pattern, line):
    result = re.fullmatch(pattern, line)
    require(result is not None, f'invalid marker: {line}')
    return result.groupdict()


def check(mode, trace):
    lines = []
    for raw in trace.splitlines():
        entry = re.fullmatch(r'I/SPC_D24_PROBE\( *[0-9]+\): (.*)', raw)
        if entry:
            line = entry[1]
            if not line.startswith(('ROW ', 'DESCRIPTOR_VIEW ')):
                lines.append(line)
    check_lines(mode, lines)


def check_lines(mode, lines, *, burst_inventory=3):
    if mode == 'both':
        # The ordinary A05 probe runs Date first, then Burst, exactly once.
        require(len(lines) == 19, 'wrong combined repair marker count')
        check_lines('date', lines[:9])
        check_lines('burst', lines[9:], burst_inventory=4)
    elif mode == 'burst':
        require(len(lines) == 10, 'wrong Burst marker count')
        require(lines[:-1] == [READER] * 3 + [JOURNAL + 'RENAME_INTENT', RENAME_RECOVERY, EXECUTOR] + [READER] * 3,
                'wrong Burst evidence sequence')
        fields = match(
            rf'BURST_PROVIDER_PROBE renamed=true bytes_unchanged=true dates_preserved=true '
            rf'capture_before=(?P<c>{NUM}) capture_after=(?P=c) '
            rf'modified_before=(?P<m>{NUM}) modified_after=(?P=m) '
            rf'mtime_before=(?P<t>{NUM}) mtime_after=(?P=t) '
            rf'sha_before=(?P<s>{SHA}) sha_after=(?P=s) inventory={burst_inventory} external_gallery=NOT_RUN', lines[-1])
        require(fields['c'] == CAPTURE, 'unexpected Burst fixture capture date')
    elif mode == 'date':
        require(len(lines) == 9, 'wrong Date marker count')
        require(lines[0] == PATCH and lines[2:-1] == [READER, JOURNAL + 'TOUCH_INTENT', READER, READER, EXECUTOR, READER],
                'wrong Date evidence sequence')
        fixture = match(
            rf'DATE_FIXTURE method=same_length_mtime_preserved initial={INITIAL} postExif=(?P<before>{DATE}) expected={CAPTURE} '
            rf'initial_size=(?P<size>{NUM}) indexed_size=(?P=size) physical_size=(?P=size)', lines[1])
        result = match(
            rf'DATE_PROVIDER_PROBE stale=true before=(?P<before>{DATE}) unchanged_scan={DATE} '
            rf'after_mtime_before_scan={DATE} touched_scan={DATE} restored_scan={CAPTURE} expected={CAPTURE} exact_correction=true '
            rf'indexed_modified_preserved=true indexed_size_coherent=true before_indexed_size=(?P<size>{NUM}) '
            rf'final_indexed_size=(?P=size) physical_size=(?P=size) bytes_unchanged=true mtime_restored=true '
            rf'sha_before=(?P<s>{SHA}) sha_after=(?P=s) external_gallery=NOT_RUN', lines[-1])
        require(result['before'] == fixture['before'] != CAPTURE and result['size'] == fixture['size'],
                'Date fixture/readback disagreement')
    else:
        raise ValueError('unknown owned probe mode')


if __name__ == '__main__':
    try:
        if len(sys.argv) != 3:
            raise ValueError('usage: check-d24-owned-trace.py MODE TRACE')
        check(sys.argv[1], Path(sys.argv[2]).read_text())
    except (ValueError, OSError) as exc:
        sys.exit(f'D24_OWNED_EVIDENCE_REFUSED: {exc}')
    print(f'D24_OWNED_EVIDENCE_VERIFIED mode={sys.argv[1]} external_gallery=NOT_RUN')
