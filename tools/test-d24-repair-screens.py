#!/usr/bin/env python3
"""Host-only synthetic fixtures for the repair screenshot inventory gate."""
import contextlib
import io
from pathlib import Path
import runpy
import unittest
from unittest.mock import patch

from PIL import Image

MODULE = runpy.run_path(str(Path(__file__).with_name('log-d24-repair-screens.py')))
export = MODULE['export']
FRAMES = MODULE['FRAMES']


def png(i):
    out = io.BytesIO()
    Image.new('RGB', (108, 240), (i * 20, 50, 180)).save(out, 'PNG')
    return out.getvalue()


class RepairScreensTest(unittest.TestCase):
    def run_scope(self, scope, fault=None):
        labels = FRAMES[scope]
        names = [f'{label}.png' for label in labels]
        if fault == 'missing':
            names.pop()
        elif fault == 'extra':
            names.append('unexpected.png')
        elif fault == 'duplicate-name':
            names.append(names[0])

        def adb(*args):
            if args[:2] == ('shell', 'ls'):
                return '\n'.join(names).encode('ascii')
            i = labels.index(Path(args[-1]).stem)
            if fault == 'corrupt' and i == 2:
                return b'invalid'
            if fault == 'duplicate-frame' and i == 2:
                i = 1
            return png(i)

        output = io.StringIO()
        with patch.dict(export.__globals__, {'adb': adb}), contextlib.redirect_stdout(output):
            export(scope)
        return output.getvalue()

    def test_exact_both_scopes(self):
        for scope, labels in FRAMES.items():
            with self.subTest(scope=scope):
                output = self.run_scope(scope)
                self.assertEqual(output.count('_WEBP_BASE64_BEGIN'), len(labels))
                self.assertIn(f'D24_REPAIR_VISUAL_CAPTURED scope={scope} count={len(labels)}', output)

    def test_reject_bad_evidence(self):
        for scope in FRAMES:
            for fault in ('missing', 'extra', 'duplicate-name', 'corrupt', 'duplicate-frame'):
                with self.subTest(scope=scope, fault=fault), self.assertRaises(ValueError):
                    self.run_scope(scope, fault)


if __name__ == '__main__':
    unittest.main()
