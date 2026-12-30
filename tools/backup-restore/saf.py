"""Run through saf.ps1 against an already built debug APK. Never attach to an existing AVD."""
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import socket
import sqlite3
import subprocess as sp
import sys
import tempfile
import time
import xml.etree.ElementTree as ET

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from android_evidence import parse_hierarchy, require_no_secrets, safe_to_capture

if sys.version_info < (3, 11):
    raise SystemExit('Python 3.11+ required')
apk, serial, folder = sys.argv[1:]
if not re.fullmatch(r'emulator-\d{4}', serial):
    raise SystemExit('Expected a disposable emulator serial')
target = ['-s', serial]
out = Path(folder)
sdk = Path(os.environ['ANDROID_HOME'])
adb = str(sdk / 'platform-tools/adb.exe')
port = int(serial.removeprefix('emulator-'))
app = 'net.exyz.app'
activity = app + '/.MainActivity'
name = 'ExyzBackup' + secrets.token_hex(4)
secret = secrets.token_hex(10)
marker = 'LocalFolder' + secrets.token_hex(4)
sensitive = (secret,)
apply = 'Also apply settings from backup'
preview = 'Restore backup'
latest = None
summary = {'serial': serial, 'avd': name, 'apk': apk, 'status': 'incomplete'}


def require(ok, msg):
    if not ok:
        raise RuntimeError(msg)


def stage(label, **facts):
    summary[label] = facts
    data = json.dumps(summary, indent=2).encode()
    require_no_secrets(data, sensitive)
    (out / 'summary.json').write_bytes(data)
    print(label, facts)


def wait(label, probe, seconds=20):
    end = time.monotonic() + seconds
    while True:
        result = probe()
        if isinstance(result, ET.Element) or result:
            return result
        if time.monotonic() >= end:
            raise RuntimeError('Timeout waiting for ' + label)
        time.sleep(.25)


def cmd(*args, ok=(0,), stdin=None, timeout=25):
    selector = ['-s', serial] if args[0] == 'emu' else target
    p = sp.run([adb, *selector, *args], input=stdin, capture_output=True, timeout=timeout)
    require(p.returncode in ok, f'adb {args[0]} failed ({p.returncode})')
    return p.stdout


def shell(command, **kwargs):
    return cmd('shell', command, **kwargs).decode(errors='replace').strip()


def owns_device():
    return cmd('emu', 'avd', 'name', ok=(0, 1), timeout=8).decode().splitlines()[:1] == [name]


