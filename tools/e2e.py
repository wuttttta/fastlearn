#!/usr/bin/env python3
"""Drives the debug app on an emulator against a fake Claude API (see .github/workflows/test.yml).

The target app shows a gradient (red = x, green = y), so the pictures the fake API receives prove
which part of the screen was sent and that the bubble and panel are not in them.
"""
import base64, io, json, re, subprocess, sys, threading, time, traceback
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from PIL import Image

PKG = 'io.github.wuttttta.fastlearn'
OUT = Path(sys.argv[1]); OUT.mkdir(parents=True, exist_ok=True)
ANSWER = ('**This is the marked part.** It shows how two colours mix.\n\n$$\nx = \\frac{-b \\pm \\sqrt{b^2-4ac}}{2a}\n$$\n\n'
          '- Red grows with $x$\n- Green grows with $y$\n\n```python\nprint("hello")\n```\n\nWant to go deeper on mixing?')
received, mode, before = [], {'now': 'ok'}, {}


class Api(BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'
    def log_message(self, *a): pass

    def reply(self, code, body, headers=()):
        data = json.dumps(body).encode()
        self.send_response(code)
        for k, v in headers: self.send_header(k, v)
        self.send_header('content-length', str(len(data))); self.end_headers()
        if self.command != 'HEAD': self.wfile.write(data)

    def do_HEAD(self): self.reply(404, {})

    def do_GET(self):
        good = self.headers.get('x-api-key') == 'sk-ant-good'
        self.reply(200 if good else 401, {} if good else {'type': 'error', 'error': {'type': 'authentication_error', 'message': 'invalid x-api-key'}})

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers['content-length'])))
        received.append(body)
        if mode['now'] == 'limit':
            return self.reply(429, {'type': 'error', 'error': {'type': 'rate_limit_error', 'message': 'x'}}, [('retry-after', '7')])
        self.send_response(200)
        self.send_header('content-type', 'text/event-stream'); self.send_header('connection', 'close'); self.end_headers()
        def event(o): self.wfile.write(f"event: {o['type']}\ndata: {json.dumps(o)}\n\n".encode()); self.wfile.flush()
        event({'type': 'message_start', 'message': {}})
        for i in range(0, len(ANSWER), 9):
            event({'type': 'content_block_delta', 'index': 0, 'delta': {'type': 'text_delta', 'text': ANSWER[i:i + 9]}})
            time.sleep(0.02)
        event({'type': 'message_delta', 'delta': {'stop_reason': 'end_turn'}})
        event({'type': 'message_stop'})
        self.close_connection = True


def adb(*args, binary=False, check=True):
    r = subprocess.run(['adb', *args], capture_output=True, timeout=120)
    if check and r.returncode: raise RuntimeError(f'adb {args}: {r.stderr.decode()} {r.stdout.decode()}')
    return r.stdout if binary else r.stdout.decode(errors='replace')

def sh(cmd, **k): return adb('shell', cmd, **k)
def shot(name):
    img = Image.open(io.BytesIO(adb('exec-out', 'screencap', '-p', binary=True))).convert('RGB')
    img.save(OUT / f'{name}.png'); return img

def until(what, test, seconds=20):
    end = time.time() + seconds
    while time.time() < end:
        got = test()
        if got: return got
        time.sleep(0.3)
    raise AssertionError(f'timed out: {what}')

def windows():
    """Our overlay windows: title -> (left, top, right, bottom), only those really on screen."""
    found = {}
    for block in re.split(r'\n  Window #\d+ ', sh('dumpsys window windows')):
        title = re.match(r'Window\{\S+ \S+ (Fastlearn \w+)', block)
        frame = re.search(r'\bframe=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]', block)
        if title and frame and 'isOnScreen=true' in block and 'isVisible=true' in block:
            found[title[1]] = tuple(map(int, frame.groups()))
    return found

def window(name): return until(f'window {name}', lambda: windows().get(f'Fastlearn {name}'))
def gone(name): until(f'{name} gone', lambda: f'Fastlearn {name}' not in windows())
def logs(tag): return adb('logcat', '-d', '-s', f'{tag}:I')
def tap(x, y): sh(f'input tap {int(x)} {int(y)}')
def tap_bubble():
    l, t, r, b = window('bubble'); tap((l + r) / 2, (t + b) / 2)
def back(): sh('input keyevent 4')
def problem(text): until(f'message "{text}"', lambda: text in logs('Fastlearn'))

