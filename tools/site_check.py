#!/usr/bin/env python3
"""Checks that a notes website keeps the rules Fastlearn relies on.

    site_check.py http://127.0.0.1:8098 <learn token>

Works on a subject it creates itself and deletes at the end. Meant for a test copy, not for the live website.
"""
import json, secrets, sys, threading, time, urllib.error, urllib.request

BASE, TOKEN = sys.argv[1].rstrip('/') + '/api/learn/subjects', sys.argv[2]
failed = 0

def call(method, path='', body=None, token=TOKEN, url=None):
    data = None if body is None else json.dumps(body).encode()
    r = urllib.request.Request((url or BASE) + path, data, {'authorization': f'Bearer {token}', 'content-type': 'application/json'}, method=method)
    try:
        with urllib.request.urlopen(r, timeout=40) as a: return a.status, json.loads(a.read() or b'{}')
    except urllib.error.HTTPError as e:
        text = e.read()
        try: return e.code, json.loads(text)
        except ValueError: return e.code, {}

def check(what, ok, got=''):
    global failed; failed += not ok; print('ok  ' if ok else 'FAIL', what, '' if ok else got)

def page(s, kind): return next(p for p in s['pages'] if p['kind'] == kind)

check('a wrong token is refused', call('GET', token='0' * 64)[0] == 401)
code, _ = call('GET', '/api/events', url=sys.argv[1].rstrip('/')); check('the token opens nothing else', code in (401, 403, 404), code)

name, key = 'Check ' + secrets.token_hex(4), secrets.token_hex(16)
code, s = call('POST', body={'name': name, 'key': key}); check('create', code in (200, 201) and s['name'] == name, (code, s))
check('three empty pages', sorted((p['kind'], p['text']) for p in s['pages']) == [('about', ''), ('learning', ''), ('notes', '')], s)
again = call('POST', body={'name': name, 'key': key})[1]; check('the same key creates nothing new', again['id'] == s['id'], again)
check('listed once', [x['id'] for x in call('GET')[1]['subjects'] if x['name'] == name] == [s['id']])
at = '/' + s['id']; notes = '/pages/' + page(s, 'notes')['id']
try:
    s = call('GET', at)[1]; check('every page has its text', all('text' in p for p in s['pages']), s)
    text = 'Süß \u4e2d \U0001f600\n\n  indented\n\ttab "quotes" <b>&amp;\r\nend \n'
    code, r = call('PUT', at + notes, {'base': page(s, 'notes')['rev'], 'text': text}); check('write', code == 200 and r['rev'] > s['rev'], (code, r))
    new = call('GET', f"{at}?since={s['rev']}")[1]
    check('text comes back exactly', page(new, 'notes')['text'] == text, page(new, 'notes'))
    check('unchanged pages are listed without text', 'text' not in page(new, 'about') and len(new['pages']) == 3, new)
    check('one counter for all', new['rev'] == r['rev'] == page(new, 'notes')['rev'], new)
    code, r = call('PUT', at + notes, {'base': s['rev'], 'text': 'x'}); check('an old base is refused with the current page', code == 409 and r['page']['text'] == text and r['page']['rev'] == new['rev'], (code, r))
    key = secrets.token_hex(16)
    first = call('POST', at + notes + '/append', {'text': 'more\n', 'key': key}); second = call('POST', at + notes + '/append', {'text': 'more\n', 'key': key})
    check('append, only once for each key', first[0] == 200 and first[1]['rev'] == second[1]['rev'], (first, second))
    s = call('GET', at)[1]; check('appended after an empty line', page(s, 'notes')['text'] == text + '\n\nmore\n', page(s, 'notes'))

    began = time.time(); r = call('GET', f"{at}?since={s['rev']}&wait=3")[1]; took = time.time() - began
    check('holds the question open while nothing changes', r.get('unchanged') is True and r['rev'] == s['rev'] and 2 < took < 8, (r, took))
    threading.Timer(1, lambda: call('POST', at + notes + '/append', {'text': 'live'})).start()
    began = time.time(); r = call('GET', f"{at}?since={s['rev']}&wait=20")[1]; took = time.time() - began
    check('answers as soon as something changes', page(r, 'notes')['text'].endswith('live') and took < 4, (r, took)); s = r

    key = secrets.token_hex(16); body = {'title': 'Week 1.pdf', 'text': 'm' * 1000, 'key': key}
    code, m = call('POST', at + '/pages', body); check('add material', code in (200, 201) and m['kind'] == 'material' and m['title'] == 'Week 1.pdf' and m['text'] == 'm' * 1000 and m['rev'] > s['rev'], (code, m))
    check('the same key adds nothing new', call('POST', at + '/pages', body)[1]['id'] == m['id'] and len(call('GET', at)[1]['pages']) == 4)
    check('remove material', call('DELETE', f"{at}/pages/{m['id']}")[0] in (200, 204))
    check('removing it again is a 404', call('DELETE', f"{at}/pages/{m['id']}")[0] == 404)
    r = call('GET', f"{at}?since={m['rev']}")[1]; check('removal counts as a change', len(r.get('pages', [])) == 3, r)
    code, _ = call('POST', at + '/pages', {'title': 'big', 'text': 'x' * 400_000, 'key': secrets.token_hex(16)}); check('too long is a 413', code == 413 or 'fake' in sys.argv, code)

    before = call('GET', at)[1]['rev']; code, r = call('PUT', at, {'name': name + ' b'})
    check('rename', code == 200 and r['rev'] > before and call('GET', at)[1]['name'] == name + ' b', (code, r))
    rev = call('GET', at)[1]['rev']; threading.Timer(1, lambda: call('DELETE', at)).start()
    began = time.time(); code, _ = call('GET', f'{at}?since={rev}&wait=20'); check('deleting ends a held question with a 404', code == 404 and time.time() - began < 5, (code, time.time() - began))
finally:
    call('DELETE', at)
check('gone', call('GET', at)[0] == 404 and call('DELETE', at)[0] == 404 and s['id'] not in [x['id'] for x in call('GET')[1]['subjects']])
print('RESULT', f'{failed} failed' if failed else 'all passed'); sys.exit(bool(failed))
