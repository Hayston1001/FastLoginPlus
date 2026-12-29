"""
Local preview server for the web panel: the whole dashboard works without a
Minecraft server.

    python dev_web_server.py        # http://127.0.0.1:8888
    # log in with any token of 16+ characters

It serves the panel's static files and mocks every /api endpoint the dashboard
calls (status, online list, player CRUD, anti-bot bans, token rotation, language
packs), so toggling, deleting, banning and the refresh loop all behave instead
of showing the disconnect overlay.

The data deliberately covers the states the panel has to render honestly:
  * PendingDemo     - toggling always answers 202 pending ("not confirmed yet")
  * GhostPlayer     - the toggle succeeds but the kick fails
  * 127.0.0.1 / ::1 - trusted addresses, banning them is refused
  * Player01..14    - filler rows so pagination and search have work to do
  * cracked rows without a Mojang UUID, Bedrock (floodgate TRUE) and linked
    accounts, a NOT_MIGRATED account, and an IPv6 address

What it is not:
  * not a test double for the server contract: the real behaviour lives in the
    plugin, and a change here proves only how the page looks;
  * not shipped: the production panel has no demo mode and always calls the real
    API;
  * not persistent: state is in memory and a restart restores the starting data
    (POST /api/preview/reset restores it without a restart).

Responses carry `Cache-Control: no-store`, so panel edits show up on reload.
Paths are resolved relative to this file, so it works from any checkout:

    web/src/main/resources/web   -> static panel files
    core/src/main/resources      -> webui_<lang>.json packs
"""
import hashlib
import ipaddress
import json
import os
import re
import threading
import time
import unicodedata
import urllib.parse
import uuid as uuidlib
from http.server import ThreadingHTTPServer, SimpleHTTPRequestHandler

# Checkout root, so the panel and language packs are found from anywhere
ROOT = os.path.dirname(os.path.abspath(__file__))
WEB_DIR = os.path.join(ROOT, 'web', 'src', 'main', 'resources', 'web')
LANG_DIR = os.path.join(ROOT, 'core', 'src', 'main', 'resources')

# Mirrors the panel's `web.lang` default; change to 'zh' to preview Chinese
DEFAULT_LANG = 'en'

# Same limits as AntiBotApiHandler: 30 days, and a short operator note
MAX_BAN_SECONDS = 2_592_000
MAX_REASON_LENGTH = 200

# Addresses the anti-bot never bans, like the real TrustedIpSet
TRUSTED_IPS = {'127.0.0.1', '::1'}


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
# Built from the seed functions below and kept in memory: any change lives
# until the process exits or POST /api/preview/reset restores the seed.


def build_seed_players(now):
    """Seed profiles: `uuid` is the trimmed Mojang form (None when cracked)."""
    players = [
        # premium rows
        {'name': 'Hayston1001', 'uuid': '8667ba71b85a4004af54457a9734eed7', 'premium': True,
         'floodgate': 'FALSE', 'lastIp': '203.0.113.24', 'lastLogin': now - 720},
        {'name': 'Steve_Builds', 'uuid': '069a79f444e94726a5befca90e38aaf5', 'premium': True,
         'floodgate': 'FALSE', 'lastIp': '198.51.100.7', 'lastLogin': now - 5400},
        {'name': 'Notch_Clone', 'uuid': '853c80ef3c3749fdaa49938b674adae6', 'premium': True,
         'floodgate': 'FALSE', 'lastIp': '2001:db8:85a3::8a2e:370:7334', 'lastLogin': now - 187200},
        # cracked rows without a Mojang UUID
        {'name': 'Alex', 'uuid': None, 'premium': False,
         'floodgate': 'FALSE', 'lastIp': '10.0.0.5', 'lastLogin': now - 180},
        {'name': 'xX_Slayer_Xx', 'uuid': None, 'premium': False,
         'floodgate': 'FALSE', 'lastIp': '192.0.2.15', 'lastLogin': now - 1440},
        {'name': 'GhostPlayer', 'uuid': None, 'premium': False,
         'floodgate': 'FALSE', 'lastIp': '203.0.113.5', 'lastLogin': now - 360},
        # floodgate variants: Bedrock, linked, not migrated
        {'name': 'SteveBedrock', 'uuid': None, 'premium': False,
         'floodgate': 'TRUE', 'lastIp': None, 'lastLogin': now - 2160},
        {'name': 'MobileMiner99', 'uuid': None, 'premium': False,
         'floodgate': 'LINKED', 'lastIp': '203.0.113.140', 'lastLogin': now - 50400},
        {'name': 'LegacyUser', 'uuid': None, 'premium': False,
         'floodgate': 'NOT_MIGRATED', 'lastIp': '192.0.2.9', 'lastLogin': now - 432000},
        # toggling this one always answers 202 pending
        {'name': 'PendingDemo', 'uuid': None, 'premium': False,
         'floodgate': 'FALSE', 'lastIp': '192.0.2.77', 'lastLogin': now - 18000},
    ]
    # Filler rows so pagination and search have more than one page to work with
    for i in range(1, 15):
        players.append({
            'name': 'Player%02d' % i,
            'uuid': None,
            'premium': i % 3 == 0,
            'floodgate': 'FALSE',
            'lastIp': '198.51.100.%d' % (150 + i),
            'lastLogin': now - i * 21600,
        })
    return players


