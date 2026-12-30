"""Capture Exyz Android evidence without staging raw UI dumps or screenshots."""

from __future__ import annotations

import argparse
import os
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path


PACKAGE = 'net.exyz.app'
SENTINEL_ENV = 'EXYZ_EVIDENCE_SENTINEL'
BOUNDS = re.compile(r'\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]')


class EvidenceError(ValueError):
    """Only fixed, public diagnostics may be passed to this exception."""


def require_no_secrets(raw: bytes, secrets: tuple[str, ...]) -> None:
    if any(secret and secret.encode('utf-8') in raw for secret in secrets):
        raise EvidenceError('Sensitive value outside a password field. Evidence blocked.')


def _redact(node: ET.Element) -> None:
    # Keep just enough state to find, focus and check a field without its label or value.
    attrs = {'password': 'true', 'text': '<redacted>' if node.get('text') else ''}
    if BOUNDS.fullmatch(node.get('bounds', '')):
        attrs['bounds'] = node.get('bounds')
    if node.get('class') in ('android.widget.EditText', 'android.view.View'):
        attrs['class'] = node.get('class')
    for key in ('focused', 'enabled'):
        if node.get(key) in ('true', 'false'):
            attrs[key] = node.get(key)
    node.clear()  # Descendants can expose the same value without the password flag.
    node.attrib.update(attrs)


def parse_hierarchy(raw: bytes, secrets: tuple[str, ...] = ()) -> ET.Element:
    # uiautomator may put status lines on either side of the document, even without a newline.
    try:
        document = raw.decode('utf-8')
        start, end = document.find('<'), document.rfind('>') + 1
        if (start < 0 or end <= start or '<!' in document or '<' in document[end:]
                or '>' in document[:start] or document.find('<?', start + 1) >= 0
                or (document.startswith('<?', start) and not document.startswith('<?xml ', start))):
            raise EvidenceError('Invalid UI hierarchy.')
        for secret in secrets:
            if secret and (secret in document[:start] or secret in document[end:]):
                raise EvidenceError('Sensitive value in UI dump wrapper. Evidence blocked.')
        root = ET.fromstring(document[start:end])
    except (ET.ParseError, UnicodeError, LookupError):
        raise EvidenceError('Unreadable UI hierarchy.') from None
    if root.tag != 'hierarchy' or not len(root):
        raise EvidenceError('Missing UI hierarchy or nodes.')
    for node in root.iter():
        if (node is not root and node.tag != 'node') or (node.tail or '').strip():
            raise EvidenceError('Unexpected UI hierarchy structure.')
        if any('{' in key or (key != 'password' and key.lower() == 'password') for key in node.keys()):
            raise EvidenceError('Unexpected UI attribute.')
        password = node.get('password', 'false').lower()
        if node is not root and password == 'true':
            _redact(node)
        elif password != 'false' or (node.text or '').strip():
            raise EvidenceError('Invalid UI node.')
        # Check decoded attributes too. XML character references can hide a literal sentinel.
        for secret in secrets:
            if secret and any(secret in name or secret in value for name, value in node.items()):
                raise EvidenceError('Sensitive value outside a password field. Evidence blocked.')
    return root


def safe_to_capture(root: ET.Element) -> bool:
    return root.tag == 'hierarchy' and len(root) > 0 and all(
        node.get('password', 'false').lower() == 'false' for node in root.iter()
    )


def _center(node: ET.Element):
    bounds = BOUNDS.fullmatch(node.get('bounds', ''))
    if bounds:
        left, top, right, bottom = map(int, bounds.groups())
        return (left + right) // 2, (top + bottom) // 2


def _describe(root: ET.Element) -> None:
    for node in root.iter('node'):
        text, desc = node.get('text', ''), node.get('content-desc', '')
        checkable = node.get('checkable') == 'true'
        if not (text or desc or checkable):
            continue
        flags = []
        if node.get('clickable') == 'true':
            flags.append('click')
        if checkable:
            flags.append('checked=' + node.get('checked', 'false'))
        if node.get('enabled') == 'false':
            flags.append('disabled')
        x, y = _center(node) or (-1, -1)
        cls = node.get('class', '').split('.')[-1]
        print(f"({x},{y}) [{cls}] {' '.join(flags)} text={text!r} desc={desc!r}")