def ui(text):
    def find():
        sh('uiautomator dump /sdcard/ui.xml', check=False)
        xml = sh('cat /sdcard/ui.xml', check=False)
        m = re.search(r'(?:text|content-desc)="%s[^"]*"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"' % re.escape(text), xml)
        return m and tuple(map(int, m.groups()))
    return until(f'"{text}" on screen', find, 40)
def tap_ui(text):
    l, t, r, b = ui(text); tap((l + r) / 2, (t + b) / 2)

def hide_keyboard():
    if 'mInputShown=true' in sh('dumpsys input_method'): back(); time.sleep(1)

def target(secure=False):
    sh('input keyevent 3'); time.sleep(1.5); adb('logcat', '-c')
    sh(f'am start -f 0x10008000 -n {PKG}/.TargetActivity --ez secure {str(secure).lower()}')
    until('target app', lambda: 'created' in logs('FastlearnTarget')); time.sleep(2)
    before['log'] = logs('FastlearnTarget')

def picture(block): return Image.open(io.BytesIO(base64.b64decode(block['source']['data']))).convert('RGB')

def near(got, want, tol, what):
    assert all(abs(g - w) <= tol for g, w in zip(got, want)), f'{what}: got {got}, expected {want}'

def colour(x, y, w, h): return (255 * x / w, 255 * y / h, 128)

def ask(name, box, size):
    """One tap and one drag; checks the pictures that were sent."""
    w, h = size; x1, y1, x2, y2 = box
    n = len(received)
    tap_bubble(); window('marking'); time.sleep(0.6); shot(f'{name}-1-marking')
    sh(f'input swipe {x1} {y1} {x2} {y2} 500')
    panel = window('answer'); gone('marking')
    until('request', lambda: len(received) > n); time.sleep(3); shot(f'{name}-2-answer')
    images = [picture(b) for b in received[-1]['messages'][0]['content'] if b['type'] == 'image']
    assert len(images) == 2
    overview, detail = images
    overview.save(OUT / f'{name}-3-sent-overview.png'); detail.save(OUT / f'{name}-4-sent-detail.png')
    # `input swipe` can lift up to a few percent early, so the end is taken from the picture itself.
    # The start, the scale and the outline still have to be exact.
    dw, dh = detail.size
    near((dw, dh), (x2 - x1, y2 - y1), max(4, .05 * max(x2 - x1, y2 - y1)), 'detail size')
    x2, y2 = x1 + dw, y1 + dh
    red = [(x, y) for x in range(overview.width) for y in range(overview.height)
           if (lambda p: p[0] > 200 and p[1] < 70 and p[2] < 70)(overview.getpixel((x, y)))]
    k = h / overview.height
    outline = [f(p[i] for p in red) * k for f in (min, max) for i in (0, 1)]
    near(outline, (x1, y1, x2, y2), 6 * k, 'outline')
    for fx, fy in ((0, 0), (1, 0), (0, 1), (1, 1), (.5, .5)):
        px = min(dw - 1, int(fx * dw)), min(dh - 1, int(fy * dh))
        near(detail.getpixel(px), colour(x1 + fx * (x2 - x1), y1 + fy * (y2 - y1), w, h), 5, f'detail at {fx},{fy}')
    # Blue is 128 everywhere in the target; the bubble and the panel would show up as something else.
    ow, oh = overview.size; bad = 0
    for x in range(4, ow - 4, 3):
        for y in range(int(oh * .1), int(oh * .92), 3):
            sx, sy = x * w / ow, y * h / oh
            edge = min(abs(sx - x1), abs(sx - x2)) < 25 or min(abs(sy - y1), abs(sy - y2)) < 25
            if not edge and abs(overview.getpixel((x, y))[2] - 128) > 25: bad += 1
    assert bad == 0, f'{bad} foreign pixels in the overview'
    middle = (y1 + y2) / 2
    assert (panel[1] + panel[3]) / 2 > middle if middle < h / 2 else (panel[1] + panel[3]) / 2 < middle, f'panel {panel} covers the mark'
    return panel

def still_there():
    since = logs('FastlearnTarget')[len(before['log']):].strip()
    assert not since, f'the app underneath was disturbed:\nbefore:\n{before["log"]}\nsince:\n{since}'

def screen(): return adb_shot().size
def adb_shot(): return Image.open(io.BytesIO(adb('exec-out', 'screencap', '-p', binary=True)))


# ---- the checks ----

def service(on):
    sh(f"settings put secure enabled_accessibility_services {f'{PKG}/{PKG}.OverlayService' if on else 'none/none'}")
    window('bubble') if on else gone('bubble')

