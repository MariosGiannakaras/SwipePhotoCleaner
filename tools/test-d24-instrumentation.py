"""Exercise the shared completed-method gate using synthetic runner reports."""
import runpy
import unittest
from pathlib import Path

check = runpy.run_path(str(Path(__file__).with_name('check-d24-instrumentation.py')))['check']
CLASS = 'com.marios.swipephotocleaner.data.MediaPerformanceDeviceTest'
METHOD = 'boundedProviderScanThumbnailAndVerifiedMoveCosts'
C = 'INSTRUMENTATION_STATUS: class=' + CLASS
T = 'INSTRUMENTATION_STATUS: test=' + METHOD
START = 'INSTRUMENTATION_STATUS_CODE: 1'
FINISH = 'INSTRUMENTATION_STATUS_CODE: 0'
OK = 'OK (1 test)'
END = 'INSTRUMENTATION_CODE: -1'
GOOD = [C, T, START, C, T, FINISH, OK, END]


class InstrumentationTest(unittest.TestCase):
    def test_exact_method(self):
        check('\n'.join(GOOD), CLASS, METHOD)
        check('\n'.join([T, 'INSTRUMENTATION_STATUS: stream=', C, START, T, C, FINISH,
                         'INSTRUMENTATION_RESULT: stream=', 'Time: 0.1', '', OK, '', END]), CLASS, METHOD)

    def test_missing_duplicate_wrong_fields(self):
        for i, line in enumerate(GOOD):
            for bad in (GOOD[:i] + GOOD[i+1:], GOOD[:i] + [line] + GOOD[i:],
                        GOOD[:i] + [line + ' wrong'] + GOOD[i+1:]):
                with self.subTest(index=i, report=bad), self.assertRaises(ValueError):
                    check('\n'.join(bad), CLASS, METHOD)

    def test_misassociated_or_contradictory_evidence(self):
        cases = [
            [C, C, T, START, T, FINISH, OK, END],
            [C, T, START, FINISH, C, T, OK, END],
            [C, T, FINISH, C, T, START, OK, END],
            [C, T, START, C, T, FINISH, END, OK],
            GOOD + [C, T], GOOD + ['INSTRUMENTATION_STATUS_CODE: -2'],
            GOOD + ['INSTRUMENTATION_CODE: 0'], GOOD + ['FAILURES!!!'],
            GOOD + ['INSTRUMENTATION_FAILED: runner'], GOOD + ['INSTRUMENTATION_ABORTED: runner'],
            GOOD[:5] + ['INSTRUMENTATION_STATUS: class=other.Test'] + GOOD[5:],
            GOOD[:5] + ['INSTRUMENTATION_STATUS: test=otherMethod'] + GOOD[5:],
        ]
        for bad in cases:
            with self.subTest(report=bad), self.assertRaises(ValueError):
                check('\n'.join(bad), CLASS, METHOD)


if __name__ == '__main__':
    unittest.main()
