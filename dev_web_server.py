"""
Local preview server for the web panel: the whole dashboard works without a
Minecraft server.

    python dev_web_server.py        # http://127.0.0.1:8888
    # log in with any token of 16+ characters

It serves the panel's static files and mocks every /api endpoint the dashboard
calls (status, online list, player CRUD, anti-bot bans, token rotation, language
packs), so toggling, deleting, banning and the refresh loop all behave instead
of showing the disconnect overlay.

What it is not:
  * not a test double for the server contract: the real behaviour lives in the
    plugin, and a change here proves only how the page looks;
  * not shipped: the production panel has no demo mode and always calls the real
    API;
  * not persistent: state is in memory and a restart restores the starting data.

The responses mirror the real API shapes so the page exercises the same fields
(see the handlers below for the endpoints). Paths are resolved relative to this
file, so it works from any checkout:

    web/src/main/resources/web   -> static panel files
    core/src/main/resources      -> webui_<lang>.json packs

Static files are served without cache headers, so after editing the panel load
it with a query string (dashboard.html?cb=1) to skip the browser cache.
"""
import hashlib
import json
import os
import re
import threading
import time
import urllib.parse
import uuid as uuidlib
from http.server import ThreadingHTTPServer, SimpleHTTPRequestHandler

# Checkout root, so the panel and language packs are found from anywhere
ROOT = os.path.dirname(os.path.abspath(__file__))
WEB_DIR = os.path.join(ROOT, 'web', 'src', 'main', 'resources', 'web')
LANG_DIR = os.path.join(ROOT, 'core', 'src', 'main', 'resources')

# Mirrors the panel's `web.lang` default; change to 'zh' to preview Chinese
DEFAULT_LANG = 'en'


def offline_uuid(name):
    """Minecraft offline UUID: MD5 of 'OfflinePlayer:<name>' with v3/variant bits."""
    digest = bytearray(hashlib.md5(('OfflinePlayer:' + name).encode('utf-8')).digest())
    digest[6] = (digest[6] & 0x0F) | 0x30
    digest[8] = (digest[8] & 0x3F) | 0x80
    return str(uuidlib.UUID(bytes=bytes(digest)))


def iso(ts):
    """Format an epoch timestamp the way the real API serializes Instants."""
    return time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime(ts))


# ── Mock state (mirrors the real API shapes) ─────────────────────────
# In memory only: any change lives until the process exits.
LOCK = threading.Lock()
NOW = time.time()

# `uuid` is the trimmed Mojang form like the real DB (None for cracked players)
PLAYERS = [
    {'name': 'Steve', 'uuid': '8667ba71b85a4004af54457a9734eed7', 'premium': True,
     'floodgate': 'FALSE', 'lastIp': '192.168.1.100', 'lastLogin': NOW - 120},
    {'name': 'Alex', 'uuid': None, 'premium': False,
     'floodgate': 'FALSE', 'lastIp': '10.0.0.5', 'lastLogin': NOW - 300},
    {'name': 'Notch', 'uuid': '069a79f444e94726a5befca90e38aaf5', 'premium': True,
     'floodgate': 'FALSE', 'lastIp': '172.16.0.1', 'lastLogin': NOW - 700},
    {'name': 'jeb_', 'uuid': '853c80ef3c3749fdaa49938b674adae6', 'premium': True,
     'floodgate': 'FALSE', 'lastIp': '10.0.0.99', 'lastLogin': NOW - 90000},
    {'name': 'SteveBedrock', 'uuid': None, 'premium': False,
     'floodgate': 'TRUE', 'lastIp': None, 'lastLogin': NOW - 130000},
    {'name': 'TestPlayer', 'uuid': None, 'premium': False,
     'floodgate': 'FALSE', 'lastIp': '192.168.1.200', 'lastLogin': NOW - 260000},
]

# Names currently connected; their login type is read from the profiles above
ONLINE = ['Steve', 'Alex', 'Notch', 'SteveBedrock']

# ip -> {'exp': epoch seconds, 'source': 'auto' | 'panel', 'reason': str}
BANS = {
    '45.33.32.156': {'exp': NOW + 180, 'source': 'auto', 'reason': 'rate-limit'},
    '104.236.228.48': {'exp': NOW + 45, 'source': 'panel', 'reason': 'Manual check'},
}

# Reported by /api/antibot/stats; flipping it previews the "disabled" warnings
ANTIBOT_ENABLED = True


