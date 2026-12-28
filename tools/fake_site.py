#!/usr/bin/env python3
"""A stand-in for the notes website, in memory. Alone: `fake_site.py 8098` serves it on this computer."""
import json, re, sys, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


class Site(BaseHTTPRequestHandler):
    """The notes website, by the rules agreed with lllm (its docs hold the contract).
    `site_check.py` puts the same questions to this one and to the real one."""
    protocol_version = 'HTTP/1.1'
    TOKEN = 'ab12' * 16
    subjects, keys, calls, changed, down = {}, {}, [], threading.Condition(threading.RLock()), False
    off = False # the pages are turned off: every address is a 404
    def log_message(self, *a): pass
    def handle(self):
        try: super().handle()
        except (BrokenPipeError, ConnectionResetError): pass

    @classmethod
    def page(cls, name, kind): return next(p for s in cls.subjects.values() if s['name'] == name for p in s['pages'] if p['kind'] == kind)
    @classmethod
    def type(cls, name, kind, text):
        """Somebody edits a page in the browser."""
        with cls.changed:
            s = next(s for s in cls.subjects.values() if s['name'] == name); s['rev'] += 1
            cls.page(name, kind).update(text=text, rev=s['rev']); cls.changed.notify_all()

    def answer(self):
        size = int(self.headers.get('content-length') or 0); body = json.loads(self.rfile.read(size)) if size else {}
        path, _, query = self.path.partition('?'); Site.calls.append((self.command, path, body))
        with Site.changed: code, out = (503, {}) if Site.down else (404, {'error': 'no such page'}) if Site.off else self.act(path, dict(q.split('=') for q in query.split('&') if q), body)
        data = json.dumps(out).encode(); self.send_response(code); self.send_header('content-length', str(len(data))); self.end_headers(); self.wfile.write(data)
    do_GET = do_POST = do_PUT = do_DELETE = answer

    def act(self, path, query, body):
        if self.headers.get('authorization') != f'Bearer {Site.TOKEN}': return 401, {'error': 'unauthorized'}
        parts = path.strip('/').split('/'); what, S = self.command, Site.subjects
        if parts[:3] != ['api', 'learn', 'subjects']: return 404, {'error': 'no such page'}
        parts = parts[3:]
        def once(make):
            key = body.get('key')
            if key is None: return make()
            assert re.fullmatch(r'[A-Za-z0-9_-]{8,64}', key), key
            if key not in Site.keys: Site.keys[key] = json.loads(json.dumps(make()))
            return Site.keys[key]
        def bump(s, page=None, **new):
            s['rev'] += 1; Site.changed.notify_all()
            if page: page.update(rev=s['rev'], **new)
            return s['rev']
        def new_id(): Site.keys['ids'] = Site.keys.get('ids', 0) + 1; return f'n{Site.keys["ids"]}'
        if not parts:
            if what == 'GET': return 200, {'subjects': [{k: s[k] for k in ('id', 'name', 'rev')} for s in S.values()]}
            def make():
                s = {'id': new_id(), 'name': body['name'], 'rev': 1, 'pages': [{'id': new_id(), 'kind': k, 'title': k, 'rev': 1, 'text': ''} for k in ('notes', 'learning', 'about')]}
                S[s['id']] = s; return s
            return 201, once(make)
        s = S.get(parts[0])
        if not s: return 404, {'error': 'gone'}
        if len(parts) == 1:
            if what == 'DELETE': del S[s['id']]; Site.changed.notify_all(); return 200, {}
            if what == 'PUT': s['name'] = body['name']; return 200, {'rev': bump(s)}
            since = int(query.get('since', 0)); end = time.time() + min(20, int(query.get('wait', 0)))
            while s['rev'] <= since and time.time() < end and s['id'] in S and not Site.down and not Site.off: Site.changed.wait(max(0, end - time.time()))
            if s['id'] not in S: return 404, {'error': 'gone'}
            if s['rev'] <= since: return 200, {'unchanged': True, 'rev': s['rev']}
            return 200, {**s, 'pages': [{k: v for k, v in p.items() if k != 'text' or not since or p['rev'] > since} for p in s['pages']]}
        if parts[1:] == ['pages']:
            def make(): p = {'id': new_id(), 'kind': 'material', 'title': body['title'], 'text': body['text']}; bump(s, p); s['pages'].append(p); return p
            return 201, once(make)
        p = next((p for p in s['pages'] if p['id'] == parts[2]), None)
        if not p: return 404, {'error': 'gone'}
        if what == 'DELETE': s['pages'].remove(p); return 200, {'rev': bump(s)}
        if parts[3:] == ['append']: return 200, once(lambda: {'rev': bump(s, p, text=p['text'] + '\n\n' + body['text'])})
        if body['base'] != p['rev']: return 409, {'error': 'changed', 'page': p}
        return 200, {'rev': bump(s, p, text=body['text'])}


if __name__ == '__main__': ThreadingHTTPServer(('127.0.0.1', int(sys.argv[1])), Site).serve_forever()
