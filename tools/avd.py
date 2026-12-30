"""Manage one disposable offline Windows emulator per run ID. Requires Python 3.11+."""

import argparse
from contextlib import ExitStack, contextmanager
import ctypes
import json
import os
from pathlib import Path
import re
import secrets
import socket
import stat
import subprocess as sp
import sys
import tempfile
import time


IMAGE = 'system-images/android-35/default/x86_64/'
PORTS = range(5554, 5683, 2)
STATE = 'run.json'
# Only remove files produced by the headless, no-snapshot API 35 profile.
FILES = set('''config.ini emu-launch-params.txt emulator-user.ini hardware-qemu.ini
bootcompleted.ini quickbootChoice.ini read-snapshot.txt multiinstance.lock netsim.ini
qemu-version.txt version_num.cache initrd cache.img cache.img.qcow2 encryptionkey.img
encryptionkey.img.qcow2 userdata-qemu.img userdata-qemu.img.qcow2
snapshots/default_boot/ram.img data/misc/pstore/pstore.bin
modem_simulator/iccprofile_for_sim0.xml modem_simulator/iccprofile_for_sim_tel_alaska.xml
modem_simulator/iccprofile_for_carrierapitests.xml modem_simulator/modem_nvram.json
modem_simulator/etc/modem_simulator/files/numeric_operator.xml'''.split())
DIRECTORIES = set('''tmpAdbCmds snapshots snapshots/default_boot data data/misc data/misc/pstore
modem_simulator modem_simulator/etc modem_simulator/etc/modem_simulator
modem_simulator/etc/modem_simulator/files'''.split())


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def run_directory(run_id):
    require(re.fullmatch(r'[a-zA-Z0-9][a-zA-Z0-9_-]{0,47}', run_id), 'Invalid run ID')
    root = Path(tempfile.gettempdir()) / ('exyz-avd-' + run_id)
    for parent in root.parents:
        regular(parent, directory=True)
    return root


