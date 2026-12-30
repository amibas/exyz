"""Run with python tools/test_avd.py. No SDK, device or Windows APIs required."""

from contextlib import contextmanager, redirect_stderr, redirect_stdout
import io
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import avd


class AvdTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.temp = Path(temp.name).resolve()
        self.sdk = self.temp / 'SDK with spaces'
        image = self.sdk / avd.IMAGE / 'system.img'
        image.parent.mkdir(parents=True)
        image.touch()
        self.root = self.temp / 'exyz-avd-retro'
        self.running = False
        self.commands = []
        self.host = {'processes': [], 'listeners': []}
        self.name = None
        self.serial = None
        self.transport = '17'
        self.patch('tempfile.gettempdir', return_value=str(self.temp))
        self.patch('sys.platform', 'win32')
        self.held = set()
        self.patch('avd.lock', self.lock)
        self.patch('avd.inspect_host', side_effect=lambda state: self.host)
        self.patch('avd.adb', side_effect=self.adb)
        self.listing = b''
        sockets = self.patch('socket.socket')
        sockets.return_value.__enter__.return_value.bind.side_effect = self.bind
        self.patch('subprocess.CREATE_NEW_PROCESS_GROUP', 512, create=True)
        self.launcher = self.patch('subprocess.Popen', side_effect=self.launch)
        self.launcher.return_value.pid = 101
        self.launcher.return_value.poll.return_value = None
        environment = patch.dict(os.environ, ANDROID_HOME=str(self.sdk))
        environment.start()
        self.addCleanup(environment.stop)

    def patch(self, *args, **kwargs):
        change = patch(*args, **kwargs)
        self.addCleanup(change.stop)
        return change.start()

    def bind(self, address):
        if address == ('127.0.0.1', 5555):
            raise OSError('Occupied adb port')

    @contextmanager
    def lock(self, name):
        self.assertNotIn(name, self.held)
        self.held.add(name)
        try:
            yield
        finally:
            self.held.remove(name)

    def launch(self, args, **kwargs):
        self.assertEqual(kwargs['env']['ANDROID_AVD_HOME'], str(self.root))
        self.assertEqual(args[0], self.sdk / 'emulator/emulator.exe')
        self.name = args[2]
        folder = self.root / (self.name + '.avd')
        (folder / 'hardware-qemu.ini').write_text(f'disk.dataPartition.path = {folder / "userdata-qemu.img"}\n')
        port = int(args[4])
        self.serial = f'emulator-{port}'
        self.assertIn('device-' + self.serial, self.held)
        self.running = True
        self.host['listeners'] = [{'LocalPort': p, 'OwningProcess': 202} for p in (port, port + 1)]
        for pid, parent, exe in [(101, 1, args[0]), (202, 101, self.sdk / 'emulator/qemu/windows-x86_64/qemu-system-x86_64-headless.exe')]:
            self.host['processes'].append(dict(ProcessId=pid, ParentProcessId=parent, ExecutablePath=str(exe),
                                               CommandLine=f'"{exe}" ' + ' '.join(args[1:]), Started=str(pid)))
        return self.launcher.return_value

    def adb(self, *args, **kwargs):
        self.commands.append(args)
        if args == ('devices', '-l'):
            return f'{self.serial} device product:sdk transport_id:{self.transport}\n'.encode() if self.running else self.listing
        if args == ('-s', self.serial, 'wait-for-device'):
            return b''
        if args == ('-s', self.serial, 'emu', 'avd', 'name'):
            return f'{self.name}\r\nOK\r\n'.encode()
        if args == ('-s', self.serial, 'emu', 'kill'):
            self.assertIn('device-' + self.serial, self.held)
            self.running = False
            self.host = {'processes': [], 'listeners': []}
            return b'OK'
        self.assertEqual(args[:3], ('-t', self.transport, 'shell'))
        replies = {
            'getprop sys.boot_completed': b'1', 'getprop ro.kernel.qemu': b'1',
            'getprop ro.build.version.sdk': b'35', 'getprop ro.product.cpu.abi': b'x86_64',
            'getprop persist.sys.locale': b'en-US', 'dumpsys account': b'Accounts: 0',
            'pm list users': b'UserInfo{0:Owner}', 'settings get global airplane_mode_on': b'1',
            'cmd wifi status | head -n1': b'Wifi is disabled',
            'dumpsys connectivity | grep "Active default network:" | head -n1': b'Active default network: none',
            'dumpsys activity activities': b'mKeyguardShowing=false',
        }
        return replies.get(args[3], b'')

    def invoke(self, action, *args, success=True):
        output, errors = io.StringIO(), io.StringIO()
        with redirect_stdout(output), redirect_stderr(errors):
            result = avd.main([action, '--run-id', 'retro', *args])
        self.assertEqual(result == 0, success, errors.getvalue())
        if success:
            return json.loads(output.getvalue())
        self.assertEqual(output.getvalue(), '')
        return errors.getvalue()

    def test_cli_launch_doctor_and_cleanup(self):
        state = self.invoke('launch')
        self.assertFalse(self.held)
        self.assertEqual(state['serial'], 'emulator-5556')
        self.assertEqual(state['launchPid'], 101)
        self.assertEqual(state['qemuPid'], 202)
        self.assertEqual(state['directory'], str(self.root))
        self.assertIn(('-t', '17', 'shell', 'cmd connectivity airplane-mode enable'), self.commands)
        self.assertIn(('-t', '17', 'shell', 'svc wifi disable'), self.commands)
        self.invoke('launch', success=False)
        self.launcher.assert_called_once()
        self.commands.clear()
        self.assertEqual(self.invoke('doctor'), state)
        for args in self.commands:
            if args[-1].startswith(('cmd ', 'svc ', 'settings put', 'wm ')):
                self.assertEqual(args[-1], 'cmd wifi status | head -n1')
        self.assertTrue(self.invoke('cleanup')['removed'])
        self.assertIn(('-s', self.serial, 'emu', 'kill'), self.commands)
        self.assertFalse(self.root.exists())

    def test_airplane_mode_alone_does_not_prove_offline(self):
        for radio, network in [('Wifi is enabled', 'none'), ('Wifi is disabled', '101')]:
            with self.subTest(radio=radio, network=network), patch('avd.shell', side_effect=[
                    '1', radio, 'Active default network: ' + network]):
                self.assertFalse(avd.offline({}))

    def test_invalid_ids_ports_and_platform_never_launch(self):
        for run_id in ('../outside', 'a/b', r'a\b', 'C:other', 'name.', 'a\n', 'x' * 49):
            with self.subTest(run_id=run_id), self.assertRaisesRegex(RuntimeError, 'run ID'):
                avd.control('launch', run_id)
        for port in ('5553', '5554', '5555', '5684'):
            with self.subTest(port=port):
                self.invoke('launch', '--port', port, success=False)
        with patch('sys.platform', 'linux'):
            self.assertIn('Windows', self.invoke('launch', success=False))
        self.launcher.assert_not_called()
        self.assertFalse(self.root.exists())

    def test_skip_offline_serial_even_if_both_ports_are_available(self):
        self.listing = b'emulator-5556 offline transport_id:1\n'
        self.invoke('launch', '--port', '5556', success=False)
        self.launcher.assert_not_called()
        self.assertEqual(self.invoke('launch')['serial'], 'emulator-5558')

    def test_reject_changed_ownership_without_killing(self):
        self.invoke('launch', '--port', '5582')
        launcher, qemu = self.host['processes']
        for process, field, value in [(launcher, 'Started', 'reused'), (qemu, 'Started', 'reused'),
                                      (qemu, 'ExecutablePath', 'other.exe'), (qemu, 'ParentProcessId', 400),
                                      (launcher, 'CommandLine', 'different'), (qemu, 'CommandLine', 'different'),
                                      (self.host['listeners'][1], 'OwningProcess', 303)]:
            with self.subTest(field=field), patch.dict(process, {field: value}):
                self.invoke('cleanup', success=False)
        self.name = 'another-avd'
        self.invoke('cleanup', success=False)
        self.name = json.loads((self.root / avd.STATE).read_text())['name']
        self.transport = '19'
        self.invoke('cleanup', success=False)
        self.assertTrue(self.running)
        self.assertTrue(self.root.exists())
        self.assertNotIn(('-s', self.serial, 'emu', 'kill'), self.commands)

    def test_reject_tampered_state_and_registration(self):
        state = self.invoke('launch')
        record = self.root / avd.STATE
        raw = record.read_bytes()
        for field, value in [('directory', str(self.temp)), ('name', '../outside'), ('port', 5582),
                             ('runId', 'other'), ('launchPid', '101 OR TRUE'), ('qemuPid', 301)]:
            with self.subTest(field=field):
                record.write_text(json.dumps({**json.loads(raw), field: value}))
                self.invoke('cleanup', success=False)
        record.write_bytes(raw)
        hardware = self.root / (state['name'] + '.avd') / 'hardware-qemu.ini'
        original = hardware.read_bytes()
        hardware.write_text('disk.dataPartition.path = outside/userdata-qemu.img')
        self.invoke('cleanup', success=False)
        hardware.write_bytes(original)
        (self.root / (state['name'] + '.ini')).write_text('path=outside')
        self.invoke('cleanup', success=False)
        self.assertTrue(self.running)
        self.assertTrue(record.exists())

    def test_unknown_paths_are_preserved_and_cleanup_can_retry(self):
        state = self.invoke('launch')
        folder = self.root / (state['name'] + '.avd')
        keep = folder / 'tmpAdbCmds' / 'user.txt'
        keep.parent.mkdir()
        keep.write_text('keep')
        self.assertIn('Unknown AVD entry', self.invoke('cleanup', success=False))
        self.assertEqual(keep.read_text(), 'keep')
        self.assertTrue((folder / 'config.ini').exists())
        keep.unlink()
        self.invoke('cleanup')
        self.assertFalse(self.root.exists())

    def test_refuse_hard_link_even_in_known_file_slot(self):
        state = self.invoke('launch')
        keep = self.temp / 'keep'
        keep.write_text('keep')
        linked = self.root / (state['name'] + '.avd') / 'cache.img'
        os.link(keep, linked)
        self.invoke('cleanup', success=False)
        self.assertEqual(keep.read_text(), 'keep')
        self.assertTrue(linked.exists())

    def test_refuse_linked_run_root(self):
        self.invoke('launch')
        outside = self.temp / 'outside'
        self.root.rename(outside)
        try:
            self.root.symlink_to(outside, target_is_directory=True)
        except OSError as exc:
            self.skipTest(str(exc))
        self.invoke('cleanup', success=False)
        self.assertTrue(self.running)
        self.assertTrue(self.root.is_symlink())
        self.assertTrue((outside / avd.STATE).is_file())

    def test_discovery_failure_still_shuts_down_owned_device(self):
        original = self.adb

        def fail(*args, **kwargs):
            if args[-1] == 'wait-for-device':
                raise RuntimeError('Device discovery failed')
            return original(*args, **kwargs)

        with patch('avd.adb', side_effect=fail):
            self.assertIn('Device discovery failed', self.invoke('launch', success=False))
        self.assertFalse(self.running)
        self.assertFalse(self.root.exists())

    def test_offline_timeout_only_terminates_verified_process_handles(self):
        def offline(*args, **kwargs):
            if args[-1] == 'wait-for-device':
                raise RuntimeError('Permanently offline')
            if self.running and args[0] == 'devices':
                return f'{self.serial} offline transport_id:17'.encode()
            return self.adb(*args, **kwargs)

        def stop(qemu, status):
            self.assertEqual(qemu, 1202)
            self.running = False
            self.host = {'processes': [], 'listeners': []}
            return 1

        with patch('avd.adb', side_effect=offline), patch('ctypes.WinDLL', create=True) as library:
            kernel = library.return_value
            kernel.OpenProcess.side_effect = lambda access, inherit, pid: 1000 + pid
            kernel.TerminateProcess.side_effect = stop
            kernel.WaitForSingleObject.return_value = 0
            self.assertIn('Permanently offline', self.invoke('launch', success=False))
            self.assertFalse(self.root.exists())
            self.assertFalse(self.running)

    def test_offline_identity_change_prevents_forced_cleanup(self):
        self.invoke('launch')
        original = self.host
        changed = dict(original, listeners=[{'LocalPort': 5556, 'OwningProcess': 303}])
        with patch('avd.adb', return_value=b''), patch('ctypes.WinDLL', create=True) as library, \
                patch('avd.inspect_host', side_effect=[original, changed]):
            self.assertIn('port ownership', self.invoke('cleanup', success=False))
            library.return_value.TerminateProcess.assert_not_called()
        self.assertTrue(self.running)
        self.assertTrue(self.root.exists())

    def test_pid_record_write_failure_uses_live_process_and_cleans_temp(self):
        replace = Path.replace

        def busy(path, destination):
            if self.running:
                raise PermissionError('Busy PID record')
            return replace(path, destination)

        with patch.object(Path, 'replace', busy), self.assertRaisesRegex(PermissionError, 'Busy PID record'):
            avd.control('launch', 'retro')
        self.assertFalse(self.running)
        self.assertFalse(self.root.exists())

    def test_first_process_inspection_failure_preserves_original_error(self):
        def inspect(state):
            if not hasattr(inspect, 'failed'):
                inspect.failed = True
                raise RuntimeError('CIM failed')
            return self.host

        with patch('avd.inspect_host', side_effect=inspect):
            self.assertIn('CIM failed', self.invoke('launch', success=False))
        self.assertFalse(self.running)
        self.assertFalse(self.root.exists())

    def test_cleanup_retries_partial_deletion_after_disk_is_released(self):
        state = self.invoke('launch')
        disk = self.root / (state['name'] + '.avd') / 'userdata-qemu.img'
        disk.touch()
        unlink = Path.unlink

        def busy(path, *args, **kwargs):
            if path == disk:
                raise PermissionError('Locked disk')
            return unlink(path, *args, **kwargs)

        with patch.object(Path, 'unlink', busy):
            self.invoke('cleanup', success=False)
        self.assertTrue(disk.exists())
        self.assertTrue((self.root / (state['name'] + '.ini')).is_file())
        self.invoke('cleanup')
        self.assertFalse(self.root.exists())

    def test_contended_candidate_lock_released_before_next_launch(self):
        def journey(state, facts):
            self.assertEqual(state['port'], 5558)
            self.assertNotIn('device-emulator-5556', self.held)
            self.assertIn('device-emulator-5558', self.held)

        with patch('avd.available', side_effect=[False, True, False, True, True]):
            avd.control('launch', 'retro', journey=journey)

    def test_journey_failure_still_shuts_down_owned_device(self):
        def fail(state, facts):
            self.assertIn('device-emulator-5582', self.held)
            self.assertTrue(facts['offline'])
            raise RuntimeError('Journey failed')

        with self.assertRaisesRegex(RuntimeError, 'Journey failed'):
            avd.control('launch', 'retro', 5582, journey=fail)
        self.assertFalse(self.held)
        self.assertFalse(self.running)
        self.assertFalse(self.root.exists())


if __name__ == '__main__':
    unittest.main()
