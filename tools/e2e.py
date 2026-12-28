#!/usr/bin/env python3
"""Drives the debug app on an emulator against a fake Claude API (see .github/workflows/test.yml).

The target app shows a gradient (red = x, green = y), so the pictures the fake API receives prove
which part of the screen was sent and that the bubble and panel are not in them.
"""
import base64, io, json, re, subprocess, sys, threading, time, traceback
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from PIL import Image
sys.path.insert(0, str(Path(__file__).parent))
from fake_site import Site

PKG = 'io.github.wuttttta.fastlearn'
OUT = Path(sys.argv[1]); OUT.mkdir(parents=True, exist_ok=True)
ANSWER = ('**This is the marked part.** It shows how two colours mix.\n\n$$\nx = \\frac{-b \\pm \\sqrt{b^2-4ac}}{2a}\n$$\n\n'
          '- Red grows with $x$\n- Green grows with $y$\n\n```python\nprint("hello")\n```\n\nWant to go deeper on mixing?')
SPOKEN = ['Entropy counts the ways things can be arranged. ', 'More ways means more disorder.\n\n$$\nS = k \\ln W\n$$\n\n', 'That is all there is to it.']
received, mode, before = [], {'now': 'ok', 'notes': 'ok'}, {}
read_ahead, note_requests = [], []
NOTES = 'Still difficult: why ATP is needed.'