def open_setup():
    # Reading the screen with uiautomator suspends accessibility services, which changes this page.
    # So its checks run with the service off, as on a first install.
    service(False)
    sh('input keyevent 3'); time.sleep(3)
    def started():
        sh(f'am start -n {PKG}/.MainActivity'); time.sleep(3)
        return 'MainActivity' in (re.search(r'mCurrentFocus=.*', sh('dumpsys window')) or [''])[0]
    until('set-up screen', started, 60); time.sleep(1)
    w, h = screen(); sh(f'input swipe {w // 2} {int(h * .8)} {w // 2} {int(h * .2)} 300'); time.sleep(1)

def t01_setup():
    open_setup()
    for key, wanted in (('sk-ant-wrong', 'Claude did not accept'), ('sk-ant-good', 'The key works')):
        tap_ui('API key'); time.sleep(1); sh(f'input text {key}'); time.sleep(1); hide_keyboard()
        tap_ui('Save key'); ui(wanted)
        if key.endswith('wrong'):
            tap_ui('API key'); sh('input keyevent 123'); sh('input keyevent ' + ' '.join(['67'] * 20)); hide_keyboard()
    service(True)
    assert 'sk-ant' not in sh(f'run-as {PKG} cat shared_prefs/fastlearn.xml'), 'key stored in the clear'
    # Other processes may log this test's own typing; the app itself must not.
    lines = [l for l in adb('logcat', '-d').splitlines() if 'sk-ant' in l]
    print('log lines with the typed text:', *[l[:200] for l in lines[:5]], sep='\n  ')
    pid = sh(f'pidof {PKG}').strip()
    assert not [l for l in lines if l.split()[2] == pid or PKG in l or 'Fastlearn' in l], 'the app logged the key'

def t02_portrait_top_mark():
    target(); size = screen(); w, h = size
    ask('portrait', (int(w * .1), int(h * .2), int(w * .7), int(h * .4)), size)
    until('timing', lambda: 'first word' in logs('Fastlearn'))
    back(); gone('answer'); still_there()

def t03_portrait_bottom_mark_and_reuse():
    target(); size = screen(); w, h = size
    ask('bottom', (int(w * .2), int(h * .6), int(w * .8), int(h * .8)), size)
    # The panel is still open now: it must not be in the next capture.
    ask('second', (int(w * .1), int(h * .3), int(w * .6), int(h * .42)), size)
    back(); gone('answer'); still_there()

def t04_back_cancels_marking():
    target(); n = len(received)
    tap_bubble(); window('marking'); back(); gone('marking'); window('bubble')
    assert len(received) == n; still_there()

def t05_whole_screen():
    target(); n = len(received); w, h = screen()
    tap_bubble(); l, t, r, b = window('marking'); time.sleep(.6)
    density = int(re.search(r'(\d+)\s*$', sh('wm density').strip())[1]) / 160
    nav = h - window_bottom_inset()
    tap(w / 2 + 50 * density, nav - 40 * density)
    window('answer'); until('request', lambda: len(received) > n)
    images = [b for b in received[-1]['messages'][0]['content'] if b['type'] == 'image']
    assert len(images) == 1; time.sleep(2); shot('whole'); back(); gone('answer')

def window_bottom_inset():
    m = re.search(r'type=navigationBars[^\n]*?frame=\[\d+,(\d+)\]\[\d+,(\d+)\]', sh('dumpsys window'))
    return int(m[2]) - int(m[1]) if m else 0

def t06_touch_goes_to_the_app():
    target(); size = screen(); w, h = size
    panel = ask('focus', (int(w * .1), int(h * .2), int(w * .7), int(h * .35)), size)
    tap(w / 2, h * .3); time.sleep(1)
    focus = re.search(r'mCurrentFocus=.*', sh('dumpsys window'))[0]
    assert 'TargetActivity' in focus, focus
    # Swiping the header down closes the panel.
    sh(f'input swipe {w // 2 - 200} {panel[1] + 30} {w // 2 - 200} {h - 20} 150'); gone('answer')

def t07_landscape():
    sh('settings put system accelerometer_rotation 0'); sh('settings put system user_rotation 1'); time.sleep(3)
    try:
        target(); size = screen(); w, h = size
        assert w > h
        ask('landscape', (int(w * .2), int(h * .2), int(w * .5), int(h * .45)), size)
        back(); gone('answer'); still_there()
        tap_bubble(); window('marking'); sh('settings put system user_rotation 0'); gone('marking')
        l, t, r, b = window('bubble'); assert r <= h and b <= w, 'bubble off screen after turning'
    finally:
        sh('settings put system user_rotation 0'); time.sleep(2)