def _locate(root: ET.Element, selector: str, contains: bool, first: bool):
    hit = None
    for node in root.iter('node'):
        if node.get('password') == 'true':
            continue
        labels = node.get('text', ''), node.get('content-desc', '')
        if not any((selector in label if contains else selector == label) for label in labels):
            continue
        center = _center(node)
        if center is not None:
            if first:
                return center
            if hit is not None:
                raise EvidenceError('Ambiguous selector. Use --first or a more specific label.')
            hit = center
    if hit is None:
        raise EvidenceError('No UI node matched.')
    return hit


def _logs(adb, since: str) -> bytes:
    if not re.fullmatch(r'[0-9]{10}\.[0-9]{1,9}', since):
        raise EvidenceError('Missing or invalid device launch time.')
    packages = adb('shell', 'pm', 'list', 'packages', '-U', '--user', '0', PACKAGE)
    uid = re.search(rb'(?m)^package:' + re.escape(PACKAGE.encode()) + rb' uid:([0-9]+)\r?$', packages)
    pid = adb('shell', 'pidof', PACKAGE).strip()
    if not uid or not re.fullmatch(rb'[1-9][0-9]*', pid):
        raise EvidenceError('Cannot identify the running Exyz process.')
    logs = adb('logcat', '-d', '-v', 'threadtime', '--uid=' + uid[1].decode(),
               '--pid=' + pid.decode(), '-T', since)
    if pid != adb('shell', 'pidof', PACKAGE).strip():
        raise EvidenceError('Exyz process changed during log capture.')
    return logs


def _capture(args) -> None:
    env = os.environ.copy()
    sentinel = env.pop(SENTINEL_ENV, '')
    secrets = (sentinel,) if sentinel else ()

    def adb(*command):
        result = subprocess.run([args.adb, '-s', args.serial, *command], env=env,
                                capture_output=True, check=True, timeout=30)
        return result.stdout

    def hierarchy():
        return parse_hierarchy(adb('exec-out', 'uiautomator', 'dump', '/dev/tty'), secrets)

    if args.action == 'probe':
        hierarchy()
        return
    if args.action == 'tap':
        x, y = _locate(hierarchy(), args.selector, args.contains, args.first)
        adb('shell', 'input', 'tap', str(x), str(y))
        print(f'tap ({x},{y})')
        return
    if args.action == 'log':
        data = _logs(adb, args.since)
    elif args.action == 'shot':
        if not safe_to_capture(hierarchy()):
            raise EvidenceError('Screenshot blocked before capture. Password field visible.')
        data = adb('exec-out', 'screencap', '-p')
        if not safe_to_capture(hierarchy()):
            raise EvidenceError('Screenshot discarded. Password field visible after capture.')
        if (len(data) < 1000 or not data.startswith(b'\x89PNG\r\n\x1a\n')
                or not data.endswith(b'\0\0\0\0IEND\xaeB`\x82')):
            raise EvidenceError('Invalid screenshot.')
    else:
        root = hierarchy()
        data = ET.tostring(root, encoding='utf-8', xml_declaration=True)
    require_no_secrets(data, secrets)
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_bytes(data)
    if args.action == 'dump':
        _describe(root)


class _Parser(argparse.ArgumentParser):
    def error(self, message):
        raise EvidenceError('Invalid evidence arguments. See --help.')


def main(argv=None) -> int:
    parser = _Parser(description=__doc__)
    parser.add_argument('--adb', default='adb')
    parser.add_argument('--serial', required=True)
    actions = parser.add_subparsers(dest='action', required=True)
    actions.add_parser('probe')
    tap = actions.add_parser('tap')
    tap.add_argument('selector')
    tap.add_argument('--contains', action='store_true')
    tap.add_argument('--first', action='store_true')
    for action in ('dump', 'shot', 'log'):
        command = actions.add_parser(action)
        command.add_argument('out', type=Path)
        if action == 'log':
            command.add_argument('--since', required=True, help='device epoch with fraction at launch')
    try:
        _capture(parser.parse_args(argv))
    except EvidenceError as exc:
        print(f'ERROR: {exc}', file=sys.stderr)
        return 1
    except (OSError, subprocess.SubprocessError, ValueError, RecursionError):
        # Errors may include raw device bytes, paths or selectors.
        print('ERROR: Evidence operation failed.', file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main())
