"""Run with python tools/test_android_evidence.py. No device required."""

import io
import os
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path
from unittest.mock import patch

import android_evidence as evidence


PUBLIC = b'<node text="Continue" password="false" bounds="[2,4][12,20]" />'
PRIVATE = (
    b'<node password="true" class="android.widget.EditText" bounds="[1,2][3,4]" '
    b'text="marker" content-desc="private-desc" hint="private-hint" extra="unknown">'
    b'inner<node password="false" text="private-child" />tail</node>'
)
CLEAN = b'<hierarchy>' + PUBLIC + b'</hierarchy>'
SENSITIVE = b'<hierarchy>' + PRIVATE + PUBLIC + b'</hierarchy>'
PNG = b'\x89PNG\r\n\x1a\n' + b'\0' * 1024 + b'\x00\x00\x00\x00IEND\xaeB`\x82'
START = '1798617600.123456789'
PACKAGE = b'package:net.exyz.app.debug uid:10111\r\npackage:net.exyz.app uid:10123\r\n'


class HierarchyTest(unittest.TestCase):
    def test_wrapped_dump_preserves_public_handles_and_password_geometry_only(self):
        raw = (b'warning\r\n<?xml version="1.0" encoding="UTF-8" standalone="yes" ?>'
               + SENSITIVE + b'UI hierchary dumped to: /dev/tty\r\n')
        root = evidence.parse_hierarchy(raw, ('marker',))
        self.assertFalse(evidence.safe_to_capture(root))
        self.assertEqual(root[0].get('bounds'), '[1,2][3,4]')
        self.assertEqual(root[0].get('password'), 'true')
        self.assertEqual(root[1].get('text'), 'Continue')
        saved = ET.tostring(root)
        for value in (b'marker', b'private', b'inner', b'tail', b'unknown', b'warning', b'/dev/tty'):
            self.assertNotIn(value, saved)

    def test_same_secret_outside_password_fails_even_when_xml_escaped(self):
        for leak in (b'<node text="mar&#107;er"/>', b'<node content-desc="a marker"/>',
                     b'<node hint="marker"/>', b'marker'):
            with self.subTest(leak=leak), self.assertRaises(ValueError) as error:
                evidence.parse_hierarchy(b'<hierarchy>' + PRIVATE + leak + b'</hierarchy>', ('marker',))
            self.assertNotIn('marker', str(error.exception))

    def test_rejects_ambiguous_incomplete_or_invalid_dumps(self):
        for raw in (b'', b'ERROR: null root', CLEAN[:-1], CLEAN + CLEAN, b'\xff' + CLEAN,
                    b'<hierarchy/>', b'<other><node/></other>', b'<!DOCTYPE hierarchy>' + CLEAN,
                    CLEAN + b'<hierarchy', b'<hierarchy><node Password="true" /></hierarchy>',
                    b'<hierarchy><node password="maybe" /></hierarchy>',
                    b'<hierarchy><node text="public"/><unexpected/></hierarchy>'):
            with self.subTest(raw=raw), self.assertRaises(ValueError):
                evidence.parse_hierarchy(raw)


class CommandTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.out = Path(temp.name, 'evidence')

    def invoke(self, args, responses, *, success=False):
        output = io.StringIO()
        commands = []
        replies = iter(responses)

        def adb(command, **kwargs):
            commands.append(command[3:])
            response = next(replies)
            if isinstance(response, Exception):
                raise response
            return subprocess.CompletedProcess(command, 0, response, b'')

        with patch.dict(os.environ, EXYZ_EVIDENCE_SENTINEL='marker'), \
                patch('subprocess.run', adb), redirect_stdout(output), redirect_stderr(output):
            code = evidence.main(['--adb', 'adb', '--serial', 'device', *args])
        self.assertEqual(code == 0, success, output.getvalue())
        self.assertNotIn('marker', output.getvalue())
        self.assertNotIn('private', output.getvalue())
        return commands

    def test_dump_outputs_only_sanitized_xml(self):
        commands = self.invoke(['dump', str(self.out)], [SENSITIVE], success=True)
        self.assertEqual(commands, [['exec-out', 'uiautomator', 'dump', '/dev/tty']])
        self.assertIn(b'Continue', self.out.read_bytes())
        self.assertNotIn(b'marker', self.out.read_bytes())

    def test_tap_uses_public_handle_but_cannot_match_private_descendant(self):
        commands = self.invoke(['tap', '--contains', '--', 'Cont'], [SENSITIVE, b''], success=True)
        self.assertEqual(commands[-1], ['shell', 'input', 'tap', '7', '12'])
        self.invoke(['tap', 'private-child'], [SENSITIVE])
        self.assertFalse(self.out.exists())

    def test_untrusted_diagnostics_never_reach_console_or_file(self):
        self.invoke(['probe'], [b'marker invalid XML'])
        self.invoke(['dump', str(self.out)], [b'private' + CLEAN + b'marker'])
        self.invoke(['dump', str(self.out)], [subprocess.CalledProcessError(1, ['marker'], stderr=b'private')])
        self.assertFalse(self.out.exists())

    def test_shot_fails_closed_before_capture_and_before_write(self):
        for replies in ([SENSITIVE], [CLEAN, PNG, SENSITIVE], [CLEAN, PNG, b'private'],
                        [CLEAN, b'private', CLEAN], [CLEAN, PNG, CLEAN.replace(b'Continue', b'marker')]):
            with self.subTest(count=len(replies)):
                self.invoke(['shot', str(self.out)], replies)
                self.assertFalse(self.out.exists())
        self.invoke(['shot', str(self.out)], [CLEAN, PNG, CLEAN], success=True)
        self.assertEqual(self.out.read_bytes(), PNG)

    def test_log_uses_exact_app_uid_pid_and_launch_time(self):
        args = ['log', '--since', START, '--', str(self.out)]
        self.invoke(args, [PACKAGE, b'42', b'sensitive marker', b'42'])
        self.invoke(args, [PACKAGE, b'42', b'line', b'43'])
        self.assertFalse(self.out.exists())
        commands = self.invoke(args, [PACKAGE, b'42', b'line', b'42'], success=True)
        logcat = next(cmd for cmd in commands if cmd[0] == 'logcat')
        self.assertIn('--uid=10123', logcat)
        self.assertIn('--pid=42', logcat)
        self.assertEqual(logcat[logcat.index('-T') + 1], START)
        self.assertEqual(self.out.read_bytes(), b'line')


if __name__ == '__main__':
    unittest.main()