def t08_protected():
    target(secure=True); n = len(received)
    tap_bubble(); problem('blocks screenshots'); window('answer'); time.sleep(1); shot('protected')
    assert len(received) == n, 'a protected screen was sent'
    back(); gone('answer')

def t09_rate_limit():
    target(); mode['now'] = 'limit'
    try:
        w, h = screen(); tap_bubble(); window('marking'); time.sleep(.6)
        sh(f'input swipe {w // 5} {h // 5} {w // 2} {h // 3} 400'); problem('Try again in 7 s'); time.sleep(1); shot('rate-limit')
    finally: mode['now'] = 'ok'
    back(); gone('answer')

def t10_offline():
    target(); sh('cmd connectivity airplane-mode enable'); time.sleep(3)
    try:
        w, h = screen(); tap_bubble(); window('marking'); time.sleep(.6)
        sh(f'input swipe {w // 5} {h // 5} {w // 2} {h // 3} 400'); problem('No internet connection'); time.sleep(1); shot('offline')
    finally: sh('cmd connectivity airplane-mode disable'); time.sleep(5)
    back(); gone('answer')

def t11_quick_repeat():
    target()
    for _ in range(3):
        tap_bubble(); window('marking'); back(); gone('marking')
    assert 'could not take' not in logs('Fastlearn')

def t12_drag_is_remembered_and_survives_a_kill():
    target(); w, h = screen(); l, t, r, b = window('bubble')
    sh(f'input swipe {(l + r) // 2} {(t + b) // 2} {w // 5} {int(h * .7)} 600'); time.sleep(1)
    moved = window('bubble'); assert moved[0] < w / 10, moved
    pid = sh(f'pidof {PKG}').strip(); sh(f'run-as {PKG} kill -9 {pid}')
    until('restart', lambda: sh(f'pidof {PKG}', check=False).strip() not in ('', pid), 60)
    assert window('bubble') == moved

def t13_lock_screen():
    target()
    for pause in (0, 0.3, 1, 3, 0):
        sh('input keyevent 223'); gone('bubble'); time.sleep(pause)
        sh('input keyevent 224'); time.sleep(pause); sh('wm dismiss-keyguard'); window('bubble')

def t14_missing_key():
    open_setup(); tap_ui('Remove key'); ui('The key was removed'); service(True)
    target(); tap_bubble(); problem('Add your Claude API key'); time.sleep(1); shot('no-key'); back(); gone('answer')


def release_check():
    """The shrunk release build against the real API: a made-up key must be refused by Claude itself."""
    open_setup(); tap_ui('API key'); time.sleep(1); sh('input text sk-ant-made-up'); time.sleep(1); hide_keyboard()
    tap_ui('Save key'); ui('Claude did not accept'); print('PASS release: real API refused the made-up key')
    service(True); sh('input keyevent 3'); time.sleep(1); tap_bubble(); problem('Add your Claude API key'); window('answer')
    time.sleep(1); shot('release-no-key'); back(); gone('answer')
    crashes = adb('logcat', '-d', '-b', 'crash'); assert PKG not in crashes, crashes[-6000:]
    print('PASS release: bubble and panel')

def main():
    server = ThreadingHTTPServer(('0.0.0.0', 8099), Api); threading.Thread(target=server.serve_forever, daemon=True).start()
    sh('settings put global window_animation_scale 0'); sh('settings put global transition_animation_scale 0')
    sh(f'settings put secure enabled_accessibility_services {PKG}/{PKG}.OverlayService'); sh('settings put secure accessibility_enabled 1')
    window('bubble')
    failed = []
    for name, test in sorted((k, v) for k, v in globals().items() if re.match(r't\d\d_', k)):
        try: test(); print(f'PASS {name}', flush=True)
        except Exception as e:
            failed.append(name); print(f'FAIL {name}: {e}', flush=True); traceback.print_exc()
            try:
                shot(f'FAILED-{name}'); (OUT / f'FAILED-{name}.xml').write_text(sh('cat /sdcard/ui.xml', check=False))
                (OUT / f'FAILED-{name}.log').write_text(adb('logcat', '-d')[-600000:])
                back(); service(True)
            except Exception: pass
    crashes = adb('logcat', '-d', '-b', 'crash')
    if PKG in crashes: failed.append('crash'); print('FAIL crash\n' + crashes[-6000:])
    print('RESULT', 'failed: ' + ', '.join(failed) if failed else 'all passed'); sys.exit(bool(failed))

release_check() if sys.argv[2:] == ['release'] else main()