def build_seed_bans(now):
    """Seed bans: ip -> {'exp': epoch seconds, 'source': ..., 'reason': ...}."""
    return {
        '198.51.100.23': {'exp': now + 3600, 'source': 'auto', 'reason': 'rate-limit'},
        '203.0.113.61': {'exp': now + 86400, 'source': 'panel',
                         'reason': 'repeated login attempts'},
        '2001:db8:85a3::1': {'exp': now + 120, 'source': 'auto', 'reason': 'rate-limit'},
    }


# Names currently connected; their login type is read from the profiles above
SEED_ONLINE = ['Hayston1001', 'Steve_Builds', 'xX_Slayer_Xx', 'GhostPlayer',
               'SteveBedrock', 'LegacyUser']

LOCK = threading.Lock()
PLAYERS = build_seed_players(time.time())
BANS = build_seed_bans(time.time())
ONLINE = list(SEED_ONLINE)

# Reported by /api/antibot/stats; flipping it previews the "disabled" warnings
ANTIBOT_ENABLED = True

# Until a rotation happens any 16+ character token is accepted; afterwards only
# the new one is, so the panel's "old token stops working" flow can be previewed
ROTATED_TOKEN = None


def reset_state():
    """Restore the seed data; used by POST /api/preview/reset."""
    global PLAYERS, BANS, ONLINE, ROTATED_TOKEN
    now = time.time()
    PLAYERS = build_seed_players(now)
    BANS = build_seed_bans(now)
    ONLINE = list(SEED_ONLINE)
    ROTATED_TOKEN = None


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


def is_ip_literal(value):
    """True for a literal IP address; hostnames are refused like the real API."""
    try:
        ipaddress.ip_address(value)
        return True
    except ValueError:
        return False


def unwrap_address(value):
    """Normalize like InetAddress does: IPv4-mapped IPv6 counts as IPv4."""
    address = ipaddress.ip_address(value)
    if isinstance(address, ipaddress.IPv6Address) and address.ipv4_mapped:
        return address.ipv4_mapped
    return address


def is_trusted(value):
    """Compare addresses, so ::1 and ::ffff:127.0.0.1 are the loopback too."""
    if not is_ip_literal(value):
        return False
    address = unwrap_address(value)
    return any(address == unwrap_address(trusted) for trusted in TRUSTED_IPS)