class Api(BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'
    def log_message(self, *a): pass
    def handle(self):
        try: super().handle()
        except (BrokenPipeError, ConnectionResetError): pass # the app cancels answers it no longer needs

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
        system = body.get('system'); system = system if isinstance(system, str) else system[0]['text']
        if body['max_tokens'] == 0:
            read_ahead.append(body); return self.reply(200, {'type': 'message', 'content': [], 'stop_reason': 'max_tokens'})
        taking_notes = system.startswith('You keep the learning notes')
        if taking_notes:
            note_requests.append(body); mode.pop('meanwhile', lambda: None)()
            if mode['notes'] == 'fail': return self.reply(529, {'type': 'error', 'error': {'type': 'overloaded_error', 'message': 'x'}})
        else: received.append(body)
        if mode['now'] == 'limit':
            return self.reply(429, {'type': 'error', 'error': {'type': 'rate_limit_error', 'message': 'x'}}, [('retry-after', '7')])
        self.send_response(200)
        self.send_header('content-type', 'text/event-stream'); self.send_header('connection', 'close'); self.end_headers()
        def event(o): self.wfile.write(f"event: {o['type']}\ndata: {json.dumps(o)}\n\n".encode()); self.wfile.flush()
        event({'type': 'message_start', 'message': {}})
        answer = {'voice': ''.join(SPOKEN), 'long': 'This is a very long sentence that goes on and on about nothing at all. ' * 20, 'skip': '[skip]', 'write': '<note>ATP carries *energy*.</note>That is written down.',
                  'correct': 'Sure. <change><old>carries *energy*</old><new>stores energy</new></change>Corrected now.'}.get(mode['now'], ANSWER)
        if taking_notes: answer = NOTES
        if mode['now'] == 'slow': time.sleep(4)
        for i in range(0, len(answer), 9):
            event({'type': 'content_block_delta', 'index': 0, 'delta': {'type': 'text_delta', 'text': answer[i:i + 9]}})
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
def hold_bubble():
    l, t, r, b = window('bubble'); x, y = (l + r) // 2, (t + b) // 2; sh(f'input swipe {x} {y} {x} {y} 900')
def back(): sh('input keyevent 4')
def problem(text): until(f'message "{text}"', lambda: text in logs('Fastlearn'))

def ui(text):
    def find():
        sh('uiautomator dump /sdcard/ui.xml', check=False)
        xml = sh('cat /sdcard/ui.xml', check=False)
        m = re.search(r'(?:text|content-desc)="%s[^"]*"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"' % re.escape(text), xml)
        return m and tuple(map(int, m.groups()))
    return until(f'"{text}" on screen', find, 40)
def scroll_to(text):
    """Finds something on the set-up page wherever it is."""
    w, h = screen()
    for _ in range(3): sh(f'input swipe {w // 2} {int(h * .3)} {w // 2} {int(h * .9)} 200')
    for _ in range(8):
        time.sleep(1); sh('uiautomator dump /sdcard/ui.xml', check=False)
        if f'text="{text}' in sh('cat /sdcard/ui.xml', check=False): return ui(text)
        sh(f'input swipe {w // 2} {int(h * .7)} {w // 2} {int(h * .4)} 800')
    raise AssertionError(f'"{text}" is nowhere on the page')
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

def ask(name, box, size, early=.15):
    """One tap and one drag; checks the pictures that were sent. The finger may lift up to [early] of the way too soon."""
    w, h = size; x1, y1, x2, y2 = box
    n = len(received)
    hold_bubble(); window('marking'); time.sleep(0.6); shot(f'{name}-1-marking')
    sh(f'input swipe {x1} {y1} {x2} {y2} 500')
    panel = window('answer'); gone('marking')
    until('request', lambda: len(received) > n); time.sleep(3); shot(f'{name}-2-answer')
    images = [picture(b) for b in received[-1]['messages'][0]['content'] if b['type'] == 'image']
    assert len(images) == 2
    overview, detail = images
    overview.save(OUT / f'{name}-3-sent-overview.png'); detail.save(OUT / f'{name}-4-sent-detail.png')
    # `input swipe` can lift up to a few percent early, or more on a busy machine, so the end is taken from the picture itself.
    # The start, the scale and the outline still have to be exact.
    dw, dh = detail.size
    near((dw, dh), (x2 - x1, y2 - y1), max(4, early * max(x2 - x1, y2 - y1)), 'detail size')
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
    until('set-up screen', started, 60); time.sleep(1); hide_keyboard()
    w, h = screen(); sh(f'input swipe {w // 2} {int(h * .8)} {w // 2} {int(h * .2)} 300'); time.sleep(1)

def t01_setup():
    open_setup()
    for key, wanted in (('sk-ant-wrong', 'Claude did not accept'), ('sk-ant-good', 'The key works')):
        tap_ui('API key'); time.sleep(1); sh(f'input text {key}'); time.sleep(1); hide_keyboard()
        tap_ui('Save key'); ui(wanted)
        if key.endswith('wrong'):
            tap_ui('API key'); sh('input keyevent 123'); sh('input keyevent ' + ' '.join(['67'] * 20)); hide_keyboard()
    # With a key saved, the empty box is out of the way until it is asked for.
    scroll_to('Change key'); assert 'content-desc="API key"' not in sh('cat /sdcard/ui.xml'), 'the key box still shows'
    tap_ui('Change key'); ui('API key'); tap_ui('Keep the old key'); ui('Change key')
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

def t035_no_microphone_permission():
    target(); tap_bubble(); problem('microphone permission'); window('answer'); time.sleep(1); shot('no-microphone'); back(); gone('answer')

def t04_back_cancels_marking():
    target(); n = len(received)
    hold_bubble(); window('marking'); back(); gone('marking'); window('bubble')
    assert len(received) == n; still_there()

def t05_whole_screen():
    target(); n = len(received); w, h = screen()
    hold_bubble(); l, t, r, b = window('marking'); time.sleep(.6)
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
        hold_bubble(); window('marking'); sh('settings put system user_rotation 0'); gone('marking')
        l, t, r, b = window('bubble'); assert r <= h and b <= w, 'bubble off screen after turning'
    finally:
        sh('settings put system user_rotation 0'); time.sleep(2)

def t08_protected():
    target(secure=True); n = len(received)
    hold_bubble(); problem('blocks screenshots'); window('answer'); time.sleep(1); shot('protected')
    assert len(received) == n, 'a protected screen was sent'
    back(); gone('answer')

def t09_rate_limit():
    target(); mode['now'] = 'limit'
    try:
        w, h = screen(); hold_bubble(); window('marking'); time.sleep(.6)
        sh(f'input swipe {w // 5} {h // 5} {w // 2} {h // 3} 400'); problem('Try again in 7 s'); time.sleep(1); shot('rate-limit')
    finally: mode['now'] = 'ok'
    back(); gone('answer')

def t10_offline():
    target(); sh('cmd connectivity airplane-mode enable'); time.sleep(3)
    try:
        w, h = screen(); hold_bubble(); window('marking'); time.sleep(.6)
        sh(f'input swipe {w // 5} {h // 5} {w // 2} {h // 3} 400'); problem('No internet connection'); time.sleep(1); shot('offline')
    finally: sh('cmd connectivity airplane-mode disable'); time.sleep(5)
    back(); gone('answer')

def t11_quick_repeat():
    target()
    for _ in range(3):
        hold_bubble(); window('marking'); back(); gone('marking')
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

def t28_shrinking_the_text():
    listening('long'); dp = int(re.search(r'(\d+)\s*$', sh('wm density').strip())[1]) / 160
    height = lambda: (lambda b: (b[3] - b[1]) / dp)(window('answer'))
    say('tell me everything'); window('answer'); full = height(); assert full > 150, full
    l, t, r, b = window('answer'); tap(r - 72 * dp, t + 26 * dp)
    until('strip', lambda: height() < 70); bubble_is('speaking'); shot('voice-3-strip')
    focus = re.search(r'mCurrentFocus=.*', sh('dumpsys window'))[0]; assert 'TargetActivity' in focus, focus
    # The next answer stays small, and still closes by itself.
    n = len(received); mode['now'] = 'voice'; say('wait what is that word'); heard_by_claude('wait what is that word', n)
    until('second answer', lambda: 'speak: That is all' in logs('Fastlearn')); assert height() < 70, height()
    until('strip closes by itself', lambda: 'Fastlearn answer' not in windows(), 40)
    # Tapping the strip brings the text back, for the next answers as well.
    say('and what is this'); l, t, r, b = window('answer'); assert (b - t) / dp < 70
    tap((l + r) / 3, t + 26 * dp); until('text is back', lambda: height() > 150); time.sleep(1); shot('voice-4-text-back')
    say('and what about that one'); time.sleep(4); assert height() > 150; stop_listening()

def pdf(pages):
    """A small but valid PDF with one line of text after another on each page."""
    objects = [b'<</Type/Catalog/Pages 2 0 R>>', b'<</Type/Pages/Count %d/Kids[%s]>>' % (len(pages), b' '.join(b'%d 0 R' % (4 + 2 * i) for i in range(len(pages)))),
               b'<</Type/Font/Subtype/Type1/BaseFont/Helvetica>>']
    for i, lines in enumerate(pages):
        text = b'BT /F1 9 Tf 12 TL 40 760 Td ' + b' '.join(b"(%s) Tj T*" % l.encode() for l in lines) + b' ET'
        objects += [b'<</Type/Page/Parent 2 0 R/MediaBox[0 0 612 792]/Resources<</Font<</F1 3 0 R>>>>/Contents %d 0 R>>' % (5 + 2 * i),
                    b'<</Length %d>>stream\n%s\nendstream' % (len(text), text)]
    out, places = b'%PDF-1.4\n', []
    for i, o in enumerate(objects): places.append(len(out)); out += b'%d 0 obj%s endobj\n' % (i + 1, o)
    start = len(out); out += b'xref\n0 %d\n0000000000 65535 f \n' % (len(objects) + 1) + b''.join(b'%010d 00000 n \n' % p for p in places)
    return out + b'trailer<</Size %d/Root 1 0 R>>\nstartxref\n%d\n%%%%EOF' % (len(objects) + 1, start)

def add_file(name, data):
    subprocess.run(['adb', 'shell', f"run-as {PKG} sh -c 'cat > files/{name}'"], input=data, check=True, timeout=60)
    sh(f'am broadcast -n {PKG}/.TestImport --es name {name}')

def write(field, text): tap_ui(field); time.sleep(1); sh(f"input text '{text.replace(' ', '%s')}'"); time.sleep(1); hide_keyboard()

def t29_subject_with_material_and_memory():
    open_setup(); scroll_to('New subject'); shot('subject-1-chooser'); tap_ui('New subject'); write('Subject name', 'Biology'); tap_ui('Save'); ui('About you')
    write('About you', 'exam in May'); scroll_to('Paste text'); tap_ui('Paste text'); write('Title', 'Week 1'); write('Text', 'Osmosis is water moving'); tap_ui('Add'); ui('Week 1')
    add_file('lecture.pdf', pdf([['Diffusion needs no energy', 'Second line'], ['Active transport uses ATP']])); ui('lecture.pdf')
    add_file('book.pdf', pdf([[f'Page {p} line {l} ' + 'words ' * 12 for l in range(40)] for p in range(1, 151)]))
    ui('Which pages?'); shot('subject-2-too-long'); tap_ui('Add'); ui('book.pdf, pages 1'); scroll_to('Your material'); shot('subject-3-page')
    add_file('photo.jpg', b'\xff\xd8\xff\xe0\x00\x10JFIF'); scroll_to('Fastlearn can read PDF, Word')
    service(True); mode['notes'] = 'fail'; heads = len(read_ahead); takes = len(note_requests)
    listening(); until('reading ahead', lambda: len(read_ahead) > heads); n = len(received)
    say('what is this'); heard_by_claude('what is this', n); system = received[-1]['system']
    assert system == read_ahead[-1]['system'], 'what was read ahead is not what is asked with'
    material = system[1]['text']
    for wanted in ('Osmosis is water moving', '[page 2]', 'Active transport uses ATP', 'Diffusion needs no energy', 'Page 1 line 0'): assert wanted in material, f'{wanted} is missing: {material[:600]}'
    assert len(material) < 245000 and 'exam in May' in system[2]['text'] and 'first session' in system[2]['text']
    bubble_is('listening')
    # Said after Claude has finished, the same words are an answer and not an echo.
    say('that is all there is to it'); heard_by_claude('that is all there is to it', n + 1); bubble_is('listening'); stop_listening()
    # Claude can't be reached for the notes at first. Nothing may be lost.
    until('notes asked for', lambda: len(note_requests) > takes); until('failure noticed', lambda: 'notes: ' in logs('Fastlearn')); mode['notes'] = 'ok'
    listening(); n = len(received); say('and why ATP'); heard_by_claude('and why ATP', n); bubble_is('listening'); takes = len(note_requests); stop_listening()
    until('notes asked for again', lambda: len(note_requests) > takes); record = note_requests[-1]['messages'][0]['content'][0]['text']
    assert all(f'Learner: {q}' in record for q in ('what is this', 'that is all there is to it', 'and why ATP')), record
    until('notes written', lambda: 'notes: updated' in logs('Fastlearn'))
    listening(); n = len(received); say('what now'); heard_by_claude('what now', n)
    assert NOTES in received[-1]['system'][2]['text'] and received[-1]['system'][1] == system[1], 'the notes were not used'
    bubble_is('listening'); stop_listening(); until('notes written', lambda: 'notes: updated' in logs('Fastlearn'))
    # The app comes back to the page that was left open.
    open_setup(); scroll_to('Still difficult'); shot('subject-4-notes'); back(); scroll_to('Biology'); tap_ui('Details'); ui('About you')
    # Without a subject nothing extra is sent and nothing is remembered.
    back(); scroll_to('No subject'); tap_ui('No subject'); service(True); takes = len(note_requests)
    listening(); n = len(received); say('just a question'); heard_by_claude('just a question', n); assert isinstance(received[-1]['system'], str)
    bubble_is('listening'); stop_listening(); time.sleep(3); assert len(note_requests) == takes

def t30_microphone_switch():
    sh(f'pm grant {PKG} android.permission.POST_NOTIFICATIONS', check=False)
    def apart(a, b): return a[2] <= b[0] or b[2] <= a[0] or a[3] <= b[1] or b[3] <= a[1]
    assert 'Fastlearn microphone' not in windows(), 'the switch is there without a session'
    listening(); mic_is(True); shot('mic-1-on'); n = len(received)
    say('what is this'); heard_by_claude('what is this', n); answer = window('answer')
    # Off in the middle of an answer: Claude finishes it.
    tap_mic(); mic_is(False); until('microphone closed', lambda: 'microphone closed' in logs('FastlearnTest'))
    now = windows(); shot('mic-2-off-during-answer')
    assert apart(now['Fastlearn microphone'], now['Fastlearn answer']) and apart(now['Fastlearn microphone'], now['Fastlearn bubble']), now
    until('read to the end', lambda: 'speak: That is all there is to it.' in logs('Fastlearn')); bubble_is('muted')
    assert 'microphone is off' in sh('dumpsys notification --noredact'), 'the notification still says it is listening'
    say('this is private'); time.sleep(6); assert len(received) == n + 1 and 'private' not in logs('Fastlearn'), 'heard with the microphone off'
    gone('answer') if 'Fastlearn answer' not in windows() else until('answer closes', lambda: 'Fastlearn answer' not in windows(), 40)
    # The switch goes along with the bubble.
    l, t, r, b = window('bubble'); w, h = screen(); sh(f'input swipe {(l + r) // 2} {(t + b) // 2} 60 {int(h * .9)} 600'); time.sleep(1)
    bl, bt, br, bb = window('bubble'); ml, mt, mr, mb = window('microphone'); shot('mic-3-moved')
    assert bl < w / 2 and abs((bl + br) - (ml + mr)) <= 4 and min(abs(mt - bb), abs(bt - mb)) < (bb - bt) / 2 and mb <= h, (bl, bt, br, bb, ml, mt, mr, mb)
    sh(f'input swipe {(bl + br) // 2} {(bt + bb) // 2} {(l + r) // 2} {(t + b) // 2} 600'); time.sleep(1)
    # On again: the same conversation goes on.
    adb('logcat', '-c'); tap_mic(); mic_is(True); bubble_is('listening'); until('open microphone', lambda: 'microphone works' in logs('FastlearnTest'), 30)
    say('and why is that'); heard_by_claude('and why is that', n + 1)
    assert [m['role'] for m in received[-1]['messages']] == ['user', 'assistant', 'user'], 'the conversation was lost'
    bubble_is('listening'); until('answer closes', lambda: 'Fastlearn answer' not in windows(), 40)
    for _ in range(4): tap_mic()
    time.sleep(1); mic_is(True); bubble_is('listening')
    # Holding the bubble ends the session; the switch must not be in the picture.
    # Whether it is depends on timing, so more than once, and also with the answer panel open.
    w, h = screen()
    for i in range(4):
        if i: listening()
        if i > 1: n = len(received); say('what is this'); heard_by_claude('what is this', n); window('answer')
        ask(f'mic-4-hold-{i}', (int(w * .1), int(h * .2), int(w * .7), int(h * .35)), (w, h)); gone('microphone'); back(); gone('answer')
    listening(); tap_mic(); mic_is(False); stop_listening(); gone('microphone')
    listening(); mic_is(True); stop_listening()

def t31_notes_on_a_website():
    link = f'http://10.0.2.2:8098/#t={Site.TOKEN}'
    def connect(text):
        scroll_to('Notes on a website'); scroll_to('Connect'); tap_ui('Private link'); time.sleep(1)
        # A link that was refused must be gone: the next one would be added to it, unseen.
        assert '\u2022' not in sh('cat /sdcard/ui.xml'), 'the old link is still in the field'
        sh("input text '%s'" % text); time.sleep(1); hide_keyboard(); tap_ui('Connect')
    open_setup(); connect(link); ui('This link opens the whole website'); connect(link.replace('ab12', 'zz99') + '&learn=1'); ui('10.0.2.2 doesn')
    assert not Site.subjects, 'something was sent to a website that refused'
    connect(link + '&learn=1'); ui('Connected to 10.0.2.2'); shot('site-1-connected')
    # What was only on the phone is on the website now.
    material = [p['title'] for s in Site.subjects.values() for p in s['pages'] if p['kind'] == 'material']
    assert Site.page('Biology', 'about')['text'].startswith('exam in May') and 'lecture.pdf' in material and 'Week 1' in material, Site.subjects.keys()
    assert NOTES in Site.page('Biology', 'learning')['text']
    # An open page shows what is typed on the website.
    Site.type('Biology', 'notes', 'Written in the browser'); scroll_to('Biology'); tap_ui('Details'); scroll_to('Written in the browser')
    Site.type('Biology', 'notes', 'Rewritten in the browser'); scroll_to('Rewritten in the browser'); shot('site-2-live')
    scroll_to('Edit my notes'); tap_ui('Edit my notes'); time.sleep(1); shot('site-3-editing'); tap_ui('Cancel'); back(); scroll_to('Biology'); tap_ui('Biology')
    service(True); listening('write'); n = len(received)
    say('write down what ATP does'); heard_by_claude('write down what', n)
    assert 'Rewritten in the browser' in received[-1]['system'][-1]['text'], received[-1]['system'][-1]
    began = time.time(); until('note on the website', lambda: Site.page('Biology', 'notes')['text'] == 'Rewritten in the browser\n\nATP carries *energy*.', 15)
    print(f'   on the website {time.time() - began:.1f} s after the question', flush=True)
    until('confirmed aloud', lambda: 'speak: That is written down.' in logs('Fastlearn')); spoken = logs('Fastlearn')
    assert 'carries' not in ''.join(l for l in spoken.splitlines() if 'speak:' in l), 'the note was read aloud'
    bubble_is('listening'); shot('site-4-written')
    # Edited in the middle of the session: counts from the next question on.
    Site.type('Biology', 'notes', 'Top line\n\nATP carries *energy*.\n\nTyped later'); time.sleep(3)
    mode['now'] = 'correct'; say('please correct the line'); heard_by_claude('please correct', n + 1)
    assert 'Typed later' in received[-1]['system'][-1]['text'] and '<note>' in received[-1]['messages'][1]['content'], received[-1]['messages'][1]
    until('correction on the website', lambda: Site.page('Biology', 'notes')['text'] == 'Top line\n\nATP stores energy.\n\nTyped later', 15); bubble_is('listening')
    # The website is away: the session doesn't mind, and the note arrives later.
    with Site.changed: Site.down = True; Site.changed.notify_all()
    mode['now'] = 'write'; say('write that down again'); heard_by_claude('write that down again', n + 2); bubble_is('listening'); time.sleep(2)
    # Then its notes are turned off for a while, which isn't the same as deleting them.
    with Site.changed: Site.down, Site.off, asked = False, True, len(Site.calls)
    until('the app asks a website that is off', lambda: len(Site.calls) > asked + 1, 60)
    with Site.changed: Site.off = False; Site.changed.notify_all()
    until('note sent later', lambda: Site.page('Biology', 'notes')['text'].endswith('Typed later\n\nATP carries *energy*.'), 60); assert len(Site.subjects) == 1, 'the subject is there twice'
    # The website's tutor rewrites the learning notes while Claude is writing them for the phone: Claude starts again from those.
    n = len(note_requests); mode['meanwhile'] = lambda: Site.type('Biology', 'learning', 'Learned in the chat')
    adb('logcat', '-c'); stop_listening(); until('notes written', lambda: 'notes: updated' in logs('Fastlearn'))
    asked = [json.dumps(r) for r in note_requests[n:]]; assert ['Learned in the chat' in r for r in asked] == [False, True], asked
    until('learning notes on the website', lambda: Site.page('Biology', 'learning')['text'] == NOTES.strip(), 15)
    # Idle: one question held open at a time, not a stream of them.
    time.sleep(5); quiet = len(Site.calls); time.sleep(15); assert len(Site.calls) - quiet <= 2, Site.calls[quiet:]
    # The link's token never shows up in the log. Disconnecting keeps the subject on both sides.
    assert Site.TOKEN not in adb('logcat', '-d'), 'the token is in the log'
    open_setup(); scroll_to('Disconnect'); tap_ui('Disconnect'); ui('Private link'); Site.type('Biology', 'notes', 'After'); time.sleep(3)
    scroll_to('Biology'); tap_ui('Details'); scroll_to('Top line'); assert 'ATP stores energy' in sh('cat /sdcard/ui.xml'); back(); assert Site.subjects
    scroll_to('No subject'); tap_ui('No subject'); service(True)

def t98_unreadable_key():
    """A key the Keystore can't open is reported as that, and is neither deleted nor replaced."""
    path = 'shared_prefs/fastlearn.xml'; service(False)
    def rewrite(change):
        sh(f'am force-stop {PKG}'); old = sh(f'run-as {PKG} cat {path}'); new = change(old); assert new != old
        subprocess.run(['adb', 'shell', f"run-as {PKG} sh -c 'cat > {path}'"], input=new.encode(), check=True, timeout=60); return old
    # Changes one character in the middle of the encrypted key.
    flip = lambda xml: re.sub(r'(name="api_key">.{24})(.)', lambda m: m[1] + ('A' if m[2] != 'A' else 'B'), xml)
    good = rewrite(flip); service(True); target(); tap_bubble(); problem("can't open it right now"); window('answer'); time.sleep(1); shot('unreadable-key')
    back(); gone('answer'); assert 'name="api_key"' in sh(f'run-as {PKG} cat {path}'), 'the saved key was deleted'
    service(False); rewrite(lambda _: good); service(True)
    # The window exists before its first frame is drawn, and only then can it be tapped.
    bubble_is('off'); adb('logcat', '-c'); tap_bubble(); bubble_is('listening'); stop_listening()

def t99_missing_key():
    open_setup(); scroll_to('Remove key'); tap_ui('Remove key'); ui('The key was removed'); service(True)
    target(); tap_bubble(); problem('Add your Claude API key'); time.sleep(1); shot('no-key'); back(); gone('answer')


# ---- hands-free ----

BUBBLE = {'off': (194, 97, 63), 'listening': (47, 125, 107), 'thinking': (185, 138, 30), 'speaking': (62, 111, 176), 'muted': (111, 107, 103)}

def bubble_is(state):
    def look():
        l, t, r, b = window('bubble')
        got = adb_shot().convert('RGB').getpixel(((l + r) // 2, t + (b - t) // 8))
        return all(abs(g - w) < 30 for g, w in zip(got, BUBBLE[state]))
    until(f'bubble {state}', look, 30)

def mic_is(on):
    def look():
        l, t, r, b = window('microphone'); got = adb_shot().convert('RGB').getpixel(((l + r) // 2, t + (b - t) * 17 // 100))
        return all(abs(g - w) < 30 for g, w in zip(got, (250, 248, 244) if on else (179, 38, 30)))
    until(f'microphone switch {"on" if on else "off"}', look, 30)

def tap_mic():
    l, t, r, b = window('microphone'); tap((l + r) / 2, (t + b) / 2)

def say(words): sh(f"am broadcast -n {PKG}/.TestSpeech --es say '{words}'")

def heard_by_claude(words, n):
    until(f'question "{words}"', lambda: len(received) > n, 30)
    last = received[-1]['messages'][-1]['content']
    assert words in last[-1]['text'], last[-1]
    return last

def listening(answer='voice', secure=False):
    mode['now'] = answer; sh(f'pm grant {PKG} android.permission.RECORD_AUDIO')
    target(secure); tap_bubble(); bubble_is('listening')
    until('open microphone', lambda: 'microphone works' in logs('FastlearnTest'), 30)

def stop_listening():
    tap_bubble(); bubble_is('off'); gone('answer'); mode['now'] = 'ok'
    until('microphone released', lambda: 'ListenService' not in sh(f'dumpsys activity services {PKG}'))

def t21_ask_out_loud():
    listening(); print('  ', logs('FastlearnTest').strip().splitlines()[-1])
    assert 'silenced: false' in logs('FastlearnTest'), 'Android silences the microphone'
    denied = [l for l in adb('logcat', '-d').splitlines() if 'can not have' in l and 'microphone' in l and PKG in l]
    assert not denied, denied
    n = len(received); w, h = screen()
    say('what does entropy mean'); content = heard_by_claude('what does entropy mean', n)
    img = picture([b for b in content if b['type'] == 'image'][0]); img.save(OUT / 'voice-1-sent.png')
    near(img.size, (w, h), 3 + max(w, h) * .01, 'size') if max(w, h) <= 2576 else None
    foreign = sum(abs(img.getpixel((x, y))[2] - 128) > 25 for x in range(4, img.width - 4, 9) for y in range(int(img.height * .1), int(img.height * .92), 9))
    assert foreign == 0, f'{foreign} foreign pixels in the picture'
    l, t, r, b = window('answer'); time.sleep(1.5); shot('voice-2-answer'); assert t > h * .55, f'panel starts at {t} of {h}'
    until('reading aloud', lambda: 'speak: That is all there is to it.' in logs('Fastlearn'))
    spoken = logs('Fastlearn'); assert 'speak: Entropy counts' in spoken and 'ln W' not in spoken, spoken
    assert 'text to speech ready: true' in spoken, 'the emulator has no voice'
    focus = re.search(r'mCurrentFocus=.*', sh('dumpsys window'))[0]; assert 'TargetActivity' in focus, focus
    still_there(); bubble_is('listening')
    # A follow-up without touching anything; the panel is still open and must not be in the picture.
    n = len(received); say('why is it called disorder'); content = heard_by_claude('why is it called disorder', n)
    messages = received[-1]['messages']; assert [m['role'] for m in messages] == ['user', 'assistant', 'user'], messages
    assert messages[0]['content'] == 'what does entropy mean' and messages[1]['content'].startswith('Entropy counts')
    img = picture([b for b in content if b['type'] == 'image'][0])
    foreign = sum(abs(img.getpixel((x, y))[2] - 128) > 25 for x in range(4, img.width - 4, 9) for y in range(int(img.height * .1), int(img.height * .92), 9))
    assert foreign == 0, f'{foreign} foreign pixels in the second picture'
    bubble_is('listening'); until('answer closes by itself', lambda: 'Fastlearn answer' not in windows(), 40)
    stop_listening()

def t22_interrupting():
    listening('long'); n = len(received)
    say('tell me everything'); heard_by_claude('tell me everything', n); bubble_is('speaking')
    say('stop'); bubble_is('listening'); assert len(received) == n + 1, 'stop was sent to Claude'
    # Its own voice, picked up by the microphone, is not a question.
    say('tell me everything again'); heard_by_claude('everything again', n + 1); bubble_is('speaking')
    say('a very long sentence that goes on and on'); time.sleep(5); assert len(received) == n + 2, 'it answered itself'
    mode['now'] = 'voice'; say('wait what is that word'); heard_by_claude('wait what is that word', n + 2)
    bubble_is('listening'); stop_listening()

def t23_silence_and_noise():
    listening('skip'); n = len(received); time.sleep(6); assert len(received) == n, 'something was sent in silence'
    say(''); time.sleep(4); assert len(received) == n, 'a noise was sent'
    say('dinner is ready'); heard_by_claude('dinner is ready', n); bubble_is('listening')
    assert 'Fastlearn answer' not in windows() and 'speak:' not in logs('Fastlearn')
    # A pause in the middle of a question.
    mode['now'] = 'slow'; say('what does this'); until('first half', lambda: len(received) > n + 1); say('word mean')
    until('whole question', lambda: 'what does this word mean' in json.dumps(received[-1]['messages'][-1])); bubble_is('speaking')
    stop_listening()

def t24_protected_while_listening():
    listening(secure=True); n = len(received); say('what is this'); content = heard_by_claude('what is this', n)
    assert not [b for b in content if b['type'] == 'image'], 'a protected screen was sent'
    window('answer'); stop_listening()

def t25_offline_while_listening():
    listening(); sh('cmd connectivity airplane-mode enable'); time.sleep(3)
    try: say('what is this'); problem('No internet connection'); until('said aloud', lambda: 'speak: No internet' in logs('Fastlearn'))
    finally: sh('cmd connectivity airplane-mode disable'); time.sleep(5)
    stop_listening()

def t26_locking_ends_it():
    listening(); sh('input keyevent 223'); gone('bubble')
    until('microphone released', lambda: 'ListenService' not in sh(f'dumpsys activity services {PKG}'))
    sh('input keyevent 224'); sh('wm dismiss-keyguard'); bubble_is('off')
    for _ in range(3): tap_bubble()
    tap_bubble(); bubble_is('off'); hold_bubble(); window('marking'); back(); gone('marking'); mode['now'] = 'ok'

def t27_failing_recognition_is_reported():
    listening(); n = len(received)
    for i in range(3):
        assert 'keeps failing' not in logs('Fastlearn'); say('error'); time.sleep(4)
    problem('keeps failing (error 4)'); bubble_is('off'); assert len(received) == n; back(); gone('answer'); mode['now'] = 'ok'


def release_check():
    """The shrunk release build against the real API: a made-up key must be refused by Claude itself."""
    open_setup(); tap_ui('API key'); time.sleep(1); sh('input text sk-ant-made-up'); time.sleep(1); hide_keyboard()
    tap_ui('Save key'); ui('Claude did not accept'); print('PASS release: real API refused the made-up key')
    service(True); sh('input keyevent 3'); time.sleep(1); tap_bubble(); problem('Add your Claude API key'); window('answer')
    time.sleep(1); shot('release-no-key'); back(); gone('answer')
    crashes = adb('logcat', '-d', '-b', 'crash'); assert PKG not in crashes, crashes[-6000:]
    print('PASS release: bubble and panel')

def first_bubble():
    """Right after the emulator's first start everything is slow. How slow is reported, not hidden."""
    began = time.time()
    def bubble():
        # Android can drop the switch again while it is still registering the app that was just installed.
        # Only that is repaired here: a missing bubble while the switch is on is a real failure.
        if PKG not in sh('settings get secure enabled_accessibility_services'):
            print(f'   Android had dropped the switch after {time.time() - began:.0f} s, set again', flush=True)
            sh(f'settings put secure enabled_accessibility_services {PKG}/{PKG}.OverlayService'); sh('settings put secure accessibility_enabled 1')
        return windows().get('Fastlearn bubble')
    try: until('first bubble', bubble, 120)
    except AssertionError:
        shot('FAILED-start'); (OUT / 'FAILED-start.log').write_text(adb('logcat', '-d', '-b', 'all'))
        print('service enabled:', sh('settings get secure enabled_accessibility_services').strip())
        print('process:', sh(f'pidof {PKG}', check=False).strip() or 'not running')
        print(*re.findall(r'.*(?:Bound services|Binding services|Crashed services|isKeyguardShowing|mShowing=).*', sh('dumpsys accessibility') + sh('dumpsys window')), sep='\n')
        raise
    print(f'   first bubble after {time.time() - began:.0f} s', flush=True)

def main():
    for port, what in ((8099, Api), (8098, Site)): threading.Thread(target=ThreadingHTTPServer(('0.0.0.0', port), what).serve_forever, daemon=True).start()
    sh('settings put global window_animation_scale 0'); sh('settings put global transition_animation_scale 0')
    sh(f'settings put secure enabled_accessibility_services {PKG}/{PKG}.OverlayService'); sh('settings put secure accessibility_enabled 1')
    first_bubble()
    failed = []
    for name, test in sorted((k, v) for k, v in globals().items() if re.match(r't\d+_', k)):
        part = 'notes' if re.match(r't29_|t31_', name) else 'voice' if re.match(r't[23]\d_|t98_', name) else 'touch'
        if name != 't01_setup' and part != sys.argv[2]: continue
        try: test(); print(f'PASS {name}', flush=True)
        except Exception as e:
            failed.append(name); print(f'FAIL {name}: {e}', flush=True); traceback.print_exc()
            try:
                shot(f'FAILED-{name}'); (OUT / f'FAILED-{name}.xml').write_text(sh('cat /sdcard/ui.xml', check=False))
                (OUT / f'FAILED-{name}.log').write_text(adb('logcat', '-d')[-600000:])
                mode['now'] = 'ok'; back(); service(False); service(True)
            except Exception: pass
    crashes = adb('logcat', '-d', '-b', 'crash')
    if PKG in crashes: failed.append('crash'); print('FAIL crash\n' + crashes[-6000:])
    print('RESULT', 'failed: ' + ', '.join(failed) if failed else 'all passed'); sys.exit(bool(failed))

def update_check(old, new):
    """Installs one APK over another, both signed alike: the saved key has to survive, also a restart."""
    def version(): return re.search(r'versionName=(\S+)', sh(f'dumpsys package {PKG}'))[1]
    def key_is_there(when):
        open_setup(); scroll_to('A key is saved'); service(True); sh('input keyevent 3'); time.sleep(1); bubble_is('off')
        adb('logcat', '-c'); tap_bubble(); time.sleep(3); said = logs('Fastlearn')
        assert 'Add your Claude API key' not in said, said
        print(f'PASS key still there {when} (version {version()})', flush=True); sh('input keyevent 3')
    sh('settings put global window_animation_scale 0'); sh('settings put global transition_animation_scale 0')
    adb('install', old); sh('settings put secure accessibility_enabled 1'); sh('cmd connectivity airplane-mode enable'); time.sleep(2)
    open_setup(); tap_ui('API key'); time.sleep(1); sh('input text sk-ant-made-up'); time.sleep(1); hide_keyboard()
    tap_ui('Save key'); ui('Saved, but not checked'); service(True); key_is_there('before the update')
    adb('install', '-r', new); time.sleep(3); key_is_there('after the update')
    adb('reboot'); adb('wait-for-device'); until('restart', lambda: sh('getprop sys.boot_completed', check=False).strip() == '1', 180); time.sleep(20)
    key_is_there('after a restart')

if sys.argv[2:3] == ['update']: update_check(*sys.argv[3:])
elif sys.argv[2:] == ['release']: release_check()
else: main()
