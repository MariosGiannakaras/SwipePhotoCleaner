"""Synthetic trace regression; no Android runtime or provider evidence."""
import runpy
import unittest
from pathlib import Path

C = runpy.run_path(str(Path(__file__).with_name('check-d24-owned-trace.py')))
R, J, E, P = (C[key] for key in ('READER', 'JOURNAL', 'EXECUTOR', 'PATCH'))
CAP, INIT = C['CAPTURE'], C['INITIAL']
SHA = 'a' * 64
B = [R] * 3 + [J + 'RENAME_INTENT', C['RENAME_RECOVERY'], E] + [R] * 3 + [
    f'BURST_PROVIDER_PROBE renamed=true bytes_unchanged=true dates_preserved=true capture_before={CAP} capture_after={CAP} '
    f'modified_before=123 modified_after=123 mtime_before=123000 mtime_after=123000 sha_before={SHA} sha_after={SHA} inventory=3 external_gallery=NOT_RUN']
# The combined probe retains its one Date fixture in the same directory.
BC = B[:-1] + [B[-1].replace('inventory=3', 'inventory=4')]
D = [P, f'DATE_FIXTURE method=same_length_mtime_preserved initial={INIT} postExif={INIT} expected={CAP} initial_size=321 indexed_size=321 physical_size=321',
     R, J + 'TOUCH_INTENT', R, R, E, R,
     f'DATE_PROVIDER_PROBE stale=true before={INIT} unchanged_scan={INIT} after_mtime_before_scan={INIT} touched_scan={CAP} '
     f'restored_scan={CAP} expected={CAP} exact_correction=true indexed_modified_preserved=true indexed_size_coherent=true '
     f'before_indexed_size=321 final_indexed_size=321 physical_size=321 bytes_unchanged=true mtime_restored=true sha_before={SHA} sha_after={SHA} external_gallery=NOT_RUN']


def trace(lines):
    return '\n'.join('I/SPC_D24_PROBE( 123): ' + line for line in lines)


class OwnedTraceTest(unittest.TestCase):
    def test_exact_positive(self):
        for mode, lines in [('burst', B), ('date', D), ('both', D+BC)]:
            with self.subTest(mode=mode):
                C['check'](mode, trace(['ROW synthetic', *lines, 'DESCRIPTOR_VIEW synthetic']))

    def test_missing_duplicate_wrong_reordered(self):
        for mode, lines in [('burst', B), ('date', D), ('both', D+BC)]:
            for i, line in enumerate(lines):
                for bad in (lines[:i]+lines[i+1:], lines[:i]+[line]+lines[i:], lines[:i]+[line+' wrong=true']+lines[i+1:]):
                    with self.subTest(mode=mode, index=i, bad=bad), self.assertRaises(ValueError):
                        C['check'](mode, trace(bad))
            with self.assertRaises(ValueError):
                C['check'](mode, trace(list(reversed(lines))))

    def test_mode_specific_inventory(self):
        for mode, lines in [('burst', BC), ('both', D+B),
                            ('both', D+BC[:-1]+[BC[-1].replace('inventory=4', 'inventory=5')])]:
            with self.subTest(mode=mode), self.assertRaises(ValueError):
                C['check'](mode, trace(lines))

    def test_false_or_inconsistent_readback(self):
        for mode, lines, substitutions in [
            ('burst', B, [('dates_preserved=true', 'dates_preserved=false'), ('capture_after='+CAP, 'capture_after=1'),
                          ('modified_after=123', 'modified_after=124'), ('mtime_after=123000', 'mtime_after=124000'),
                          ('inventory=3', 'inventory=2')]),
            ('date', D, [('stale=true', 'stale=false'), ('exact_correction=true', 'exact_correction=false'),
                        ('restored_scan='+CAP, 'restored_scan='+INIT), ('indexed_modified_preserved=true', 'indexed_modified_preserved=false'),
                        ('final_indexed_size=321', 'final_indexed_size=322'), ('before='+INIT, 'before=1')])]:
            for old, new in substitutions + [('sha_after='+SHA, 'sha_after='+'b'*64), ('external_gallery=NOT_RUN', 'external_gallery=PASS')]:
                with self.subTest(mode=mode, old=old), self.assertRaises(ValueError):
                    C['check'](mode, trace(lines[:-1]+[lines[-1].replace(old, new)]))
        with self.assertRaises(ValueError):
            C['check']('date', trace(D[:1]+[D[1].replace('321', '322')]+D[2:]))

    def test_wrong_mode_and_unexpected_marker(self):
        for mode, lines in [('burst', D), ('date', B), ('unknown', D), ('both', B+D), ('both', D+D), ('both', D), ('burst', B+['REPAIR_FAILURE contradictory=true'])]:
            with self.subTest(mode=mode), self.assertRaises(ValueError):
                C['check'](mode, trace(lines))


if __name__ == '__main__':
    unittest.main()