def int_param(values, default, minimum, maximum):
    """Parse a query parameter like the real handler: bad input falls back."""
    raw = values[0] if values else None
    try:
        parsed = int(raw) if raw not in (None, '') else default
    except (TypeError, ValueError):
        parsed = default
    return max(minimum, min(maximum, parsed))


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

    def _authorized(self):
        """Any 16+ token passes until a rotation; then only the new one does."""
        header = self.headers.get('Authorization') or ''
        token = header[len('Bearer '):].strip() if header.startswith('Bearer ') else ''
        if not token or len(token) < 16 or token.lower().startswith('wrong'):
            return False
        return ROTATED_TOKEN is None or token == ROTATED_TOKEN

    def _fail(self, status, reason, error):
        """Failure body in the panel's result shape."""
        self._json({'state': 'failed', 'success': False, 'reason': reason, 'error': error}, status)

    def end_headers(self):
        """No caching anywhere: a preview must always show the current files."""
        self.send_header('Cache-Control', 'no-store')
        super().end_headers()

    # ── GET ──────────────────────────────────────────────────────────
    def do_GET(self):
        parsed = urllib.parse.urlparse(self.path)
        path, query = parsed.path, urllib.parse.parse_qs(parsed.query)

        # Static panel files need no token; only the API is guarded
        if not path.startswith('/api/'):
            super().do_GET()
            return

        if path == '/api/lang':
            # Match the panel's public language catalog, including local custom packs.
            codes = ['en', 'zh', 'zh_TW', 'ja', 'ko', 'es', 'pt_BR', 'ru', 'de', 'fr']
            for entry in sorted(os.scandir(LANG_DIR), key=lambda item: item.name):
                match = re.fullmatch(r'webui_([a-zA-Z0-9_-]+)\.json', entry.name)
                if match and entry.is_file(follow_symlinks=False) and match[1] not in codes:
                    codes.append(match[1])
            self._json({'default': DEFAULT_LANG, 'available': codes})
            return
        if path.startswith('/api/lang/'):
            lang = path.split('/')[-1]
            if not re.fullmatch(r'[a-zA-Z0-9_-]+', lang):
                self._json({'error': 'Invalid language code'}, 400)
                return
            filename = os.path.join(LANG_DIR, f'webui_{lang}.json')
            try:
                if os.path.islink(filename) or not os.path.isfile(filename):
                    raise FileNotFoundError(filename)
                with open(filename, 'rb') as f:
                    self._json(json.loads(f.read().decode('utf-8')))
            except (FileNotFoundError, ValueError):
                self._json({'error': 'Language not found: ' + lang}, 404)
            return

        if not self._authorized():
            self._json({'error': 'Unauthorized'}, 401)
            return

        if path == '/api/status':
            self._json({
                'version': '1.4.0-dev',
                # /api/status includes this tag only after the checker finds an update.
                'updateVersion': 'v1.4.1',
                'databaseType': 'SQLite',
                'antiBotEnabled': ANTIBOT_ENABLED,
                'scope': 'server',
                'onlinePlayers': len(ONLINE),
            })
        elif path == '/api/online':
            # Mirrors OnlineApiHandler: the login type comes from the stored
            # profile, so a mode toggle changes the online row too. A name with
            # no record still gets a placeholder profile from loadProfile (the
            # login flow needs that), so it stays listed as cracked without an
            # IP; only a failed lookup skips the row.
            rows = []
            with LOCK:
                for name in ONLINE:
                    p = find_player(name)
                    if p is None:
                        rows.append({'name': name, 'uuid': offline_uuid(name),
                                     'type': 'cracked', 'lastIp': '', 'lastLogin': None})
                        continue
                    if p['floodgate'] in ('TRUE', 'LINKED'):
                        kind = 'bedrock'
                    elif p['floodgate'] == 'NOT_MIGRATED':
                        kind = 'unknown'
                    else:
                        kind = 'premium' if p['premium'] else 'cracked'
                    display = str(uuidlib.UUID(p['uuid'])) if p['uuid'] else offline_uuid(p['name'])
                    rows.append({'name': p['name'], 'uuid': display, 'type': kind,
                                 'lastIp': p['lastIp'], 'lastLogin': iso(p['lastLogin'])})
            self._json(rows)
        elif path == '/api/players':
            # Search and pagination shape matches PlayerApiHandler.handleList
            q = (query.get('q', [''])[0] or '').strip()
            page = int_param(query.get('page'), 1, 1, 10 ** 9)
            size = int_param(query.get('size'), 20, 1, 100)
            with LOCK:
                rows = search_players(q) if q else sorted(PLAYERS, key=lambda p: p['lastLogin'], reverse=True)
                total = len(rows)
                start = (page - 1) * size
                page_rows = [player_entry(p) for p in rows[start:start + size]]
            # An empty database reports zero pages, like the real handler
            self._json({'players': page_rows, 'total': total, 'page': page,
                        'size': size, 'totalPages': (total + size - 1) // size})
        elif path.startswith('/api/players/'):
            name = urllib.parse.unquote(path[len('/api/players/'):]).strip()
            with LOCK:
                p = find_player(name)
                if p is None:
                    self._json({'error': 'Player not found'}, 404)
                else:
                    self._json(player_entry(p))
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
                         'expiresAtMs': int(b['exp'] * 1000),
                         'source': b['source'], 'reason': b['reason']}
                        for ip, b in sorted(BANS.items()) if b['exp'] > now]
            self._json(rows)
        else:
            self._json({'error': 'Not found'}, 404)

    # ── PUT (premium toggles) ────────────────────────────────────────
    def do_PUT(self):
        m = re.fullmatch(r'/api/players/([^/]+)/(premium|cracked)',
                         urllib.parse.urlparse(self.path).path)
        if not m:
            self._json({'error': 'Not found'}, 404)
            return
        if not self._authorized():
            self._json({'error': 'Unauthorized'}, 401)
            return
        name, target = urllib.parse.unquote(m.group(1)).strip(), m.group(2) == 'premium'
        with LOCK:
            p = find_player(name)
            if p is None:
                self._json({'name': name, 'premium': target, 'state': 'failed',
                            'success': False, 'reason': 'not-found',
                            'error': 'Player not found'}, 404)
                return
            if p['name'] == 'PendingDemo':
                # Always queued but never confirmed, to preview the "pending"
                # warnings instead of a success
                self._json({'name': p['name'], 'premium': target, 'state': 'pending',
                            'success': False, 'reason': 'relay-unconfirmed',
                            'retryable': True}, 202)
                return
            if p['premium'] == target:
                self._json({'name': p['name'], 'premium': target, 'state': 'noop',
                            'success': True, 'kick': 'not-applicable'})
                return
            p['premium'] = target
            if target:
                # Real flow resolves the Mojang UUID; the mock just mints one
                p['uuid'] = p['uuid'] or uuidlib.uuid5(uuidlib.NAMESPACE_DNS, p['name']).hex
            else:
                p['uuid'] = None
            is_online = p['name'] in ONLINE
            kick = 'scheduled' if is_online else 'not-online'
            if is_online and p['name'].startswith('Ghost'):
                # Saved, but the kick fails: the panel has to warn, not cheer
                kick = 'failed'
            self._json({'name': p['name'], 'premium': target, 'state': 'success',
                        'success': True, 'kick': kick})

    # ── POST (preview reset, token rotation, manual ban) ─────────────
    def do_POST(self):
        global ROTATED_TOKEN
        path = urllib.parse.urlparse(self.path).path

        if path == '/api/preview/reset':
            # Preview-only helper: back to the seed data without a restart
            if not self._authorized():
                self._json({'error': 'Unauthorized'}, 401)
                return
            with LOCK:
                reset_state()
            self._json({'state': 'success', 'success': True})
            return

        if path == '/api/token/rotate':
            if not self._authorized():
                self._json({'error': 'Unauthorized'}, 401)
                return
            # Mirrors the panel contract: the new token is returned once and the
            # old one stops working
            with LOCK:
                ROTATED_TOKEN = uuidlib.uuid4().hex + uuidlib.uuid4().hex
                token = ROTATED_TOKEN
            self._json({'state': 'success', 'success': True, 'token': token})
            return

        if path != '/api/antibot/ban':
            self._json({'error': 'Not found'}, 404)
            return
        if not self._authorized():
            self._json({'error': 'Unauthorized'}, 401)
            return

        body = self._read_body()
        ip = body.get('ip')
        if not isinstance(ip, str) or not ip.strip():
            self._fail(400, 'invalid', "Missing or invalid 'ip' field (string expected)")
            return
        ip = ip.strip()
        if not is_ip_literal(ip):
            self._fail(400, 'invalid', 'Invalid IP address (literal IP required)')
            return
        if is_trusted(ip):
            # A trusted address bypasses bans entirely, so recording one would
            # show a ban that blocks nothing
            self._fail(400, 'trusted',
                       'IP is in the anti-bot trusted list; remove it there before banning')
            return

        duration = body.get('duration')
        if duration is None:
            duration = 300
        if isinstance(duration, bool) or not isinstance(duration, (int, float)):
            self._fail(400, 'invalid', "Invalid 'duration' field (number expected)")
            return
        duration = int(duration)
        # Same ceiling as AntiBotApiHandler.MAX_BAN_DURATION_SECONDS (30 days)
        if not 1 <= duration <= MAX_BAN_SECONDS:
            self._fail(400, 'invalid',
                       'duration must be between 1 and %d seconds' % MAX_BAN_SECONDS)
            return

        reason = body.get('reason')
        if reason is None:
            reason = ''
        if not isinstance(reason, str):
            self._fail(400, 'invalid', "Invalid 'reason' field (string expected)")
            return
        # Control and format characters are stripped and the note is capped,
        # matching the API's [\p{Cc}\p{Cf}] cleanup
        reason = ''.join(ch for ch in reason
                         if unicodedata.category(ch) not in ('Cc', 'Cf')).strip()
        if len(reason) > MAX_REASON_LENGTH:
            self._fail(400, 'invalid',
                       'reason must be at most %d characters' % MAX_REASON_LENGTH)
            return

        with LOCK:
            BANS[ip] = {'exp': time.time() + duration, 'source': 'panel', 'reason': reason}
        self._json({'state': 'success', 'success': True, 'ip': ip,
                    'durationMs': duration * 1000, 'source': 'panel', 'reason': reason})

    # ── DELETE (player row / unban) ──────────────────────────────────
    def do_DELETE(self):
        path = urllib.parse.urlparse(self.path).path
        if not self._authorized():
            self._json({'error': 'Unauthorized'}, 401)
            return
        m = re.fullmatch(r'/api/players/([^/]+)', path)
        if m:
            name = urllib.parse.unquote(m.group(1)).strip()
            with LOCK:
                p = find_player(name)
                if p is None:
                    self._json({'error': 'Player not found'}, 404)
                elif p['premium']:
                    # The real API refuses to delete a premium record
                    self._json({'error': 'Cannot delete premium players'}, 400)
                else:
                    PLAYERS.remove(p)
                    # Deleting a record never disconnects a player: the online
                    # list keeps showing them from the offline profile
                    self._json({'success': True, 'name': p['name']})
            return
        m = re.fullmatch(r'/api/antibot/ban/(.+)', path)
        if m:
            ip = urllib.parse.unquote(m.group(1)).strip()
            if not is_ip_literal(ip):
                self._fail(400, 'invalid', 'Invalid IP address (literal IP required)')
                return
            with LOCK:
                if BANS.pop(ip, None) is None:
                    self._fail(404, 'not-found', 'IP not found in ban list')
                else:
                    self._json({'state': 'success', 'success': True, 'ip': ip})
            return
        self._json({'error': 'Not found'}, 404)

    def log_message(self, format, *args):
        """Silence the request log; the panel's own output is what matters."""
        pass


if __name__ == '__main__':
    # Loopback only: this mock is for local previews and is not a service
    server = ThreadingHTTPServer(('127.0.0.1', 8888), Handler)
    print('Dev server: http://127.0.0.1:8888  (login with any token of 16+ characters)')
    print('  wrong... tokens answer 401; after a rotation only the new token works')
    print('  PendingDemo always answers pending; GhostPlayer saves but fails to kick')
    print('  banning 127.0.0.1 or ::1 is refused (trusted addresses)')
    print('  deleting a record never disconnects an online player')
    print('  restore the seed data: POST /api/preview/reset')
    print('State is in memory and resets on restart. Ctrl+C stops the server.')
    server.serve_forever()