def boot(avd_home):
    devices = sp.check_output([adb, 'devices'], timeout=20).decode()
    require(not re.search(rf'(?m)^{serial}\s', devices), 'Serial occupied')
    for p in (port, port + 1):
        with socket.socket() as sock:
            sock.bind(('127.0.0.1', p))
    # Use the same English phone profile on every run, without reading an existing AVD.
    image = 'system-images/android-35/default/x86_64/'
    require((sdk / image / 'system.img').is_file(), 'Install system-images;android-35;default;x86_64')
    path = avd_home / (name + '.avd')
    path.mkdir()
    (path / 'config.ini').write_text(f"""AvdId = {name}
avd.ini.displayname = {name}
image.sysdir.1 = {image}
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
    (avd_home / (name + '.ini')).write_text(f'avd.ini.encoding=UTF-8\npath={path}\ntarget=android-35\n', encoding='utf-8')
    return sp.Popen([sdk / 'emulator/emulator.exe', '-avd', name, '-port', str(port),
                     '-no-window', '-no-audio', '-no-boot-anim', '-no-snapshot', '-gpu', 'swiftshader_indirect'],
                    stdout=sp.DEVNULL, stderr=sp.DEVNULL, env={**os.environ, 'ANDROID_AVD_HOME': str(avd_home)})


def setup():
    cmd('wait-for-device', timeout=150)
    devices = sp.check_output([adb, 'devices', '-l'], timeout=15).decode()
    transport = re.search(rf'(?m)^{serial}\s+device\b.*transport_id:(\d+)', devices)
    require(transport, 'Cannot pin emulator transport')
    target[:] = ['-t', transport[1]]
    require(owns_device(), 'Unexpected AVD name')
    current = sp.check_output([adb, 'devices', '-l'], timeout=15).decode()
    require(re.search(rf'(?m)^{serial}\s+device\b.*transport_id:{transport[1]}\b', current),
            'Emulator transport changed during ownership check')
    wait('boot', lambda: shell('getprop sys.boot_completed') == '1', 180)
    for prop, value in [('ro.kernel.qemu', '1'), ('ro.build.version.sdk', '35'), ('ro.product.cpu.abi', 'x86_64')]:
        require(shell('getprop ' + prop) == value, 'Unexpected ' + prop)
    locale = shell('getprop persist.sys.locale') or shell('getprop ro.product.locale')
    require(locale.startswith('en'), 'English image required')
    require(re.search(r'(?m)^\s*Accounts:\s*0\s*$', shell('dumpsys account')), 'Expected signed-out AVD')
    require(shell('pm list users').count('UserInfo{') == 1, 'Multiple Android users')
    require('package:' + app not in shell('pm list packages -u ' + app), 'Unexpected Exyz install')
    shell('wm dismiss-keyguard')
    shell('wm user-rotation lock 0')
    shell('settings put secure show_ime_with_hard_keyboard 0')
    # Only the fresh disposable image goes offline. The local journey needs no live browsing.
    shell('cmd connectivity airplane-mode enable')
    shell('svc wifi disable')
    wait('offline', lambda: shell('settings get global airplane_mode_on') == '1' and shell('settings get global wifi_on') == '0')
    require(b'Success' in cmd('install', '--no-incremental', apk, timeout=100), 'Install failed')
    log_start = shell('date +%s.000')
    require(re.fullmatch(r'\d+\.000', log_start), 'Missing device log timestamp')
    shell('am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n ' + activity)
    wait('resumed MainActivity', task)
    package = shell('dumpsys package ' + app)
    with open(apk, 'rb') as f:
        digest = hashlib.file_digest(f, 'sha256').hexdigest()
    stage('doctor', api=35, abi='x86_64', locale=locale, signedIn=False, offline=True,
          pid=pid(), task=task(), apkSha256=digest, logStart=log_start,
          version=[s.strip() for s in package.splitlines() if 'versionName=' in s or 'versionCode=' in s])


def task():
    top = shell('dumpsys activity activities | grep topResumedActivity', ok=(0, 1))
    match = re.search(re.escape(activity) + r'\s+t(\d+)\b', top)
    return match and match[1]


def pid():
    value = shell('pidof ' + app + ' || echo absent')
    require(value == 'absent' or value.isdigit(), 'Unknown app PID state')
    return '' if value == 'absent' else value


def ui():
    global latest
    raw = cmd('exec-out', 'uiautomator', 'dump', '/dev/tty', ok=(0, 1))
    if b'<hierarchy' not in raw or b'</hierarchy>' not in raw:
        return None
    doc = parse_hierarchy(raw, sensitive)
    # Sanitized password fields may no longer have a package attribute.
    packages = {n.get('package') for n in doc.iter('node') if n.get('password') != 'true'}
    if packages == {app}:
        latest = doc
    return doc


def bounds(n):
    return tuple(map(int, re.findall(r'-?\d+', n.get('bounds'))))


def area(n):
    x, y, r, b = bounds(n)
    return max(r-x, 0) * max(b-y, 0)


def label(n):
    return n.get('text') or n.get('content-desc') or ''


def matches(doc, text):
    return [n for n in doc.iter('node') if label(n).casefold() == text.casefold() and area(n)]


def one(doc, text):
    nodes = matches(doc, text)
    require(len(nodes) == 1, f'Expected one {text} control, got {len(nodes)}')
    return nodes[0]


def tap(n):
    x, y, r, b = bounds(n)
    require(area(n) and n.get('enabled') == 'true', 'Control unavailable')
    shell(f'input tap {(x+r)//2} {(y+b)//2}')


def screen(*texts, rotation=None):
    def probe():
        d = ui()
        if d is None or (rotation is not None and d.get('rotation') != str(rotation)):
            return None
        return d if any(matches(d, t) for t in texts) else None
    return wait(' / '.join(texts), probe)


def click(text):
    tap(one(screen(text), text))


def save(d, key):
    packages = {n.get('package') for n in d.iter('node') if n.get('password') != 'true'}
    require(packages == {app} or (len(packages) == 1 and (next(iter(packages)) or '').endswith('.documentsui')),
            'Unexpected capture')
    ET.ElementTree(d).write(out / (key + '.xml'), encoding='utf-8')
    if not safe_to_capture(d) or matches(d, 'Unlock backup') or matches(d, 'Choose location'):
        print(key, '(sanitized XML only)')
        return
    def still_safe():
        current = ui()
        return (current is not None and safe_to_capture(current) and
                {n.get('package') for n in current.iter('node')} == packages)
    require(still_safe(), 'Screen unavailable before capture')
    png = cmd('exec-out', 'screencap', '-p')
    require(still_safe(), 'Screen changed during capture')
    require(png.startswith(b'\x89PNG\r\n\x1a\n') and len(png) > 1000, 'Invalid screenshot')
    require_no_secrets(png, sensitive)
    (out / (key + '.png')).write_bytes(png)
    print(key)


def scroll(d, upwards=False):
    panes = [n for n in d.iter('node') if n.get('scrollable') == 'true' and area(n)]
    require(panes, 'Expected scrollable panel')
    x, y, r, b = bounds(max(panes, key=area))
    a, z = y + (b-y)*3//4, y + (b-y)//4
    if upwards:
        a, z = z, a
    shell(f'input swipe {(x+r)//2} {a} {(x+r)//2} {z} 420')


def reveal(d, text, upwards=False):
    for _ in range(8):
        if matches(d, text):
            return d
        scroll(d, upwards)
        d = wait('scroll', ui)
    raise RuntimeError('Missing ' + text)


def enter(d, index, value):
    fields = [n for n in d.iter('node') if n.get('class') == 'android.widget.EditText' and area(n)]
    require(index < len(fields) and (value != secret or fields[index].get('password') == 'true'), 'Missing secure input')
    tap(fields[index])
    def focused():
        doc = ui()
        if doc is None:
            return False
        now = [n for n in doc.iter('node') if n.get('class') == 'android.widget.EditText' and area(n)]
        return index < len(now) and now[index].get('focused') == 'true' and (value != secret or now[index].get('password') == 'true')
    wait('field focus', focused)
    # Alphanumeric synthetic data only. Keep secrets out of host command lines and evidence.
    cmd('shell', 'sh', stdin=f'input text {value}\n'.encode())


def selected(d, text):
    node = one(d, text)
    for parent in [node, *reversed([p for p in d.iter() if p != node and node in p.iter()])]:
        if parent.get('clickable') == 'true' or parent.get('checkable') == 'true':
            return parent.get('selected') == 'true' or parent.get('checked') == 'true'
    raise RuntimeError('Missing selection semantics for ' + text)


def room(expected):
    with tempfile.TemporaryDirectory(dir=out) as tmp:
        db = Path(tmp) / 'exyz.db'
        for suffix in ('', '-wal', '-shm'):
            path = 'databases/exyz.db' + suffix
            if not suffix or shell(f'run-as {app} ls {path}', ok=(0, 1)) == path:
                data = cmd('exec-out', 'run-as', app, 'cat', path)
                require_no_secrets(data, sensitive)
                Path(str(db) + suffix).write_bytes(data)
        conn = sqlite3.connect(db.as_uri() + '?mode=ro', uri=True)
        try:
            rows = conn.execute('SELECT site, name FROM bookmark_folders').fetchall()
        finally:
            conn.close()
    require(len(rows) == expected and all(site.lower() == 'e621' and value == marker for site, value in rows), 'Unexpected Room folders')
    return len(rows)


def settings():
    d = screen('Open menu', 'Back', 'Import backup', 'General')
    if not matches(d, 'Import backup') and not matches(d, 'General'):
        tap(one(d, 'Open menu'))
        tap(one(reveal(screen('Bookmarks'), 'Settings'), 'Settings'))
        d = screen('General')
    if not matches(d, 'Import backup') and not matches(d, 'Export backup') and not matches(d, 'Back'):
        tap(one(d, 'General'))
        d = screen('Back', 'Export backup')
    return reveal(d, 'Import backup')


def export():
    d = settings()
    save(d, '01-settings')
    tap(one(d, 'Export backup'))
    d = screen('Choose location')
    save(d, '02-export')
    enter(d, 0, secret)
    enter(screen('Choose location'), 1, secret)
    click('Choose location')
    d = screen('Save')
    require(any(n.get('package', '').endswith('.documentsui') for n in d.iter('node')), 'Expected Android document picker')
    save(d, '02-save-document')
    tap(one(d, 'Save'))
    screen('Import backup', 'Backup exported')
    def document():
        files = shell('ls /sdcard/Download').splitlines()
        return next((f for f in files if re.fullmatch(r'exyz-backup-\d{4}-\d\d-\d\d\.json', f)), None)
    file = wait('exported document', document)
    data = cmd('exec-out', 'cat', '/sdcard/Download/' + file)
    require_no_secrets(data, sensitive)
    obj = json.loads(data)
    require(obj.get('encrypted') is True and obj.get('schemaVersion') == 1 and obj.get('ciphertext') and
            'payload' not in obj, 'Not an encrypted v1 document')
    stage('export', encrypted=True, schema=1, document=file, sha256=hashlib.sha256(data).hexdigest(), folders=room(0))
    return file


def unlock(file, key, folders):
    click('Import backup')
    d = screen(file, file[:-5], 'Recent', 'Downloads')
    if not (matches(d, file) or matches(d, file[:-5])):
        if not matches(d, 'Downloads'):
            click('Show roots')
        click('Downloads')
        d = screen(file, file[:-5])
    file_node, = matches(d, file) or matches(d, file[:-5])
    require(file_node.get('package').endswith('.documentsui'), 'Expected SAF selection')
    save(d, key + '-picker')
    tap(file_node)
    d = screen('Unlock backup')
    save(d, key + '-locked')
    require(not matches(d, preview), 'Preview visible before unlocking')
    require(any(n.get('password') == 'true' for n in d.iter('node')), 'Missing password field')
    button = one(d, 'Unlock')
    require(any(p.get('enabled') == 'false' and button in p.iter() for p in d.iter('node')), 'Unlock enabled before typing')
    enter(d, 0, secret)
    click('Unlock')
    d = reveal(screen(preview), 'Merge')
    require(selected(d, 'Merge'), 'Merge is not the new preview default')
    check_impact(d, key + '-merge', f'Bookmark Folders: no changes ({folders})')
    d = reveal(d, 'Replace')
    tap(one(d, 'Replace'))
    d = reveal(screen(preview), apply)
    require(selected(d, 'Replace') and selected(d, apply), 'Expected Replace and Apply Settings')
    tap(one(d, apply))
    d = screen(preview)
    require(selected(d, 'Replace') and not selected(d, apply), 'Expected settings opt-out')
    return d


def check_impact(d, key, expected):
    d = reveal(d, expected)
    lines = [label(n) for n in d.iter('node') if label(n) and area(n)]
    require(not any(marker in line for line in lines), 'Preview exposed individual data')
    save(d, key)
    require('e621' in lines, 'Missing e621 section')
    for line in lines[lines.index('e621') + 1:]:
        if line in ('Blep', 'Floofgens'):
            break
        if line.startswith('Bookmark Folders:'):
            require(line == expected, 'Expected e621 ' + expected)
            return
    raise RuntimeError('No e621 Bookmark Folder impact shown')


def check_logs(process):
    logs = cmd('logcat', '-d', '-T', summary['doctor']['logStart'], '--pid=' + process)
    require_no_secrets(logs, (secret, marker))


def restart(old, tid):
    shell('input keyevent KEYCODE_HOME')
    def stopped():
        records = shell('dumpsys activity -a activities')
        for block in re.split(r'\* Hist\s*#\d+:', records)[1:]:
            if f'{activity} t{tid}' in block.splitlines()[0] and re.search(r'(?i)state=STOPPED\b', block):
                return [line.strip() for line in block.splitlines() if re.search(r'(?i)state=STOPPED|havestate=', line)]
    evidence = wait('stopped retained activity', stopped)
    require(pid() == old and not task(), 'Process or foreground changed before kill')
    stage('background', pid=old, task=tid, state=evidence)
    shell('am kill --user 0 ' + app)
    wait('process death', lambda: not pid())
    recents = shell('dumpsys activity recents')
    require(re.search(rf'#{tid}\b', recents) and activity in recents, 'Task not retained')
    check_logs(old)
    stage('dead', pidAbsent=True, task=tid, logsChecked=True)
    shell('input keyevent KEYCODE_APP_SWITCH')
    def cards():
        d = ui()
        if d is not None:
            return [n for n in d.iter('node') if re.search(r'\bExyz\b', label(n)) and area(n)]
    card = max(wait('Exyz Recents card', cards), key=area)
    require(not pid(), 'App restarted before selecting Recents')
    tap(card)
    wait('same task resumed', lambda: task() == tid)
    new = wait('new process', pid)
    require(new != old, 'PID did not change')
    d = screen('Import backup', 'General', 'Open menu', 'Back', preview, 'Unlock backup', 'Backup restored')
    save(d, '06-resumed')
    require(not any(matches(d, t) for t in (preview, 'Unlock backup', 'Backup restored', 'Restore', 'Replace')), 'Unexpected automatic restore state')
    stage('resumed', oldPid=old, pid=new, task=tid, folders=room(0))
    return new


def run():
    setup()
    click('I am at least 18 years old.')
    click('I have read and agree to the e621 terms.')
    click('Agree and continue')
    file = export()
    save(unlock(file, '03-before', 0), '03-before-replace')
    old, tid = pid(), task()
    require(old and tid, 'No live preview task')
    for rotation in (1, 0):
        shell(f'wm user-rotation lock {rotation}')
        d = screen(preview, rotation=rotation)
        require(pid() == old and task() == tid, 'Process or task changed on rotation')
        save(d, f'04-rotation-{rotation}')
    d = reveal(d, apply)
    require(selected(d, 'Replace') and not selected(d, apply), 'Mode or settings lost on rotation')
    stage('rotation', pid=old, task=tid, mode='Replace', applySettings=False)
    check_impact(d, '05-before', 'Bookmark Folders: no changes (0)')
    new = restart(old, tid)
    d = screen('Import backup', 'Back', 'Open menu')
    if not matches(d, 'Open menu'):
        shell('input keyevent KEYCODE_BACK')
    click('Open menu')
    click('Bookmarks')
    click('+ New folder')
    enter(screen('Create Bookmark Folder'), 0, marker)
    click('Create')
    d = screen(marker)
    save(d, '07-local-edit')
    stage('edit', folders=room(1))
    d = settings()
    save(d, '08-reselect')
    data = cmd('exec-out', 'cat', '/sdcard/Download/' + file)
    require(hashlib.sha256(data).hexdigest() == summary['export']['sha256'], 'Document changed')
    d = unlock(file, '09-after', 1)
    check_impact(d, '10-after', 'Bookmark Folders: clear 1 local (backup is empty)')
    require(task() == tid and pid() == new, 'Unexpected task or process change during second unlock')
    click('Cancel')
    dismissed = screen('Import backup')
    require(not matches(dismissed, preview) and not matches(dismissed, 'Backup restored'), 'Restore after cancel')
    save(dismissed, '11-dismissed')
    require(task() == tid and pid() == new, 'Unexpected process change on cancel')
    check_logs(new)
    stage('secondUnlock', pid=new, task=tid, foldersAfterCancel=room(1), sameDocument=True,
          mergeKept=1, replaceWouldClear=1, logsChecked=True)


def main():
    stage('starting')
    state = Path(tempfile.mkdtemp(prefix=name))
    emu = None
    try:
        emu = boot(state)
        run()
    finally:
        try:
            if emu is not None and emu.poll() is None:
                try:
                    if owns_device():
                        cmd('emu', 'kill')
                        emu.wait(timeout=40)
                finally:
                    # If boot failed, only terminate the process launched by this script.
                    if emu.poll() is None:
                        emu.kill()
                        emu.wait(timeout=15)
            shutil.rmtree(state)
        except (OSError, RuntimeError, sp.SubprocessError):
            stage('cleanupFailed', scratch=str(state))
            raise
        stage('cleanup', avdRemoved=True)
        if latest is not None and 'secondUnlock' not in summary:
            ET.ElementTree(latest).write(out / 'last-app.xml', encoding='utf-8')
    summary['status'] = 'passed'
    stage('complete')


if __name__ == '__main__':
    main()