def regular(path, *, directory=False):
    info = path.lstat()
    linked = stat.S_ISLNK(info.st_mode) or getattr(info, 'st_file_attributes', 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT
    valid = stat.S_ISDIR(info.st_mode) if directory else stat.S_ISREG(info.st_mode) and info.st_nlink == 1
    require(valid and not linked, f'Unsafe AVD path: {path}')


@contextmanager
def lock(name):
    # Share the device reservation with tools/verification.ps1, including during SAF.
    from ctypes import wintypes
    kernel = ctypes.WinDLL('kernel32', use_last_error=True)
    kernel.CreateMutexW.argtypes = [ctypes.c_void_p, wintypes.BOOL, wintypes.LPCWSTR]
    kernel.CreateMutexW.restype = wintypes.HANDLE
    kernel.WaitForSingleObject.argtypes = [wintypes.HANDLE, wintypes.DWORD]
    kernel.ReleaseMutex.argtypes = kernel.CloseHandle.argtypes = [wintypes.HANDLE]
    handle = kernel.CreateMutexW(None, False, f'Exyz.{name}.1')
    if not handle:
        raise ctypes.WinError(ctypes.get_last_error())
    try:
        require(kernel.WaitForSingleObject(handle, 0) in (0, 0x80), f'Busy: {name}')
        try:
            yield
        finally:
            kernel.ReleaseMutex(handle)
    finally:
        kernel.CloseHandle(handle)


def adb(*args, timeout=25, ok=(0,), stdin=None):
    exe = Path(os.environ['ANDROID_HOME']) / 'platform-tools/adb.exe'
    result = sp.run([exe, *args], input=stdin, capture_output=True, timeout=timeout)
    operation = args[2] if args[0] in ('-t', '-s') else args[0]
    require(result.returncode in ok, f'adb {operation} failed ({result.returncode})')
    return result.stdout


def shell(state, command):
    return adb('-t', state['transport'], 'shell', command).decode(errors='replace').strip()


def devices():
    return adb('devices', '-l').decode(errors='replace').splitlines()


def available(port, listing):
    if any(line.split()[:1] == [f'emulator-{port}'] for line in listing):
        return False
    try:
        with ExitStack() as sockets:
            for number in (port, port + 1):
                sock = sockets.enter_context(socket.socket())
                if os.name == 'nt':
                    sock.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
                sock.bind(('127.0.0.1', number))
    except OSError:
        return False
    return True


def reserve_port(requested, locks):
    listing = devices()
    for port in PORTS if requested is None else [requested]:
        if not available(port, listing):
            continue
        with ExitStack() as candidate:
            try:
                candidate.enter_context(lock(f'device-emulator-{port}'))
            except RuntimeError:
                continue
            if available(port, devices()):
                locks.enter_context(candidate.pop_all())
                return port
    raise RuntimeError('No free emulator port pair')


def registration(state):
    path = Path(state['directory']) / (state['name'] + '.avd')
    return f'avd.ini.encoding=UTF-8\npath={path}\ntarget=android-35\n'


def configure(state):
    root = Path(state['directory'])
    name = state['name']
    folder = root / (name + '.avd')
    folder.mkdir()
    (folder / 'config.ini').write_text(f"""AvdId = {name}
avd.ini.displayname = {name}
image.sysdir.1 = {IMAGE}
abi.type = x86_64
hw.cpu.arch = x86_64
hw.cpu.ncore = 4
hw.ramSize = 3072
hw.lcd.width = 1080
hw.lcd.height = 2340
hw.lcd.density = 420
hw.keyboard = yes
hw.mainKeys = no
hw.gpu.enabled = yes
hw.gpu.mode = swiftshader_indirect
disk.dataPartition.size = 6442450944
tag.id = default
tag.display = Default
""", encoding='utf-8')
    (root / (name + '.ini')).write_text(registration(state), encoding='utf-8')


def save(state):
    root = Path(state['directory'])
    pending = root / 'run.tmp'
    file = pending.open('x', encoding='utf-8')
    try:
        with file:
            json.dump(state, file, indent=2)
        pending.replace(root / STATE)
    finally:
        pending.unlink(missing_ok=True)


def load(root, run_id, sdk, live=None):
    regular(root, directory=True)
    regular(root / STATE)
    state = json.loads((root / STATE).read_text(encoding='utf-8'))
    require(isinstance(state, dict) and state.get('runId') == run_id and state.get('directory') == str(root)
            and state.get('sdk') == str(sdk), 'AVD state does not match this run')
    if live is not None:
        # A failed atomic save can leave the previous, less complete record on disk.
        require(state.items() <= live.items(), 'AVD record changed during launch')
        state = live
    require(re.fullmatch(r'Exyz[0-9a-f]{24}', state.get('name', '')), 'Invalid AVD name')
    port = state.get('port')
    require(type(port) is int and port in PORTS and state.get('serial') == f'emulator-{port}', 'Invalid serial')
    for field in ('launchPid', 'qemuPid'):
        if field in state:
            require(type(state[field]) is int and 0 < state[field] < 2**32, 'Invalid PID')
    require('launchPid' in state, 'Missing launch PID')
    if 'transport' in state:
        require(re.fullmatch(r'[1-9][0-9]*', state['transport']), 'Invalid transport')
    name = state['name']
    folder = root / (name + '.avd')
    ini = root / (name + '.ini')
    if os.path.lexists(folder):
        regular(folder, directory=True)
    if os.path.lexists(folder) or os.path.lexists(ini):
        regular(ini)
        require(ini.read_text(encoding='utf-8') == registration(state), 'AVD registration changed')
    return state


def arguments(state):
    return ['-avd', state['name'], '-port', str(state['port']), '-no-window', '-no-audio',
            '-no-boot-anim', '-no-snapshot', '-no-metrics', '-gpu', 'swiftshader_indirect']


def inspect_host(state):
    # The Windows launcher stays alive while its direct QEMU child listens on both ports.
    pid = state['launchPid']
    child_filter = f" OR ProcessId={state['qemuPid']}" if 'qemuPid' in state else ''
    port = state['port']
    script = f"""
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.Encoding]::UTF8
$processes = @(Get-CimInstance Win32_Process -Filter 'ProcessId={pid} OR ParentProcessId={pid}{child_filter}' |
    Select-Object ProcessId, ParentProcessId, ExecutablePath, CommandLine,
        @{{n='Started';e={{$_.CreationDate.ToUniversalTime().ToString('o')}}}})
$listeners = @(Get-NetTCPConnection -State Listen | Where-Object {{ $_.LocalPort -in {port}, {port + 1} }} |
    Select-Object LocalPort, OwningProcess)
@{{processes=$processes; listeners=$listeners}} | ConvertTo-Json -Compress
"""
    output = sp.check_output(['pwsh', '-NoLogo', '-NoProfile', '-NonInteractive', '-Command', script],
                             stderr=sp.DEVNULL, timeout=20)
    return json.loads(output)


def verify_process(process, exe, state, started):
    command = process['CommandLine']
    suffix = ' ' + sp.list2cmdline(arguments(state))
    require(process['ExecutablePath'] and Path(process['ExecutablePath']) == exe
            and command in (str(exe) + suffix, f'"{exe}"' + suffix)
            and process['Started'] and (started is None or process['Started'] == started),
            'AVD process identity changed')


def verify_data_directory(state):
    folder = Path(state['directory']) / (state['name'] + '.avd')
    hardware = folder / 'hardware-qemu.ini'
    regular(folder, directory=True)
    regular(hardware)
    paths = re.findall(r'(?m)^disk\.dataPartition\.path\s*=\s*(.+)$', hardware.read_text(encoding='utf-8'))
    require(len(paths) == 1 and Path(paths[0]) == folder / 'userdata-qemu.img', 'Unexpected QEMU data directory')


def ownership(state, process=None):
    host = inspect_host(state)
    processes = {p['ProcessId']: p for p in host['processes']}
    listeners = host['listeners']
    if not processes and not listeners:
        require(process is None or process.poll() is not None, 'Launcher still alive')
        return False
    pid = state['launchPid']
    emulator = Path(state['sdk']) / 'emulator'
    require(pid in processes, 'Missing emulator launcher')
    verify_process(processes[pid], emulator / 'emulator.exe', state, state.get('launchStarted'))
    owners = {entry['OwningProcess'] for entry in listeners}
    require(len(owners) == 1 and {entry['LocalPort'] for entry in listeners} == {state['port'], state['port'] + 1},
            'AVD port ownership changed')
    child, = owners
    require(child in processes and processes[child]['ParentProcessId'] == pid
            and child == state.get('qemuPid', child), 'Unexpected QEMU process')
    verify_process(processes[child], emulator / 'qemu/windows-x86_64/qemu-system-x86_64-headless.exe',
                   state, state.get('qemuStarted'))
    verify_data_directory(state)
    if process is not None:
        require(process.pid == pid and process.poll() is None, 'Launcher handle no longer live')
        state.update(launchStarted=processes[pid]['Started'], qemuPid=child, qemuStarted=processes[child]['Started'])
    else:
        require(all(state.get(key) for key in ('launchStarted', 'qemuPid', 'qemuStarted')), 'Incomplete process record')
    return True


def transport(state):
    serial = state['serial']
    match = re.fullmatch(rf'{serial}\s+device\s+.*\btransport_id:([1-9][0-9]*)\s*',
                         next((line for line in devices() if line.split()[:1] == [serial]), ''))
    require(match and match[1] == state.get('transport', match[1]), 'Cannot pin emulator transport')
    return match[1]


def verify_device(state):
    pinned = transport(state)
    result = adb('-s', state['serial'], 'emu', 'avd', 'name', timeout=8).decode().splitlines()
    require(result[:1] == [state['name']], 'Unexpected AVD name')
    require(transport(state) == pinned, 'Emulator transport changed during ownership check')
    return pinned


def wait(label, probe, seconds):
    end = time.monotonic() + seconds
    while not probe():
        require(time.monotonic() < end, 'Timeout waiting for ' + label)
        time.sleep(.25)


def offline(state):
    # wifi_on also encodes the user's saved preference when airplane mode disables the radio.
    return (shell(state, 'settings get global airplane_mode_on') == '1' and
            shell(state, 'cmd wifi status | head -n1') == 'Wifi is disabled' and
            shell(state, 'dumpsys connectivity | grep "Active default network:" | head -n1') == 'Active default network: none')


def doctor(state):
    require(ownership(state), 'Emulator has exited')
    verify_device(state)
    require(shell(state, 'getprop sys.boot_completed') == '1', 'Incomplete boot')
    for prop, value in [('ro.kernel.qemu', '1'), ('ro.build.version.sdk', '35'), ('ro.product.cpu.abi', 'x86_64')]:
        require(shell(state, 'getprop ' + prop) == value, 'Unexpected ' + prop)
    locale = shell(state, 'getprop persist.sys.locale') or shell(state, 'getprop ro.product.locale')
    require(re.fullmatch(r'en(?:[-_][A-Za-z0-9]+)*', locale), 'English image required')
    require(re.search(r'(?m)^\s*Accounts:\s*0\s*$', shell(state, 'dumpsys account')), 'Expected signed-out AVD')
    require(shell(state, 'pm list users').count('UserInfo{') == 1, 'Multiple Android users')
    require(offline(state), 'Expected offline AVD')
    require('mKeyguardShowing=false' in shell(state, 'dumpsys activity activities'), 'Expected unlocked screen')
    return dict(api=35, abi='x86_64', locale=locale, signedIn=False, offline=True, unlocked=True)


def start(state):
    sdk = Path(state['sdk'])
    require((sdk / IMAGE / 'system.img').is_file(), 'Install system-images;android-35;default;x86_64')
    root = Path(state['directory'])
    root.mkdir()
    try:
        save(state)
        configure(state)
        process = sp.Popen([sdk / 'emulator/emulator.exe', *arguments(state)], stdin=sp.DEVNULL,
                           stdout=sp.DEVNULL, stderr=sp.DEVNULL, creationflags=sp.CREATE_NEW_PROCESS_GROUP,
                           env={**os.environ, 'ANDROID_AVD_HOME': str(root)})
    except OSError:
        remove(state)
        raise
    state['launchPid'] = process.pid
    return process


def boot(state, process):
    save(state)
    adb('-s', state['serial'], 'wait-for-device', timeout=150)
    require(ownership(state, process), 'Emulator exited during launch')
    save(state)
    state['transport'] = verify_device(state)
    save(state)
    wait('boot', lambda: shell(state, 'getprop sys.boot_completed') == '1', 180)
    for command in ('svc power stayon true', 'input keyevent KEYCODE_WAKEUP', 'wm dismiss-keyguard',
                    'wm user-rotation lock 0', 'settings put secure show_ime_with_hard_keyboard 0',
                    'svc wifi disable', 'cmd connectivity airplane-mode enable'):
        shell(state, command)
    wait('offline', lambda: offline(state), 20)
    wait('unlock', lambda: 'mKeyguardShowing=false' in shell(state, 'dumpsys activity activities'), 20)
    facts = doctor(state)
    require('package:net.exyz.app' not in shell(state, 'pm list packages -u net.exyz.app'), 'Unexpected Exyz install')
    return facts


def remove(state):
    root = Path(state['directory'])
    folder = root / (state['name'] + '.avd')
    files = {root / STATE, root / (state['name'] + '.ini')} | {folder / item for item in FILES}
    directories = {folder} | {folder / item for item in DIRECTORIES}
    checked = []
    pending = [root]
    while pending:
        parent = pending.pop()
        regular(parent, directory=True)
        for entry in parent.iterdir():
            require(entry in files or entry in directories, f'Unknown AVD entry: {entry}')
            checked.append(entry)
            if entry in directories:
                pending.append(entry)
            else:
                regular(entry)
    # Check the entire tree before unlinking anything. Never recurse through an unknown entry.
    for entry in reversed(checked):
        if entry.parent == root:
            continue
        if entry in directories:
            entry.rmdir()
        else:
            entry.unlink()
    # Keep the registration and state until every potentially busy disk image is gone.
    if folder in checked:
        folder.rmdir()
    (root / (state['name'] + '.ini')).unlink(missing_ok=True)
    (root / STATE).unlink(missing_ok=True)
    root.rmdir()


def terminate_offline(state):
    # Revalidate after opening both handles. PID reuse cannot redirect TerminateProcess.
    from ctypes import wintypes
    kernel = ctypes.WinDLL('kernel32', use_last_error=True)
    kernel.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
    kernel.OpenProcess.restype = wintypes.HANDLE
    kernel.CloseHandle.argtypes = [wintypes.HANDLE]
    kernel.TerminateProcess.argtypes = kernel.WaitForSingleObject.argtypes = [wintypes.HANDLE, wintypes.DWORD]
    with ExitStack() as stack:
        def handle(pid):
            value = kernel.OpenProcess(0x100001, False, pid)  # SYNCHRONIZE | PROCESS_TERMINATE
            if not value:
                raise ctypes.WinError(ctypes.get_last_error())
            stack.callback(kernel.CloseHandle, value)
            return value

        launcher = handle(state['launchPid'])
        qemu = handle(state['qemuPid'])
        require(ownership(state), 'Offline emulator identity changed')
        if not kernel.TerminateProcess(qemu, 1):
            raise ctypes.WinError(ctypes.get_last_error())
        if kernel.WaitForSingleObject(launcher, 10000) == 258 and not kernel.TerminateProcess(launcher, 1):
            raise ctypes.WinError(ctypes.get_last_error())


def cleanup(state, process=None):
    def device():
        return next((line.split() for line in devices() if line.split()[:1] == [state['serial']]), [])

    if process is not None and 'qemuPid' not in state:
        # A failed PID write can precede QEMU opening the ports by several seconds.
        wait('launcher exit or QEMU listeners', lambda: process.poll() is not None or
             len(inspect_host(state)['listeners']) >= 2, 20)
    if ownership(state, process):
        entry = device()
        if not entry or entry[1:2] == ['offline']:
            if entry and 'transport' in state:
                require('transport_id:' + state['transport'] in entry, 'Offline transport changed')
            terminate_offline(state)
        else:
            verify_device(state)
            adb('-s', state['serial'], 'emu', 'kill', timeout=10)

        def stopped():
            host = inspect_host(state)
            return not host['processes'] and not host['listeners'] and not device()

        wait('emulator shutdown', stopped, 40)
    else:
        require(not device(), 'Emulator serial still occupied')
    remove(state)


def control(action, run_id, port=None, journey=None):
    root = run_directory(run_id)
    require(port is None or port in PORTS, 'Choose an even port from 5554 through 5682')
    require(sys.platform == 'win32' and sys.version_info >= (3, 11), 'Requires Windows and Python 3.11+')
    require(os.environ.get('ANDROID_HOME'), 'Set ANDROID_HOME to the Android SDK directory')
    sdk = Path(os.environ['ANDROID_HOME']).resolve(strict=True)
    require(action in ('launch', 'doctor', 'cleanup'), 'Unknown AVD command')
    with lock('avd-' + run_id.lower()), ExitStack() as locks:
        if action != 'launch':
            state = load(root, run_id, sdk)
            locks.enter_context(lock('device-' + state['serial']))
            if action == 'doctor':
                return {**state, **doctor(state)}
            cleanup(state)
            return {**state, 'removed': True}
        require(not root.exists() and not root.is_symlink(), 'AVD run already exists')
        port = reserve_port(port, locks)
        state = dict(runId=run_id, directory=str(root), sdk=str(sdk), name='Exyz' + secrets.token_hex(12),
                     port=port, serial=f'emulator-{port}')
        process = start(state)
        try:
            facts = boot(state, process)
            if journey is not None:
                journey(state, facts)
        except BaseException:
            try:
                cleanup(load(root, run_id, sdk, live=state), process)
            except (OSError, sp.SubprocessError, RuntimeError, ValueError, TypeError, KeyError):
                print(f'Cleanup incomplete. Preserved {root}', file=sys.stderr)
            raise
        if journey is not None:
            cleanup(load(root, run_id, sdk))
        return {**state, **facts}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    actions = parser.add_subparsers(dest='action', required=True)
    for action in ('launch', 'doctor', 'cleanup'):
        command = actions.add_parser(action)
        command.add_argument('--run-id', required=True)
        if action == 'launch':
            command.add_argument('--port', type=int)
    try:
        result = control(**vars(parser.parse_args(argv)))
        print(json.dumps(result))
    except RuntimeError as exc:
        print(f'ERROR: {exc}', file=sys.stderr)
        return 1
    except (OSError, sp.SubprocessError, ValueError, TypeError, KeyError):
        print('ERROR: AVD operation failed. Check the SDK, run directory and process ownership.', file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main())