def player_entry(p):
    """Serialized shape matching the real PlayerEntry DTO."""
    display = str(uuidlib.UUID(p['uuid'])) if p['uuid'] else offline_uuid(p['name'])
    return {
        'name': p['name'],
        'displayUuid': display,
        'premium': p['premium'],
        'floodgate': p['floodgate'],
        'lastIp': p['lastIp'],
        'lastLogin': iso(p['lastLogin']),
    }


def find_player(name):
    """Look up a stored profile by name, case-insensitively like the DB."""
    for p in PLAYERS:
        if p['name'].lower() == name.lower():
            return p
    return None


def search_players(query):
    """Name + UUID search with dash/case normalization, like SQLStorage."""
    raw = query.strip().lower()
    norm = raw.replace('-', '').replace(' ', '')
    hits = []
    for p in PLAYERS:
        display = (p['uuid'] or offline_uuid(p['name'])).replace('-', '')
        if raw in p['name'].lower() or (norm and norm in display):
            hits.append(p)
    hits.sort(key=lambda p: p['lastLogin'], reverse=True)
    return hits


class Handler(SimpleHTTPRequestHandler):
    """Static panel files plus the mocked API; other paths fall back to files."""

    def __init__(self, *args, **kwargs):
        super().__init__(*args, directory=WEB_DIR, **kwargs)

    # ── helpers ──────────────────────────────────────────────────────
    def _json(self, payload, status=200):
        """Write one JSON response in the panel's result shape."""
        body = json.dumps(payload).encode('utf-8')
        self.send_response(status)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _read_body(self):
        """Parse the request body as JSON; anything unreadable reads as empty."""
        length = int(self.headers.get('Content-Length') or 0)
        if length <= 0:
            return {}
        try:
            return json.loads(self.rfile.read(length).decode('utf-8'))
        except (ValueError, UnicodeDecodeError):
            return {}

    # ── GET ──────────────────────────────────────────────────────────
    def do_GET(self):
        parsed = urllib.parse.urlparse(self.path)
        path, query = parsed.path, urllib.parse.parse_qs(parsed.query)

        if path == '/api/lang':
            self._json({'default': DEFAULT_LANG})
        elif path.startswith('/api/lang/'):
            lang = path.split('/')[-1]
            try:
                with open(os.path.join(LANG_DIR, f'webui_{lang}.json'), 'rb') as f:
                    self._json(json.loads(f.read().decode('utf-8')))
            except (FileNotFoundError, ValueError):
                self._json({'error': 'Language not found: ' + lang}, 404)
        elif path == '/api/status':
            self._json({
                'version': '0.6.0-dev',
                'databaseType': 'SQLite',
                'antiBotEnabled': ANTIBOT_ENABLED,
                'scope': 'server',
                'onlinePlayers': len(ONLINE),
            })
        elif path == '/api/online':
            # Mirrors OnlineApiHandler: the login type is derived from the stored
            # profile, so a mode toggle changes the online row too.
            rows = []
            with LOCK:
                for name in ONLINE:
                    p = find_player(name)
                    if p is None:
                        rows.append({'name': name, 'uuid': offline_uuid(name),
                                     'type': 'unknown', 'lastIp': None, 'lastLogin': None})
                        continue
                    if p['floodgate'] in ('TRUE', 'LINKED'):
                        kind = 'bedrock'
                    else:
                        kind = 'premium' if p['premium'] else 'cracked'
                    display = str(uuidlib.UUID(p['uuid'])) if p['uuid'] else offline_uuid(p['name'])
                    rows.append({'name': p['name'], 'uuid': display, 'type': kind,
                                 'lastIp': p['lastIp'], 'lastLogin': iso(p['lastLogin'])})
            self._json(rows)
        elif path == '/api/players':
            # Search and pagination shape matches PlayerApiHandler.handleList
            q = (query.get('q', [''])[0] or '').strip()
            page = max(1, int(query.get('page', ['1'])[0] or 1))
            size = min(100, max(1, int(query.get('size', ['20'])[0] or 20)))
            with LOCK:
                rows = search_players(q) if q else sorted(PLAYERS, key=lambda p: p['lastLogin'], reverse=True)
                total = len(rows)
                start = (page - 1) * size
                page_rows = [player_entry(p) for p in rows[start:start + size]]
            self._json({'players': page_rows, 'total': total, 'page': page,
                        'size': size, 'totalPages': (total + size - 1) // size})
        elif path == '/api/antibot/stats':
            # The panel counts bans from the list below, which drops expired
            # entries; this raw size matches the real stats endpoint
            with LOCK:
                self._json({'enabled': ANTIBOT_ENABLED, 'banCount': len(BANS)})
        elif path == '/api/antibot/bans':
            # Expired bans are dropped here, like IpBanManager.getBannedIps
            with LOCK:
                now = time.time()
                rows = [{'ip': ip, 'remainingMs': max(0, int((b['exp'] - now) * 1000)),
                         'source': b['source'], 'reason': b['reason']}
                        for ip, b in sorted(BANS.items()) if b['exp'] > now]
            self._json(rows)
        else:
            super().do_GET()

    # ── PUT (premium toggles) ────────────────────────────────────────
    def do_PUT(self):
        m = re.fullmatch(r'/api/players/([^/]+)/(premium|cracked)', urllib.parse.urlparse(self.path).path)
        if not m:
            self._json({'error': 'Not found'}, 404)
            return
        name, target = urllib.parse.unquote(m.group(1)), m.group(2) == 'premium'
        with LOCK:
            p = find_player(name)
            if p is None:
                self._json({'error': 'Player not found'}, 404)
                return
            p['premium'] = target
            if target:
                # Real flow resolves the Mojang UUID; the mock just mints one
                p['uuid'] = p['uuid'] or uuidlib.uuid5(uuidlib.NAMESPACE_DNS, p['name']).hex
            else:
                p['uuid'] = None
            self._json({'success': True, 'name': p['name'], 'premium': target})

    # ── POST (manual ban, token rotation) ────────────────────────────
    def do_POST(self):
        path = urllib.parse.urlparse(self.path).path
        if path == '/api/token/rotate':
            # Mirrors the panel contract: the new token is returned once
            self._json({'state': 'success', 'success': True,
                        'token': uuidlib.uuid4().hex + uuidlib.uuid4().hex})
            return
        if path != '/api/antibot/ban':
            self._json({'error': 'Not found'}, 404)
            return
        body = self._read_body()
        ip, duration = body.get('ip'), body.get('duration')
        if not isinstance(ip, str) or not ip:
            self._json({'error': "Missing or invalid 'ip' field (string expected)"}, 400)
            return
        try:
            duration = int(duration)
        except (TypeError, ValueError):
            duration = 300
        # Same ceiling as AntiBotApiHandler.MAX_BAN_DURATION_SECONDS (30 days)
        if not 1 <= duration <= 2592000:
            self._json({'error': 'duration must be between 1 and 2592000 seconds'}, 400)
            return
        with LOCK:
            BANS[ip] = {'exp': time.time() + duration, 'source': 'panel',
                        'reason': body.get('reason') or ''}
        self._json({'state': 'success', 'success': True, 'ip': ip,
                    'durationMs': duration * 1000, 'source': 'panel'})

    # ── DELETE (player row / unban) ──────────────────────────────────
    def do_DELETE(self):
        path = urllib.parse.urlparse(self.path).path
        m = re.fullmatch(r'/api/players/([^/]+)', path)
        if m:
            name = urllib.parse.unquote(m.group(1))
            with LOCK:
                p = find_player(name)
                if p is None:
                    self._json({'error': 'Player not found'}, 404)
                elif p['premium']:
                    # The real API refuses to delete a premium record
                    self._json({'error': 'Cannot delete premium players'}, 400)
                else:
                    PLAYERS.remove(p)
                    self._json({'success': True, 'name': p['name']})
            return
        m = re.fullmatch(r'/api/antibot/ban/(.+)', path)
        if m:
            ip = urllib.parse.unquote(m.group(1))
            with LOCK:
                if BANS.pop(ip, None) is None:
                    self._json({'error': 'IP not found in ban list'}, 404)
                else:
                    self._json({'success': True, 'ip': ip})
            return
        self._json({'error': 'Not found'}, 404)

    def log_message(self, format, *args):
        """Silence the request log; the panel's own output is what matters."""
        pass


if __name__ == '__main__':
    # Loopback only: this mock is for local previews and is not a service
    server = ThreadingHTTPServer(('127.0.0.1', 8888), Handler)
    print('Dev server: http://127.0.0.1:8888  (login with any token of 16+ characters)')
    server.serve_forever()
