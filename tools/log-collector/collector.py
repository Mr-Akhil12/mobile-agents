#!/usr/bin/env python3
"""Local Agents log collector: receives the app's diagnostic events and keeps them in SQLite on this machine.

Standard library only, so there is nothing to install.

    python collector.py serve                 # listens on 127.0.0.1:8787; prints the upload token on first run
    python collector.py tail -n 40            # newest events, oldest first
    python collector.py tail --kind turn.end --since 2h
    python collector.py sql "select kind, count(*) from events group by kind"
    python collector.py token                 # print the upload token again

The phone reaches it through Tailscale: `tailscale serve --bg 8787` publishes https://<this-pc>.<tailnet>.ts.net
to the tailnet only, so there is no open port and the app's HTTPS-only rule holds.
"""
import argparse, gzip, hmac, json, os, secrets, sqlite3, sys, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

DATA = Path(os.environ.get("LOCAL_AGENTS_LOGS", Path.home() / "AI" / "agent-logs"))
DB, TOKEN = DATA / "events.db", DATA / "token"
MAX_BODY = 4 * 1024 * 1024          # compressed request size
MAX_EVENTS = 5000                   # per request
FIELDS = ("id", "ts", "device", "app_version", "session", "turn", "kind", "level", "msg")

def connect():
    DATA.mkdir(parents=True, exist_ok=True)
    db = sqlite3.connect(DB, timeout=10, isolation_level=None)
    db.execute("pragma journal_mode=wal")
    db.execute("""create table if not exists events (id text primary key, ts integer not null, received integer not null,
        device text, app_version text, session text, turn text, kind text not null, level text, msg text, data text)""")
    db.execute("create index if not exists events_ts on events(ts)")
    db.execute("create index if not exists events_kind on events(kind, ts)")
    return db

def token():
    DATA.mkdir(parents=True, exist_ok=True)
    if not TOKEN.exists():
        TOKEN.write_text(secrets.token_urlsafe(32))
        try: os.chmod(TOKEN, 0o600)
        except OSError: pass
    return TOKEN.read_text().strip()

def clean(e):
    """One event dict from the app -> a row, or None if it is malformed."""
    if not isinstance(e, dict) or not isinstance(e.get("id"), str) or not isinstance(e.get("ts"), int) or not isinstance(e.get("kind"), str):
        return None
    row = [str(e.get(f))[:20000] if e.get(f) is not None and f != "ts" else e.get(f) for f in FIELDS]
    data = e.get("data")
    return row + [json.dumps(data, ensure_ascii=False)[:200000] if data is not None else None]

class Handler(BaseHTTPRequestHandler):
    server_version = "LocalAgentsLogs/1"
    def _reply(self, code, body):
        raw = json.dumps(body).encode()
        self.send_response(code); self.send_header("Content-Type", "application/json"); self.send_header("Content-Length", str(len(raw)))
        self.end_headers(); self.wfile.write(raw)
    def _authorized(self):
        got = self.headers.get("Authorization", "")
        return hmac.compare_digest(got.encode(), f"Bearer {self.server.token}".encode())
    def do_GET(self):
        if self.path != "/v1/ping": return self._reply(404, {"error": "not found"})
        if not self._authorized(): return self._reply(401, {"error": "bad token"})
        n = self.server.db().execute("select count(*) from events").fetchone()[0]
        self._reply(200, {"ok": True, "events": n})
    def do_POST(self):
        if self.path != "/v1/events": return self._reply(404, {"error": "not found"})
        if not self._authorized(): return self._reply(401, {"error": "bad token"})
        length = int(self.headers.get("Content-Length") or 0)
        if length <= 0 or length > MAX_BODY: return self._reply(413, {"error": "body too large or empty"})
        body = self.rfile.read(length)
        try:
            if self.headers.get("Content-Encoding") == "gzip": body = gzip.decompress(body)
            lines = [l for l in body.decode("utf-8").splitlines() if l.strip()]
            if len(lines) > MAX_EVENTS: return self._reply(413, {"error": "too many events"})
            rows = [r for r in (clean(json.loads(l)) for l in lines) if r]
        except Exception as e:
            return self._reply(400, {"error": f"unreadable batch: {type(e).__name__}"})
        now = int(time.time() * 1000)
        db = self.server.db()
        db.execute("begin")
        # Retries resend the same ids; "or ignore" keeps each event once.
        db.executemany("insert or ignore into events (id, ts, device, app_version, session, turn, kind, level, msg, data, received) "
                       "values (?,?,?,?,?,?,?,?,?,?,?)", [r + [now] for r in rows])
        db.execute("commit")
        self._reply(200, {"accepted": len(rows)})
    def log_message(self, fmt, *args):      # one line per request, without the token
        sys.stderr.write("%s %s\n" % (time.strftime("%H:%M:%S"), fmt % args))

class Server(ThreadingHTTPServer):
    daemon_threads = True
    def __init__(self, addr):
        super().__init__(addr, Handler)
        self.token = token(); self._local = __import__("threading").local()
        connect().close()
    def db(self):
        if not hasattr(self._local, "db"): self._local.db = connect()
        return self._local.db

def since_ms(text):
    units = {"s": 1, "m": 60, "h": 3600, "d": 86400}
    return int((time.time() - float(text[:-1]) * units[text[-1]]) * 1000) if text and text[-1] in units else 0

def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    s = sub.add_parser("serve"); s.add_argument("--host", default="127.0.0.1"); s.add_argument("--port", type=int, default=8787)
    t = sub.add_parser("tail"); t.add_argument("-n", type=int, default=50); t.add_argument("--kind"); t.add_argument("--since")
    t.add_argument("--turn"); t.add_argument("--level"); t.add_argument("--full", action="store_true", help="print the data payload too")
    q = sub.add_parser("sql"); q.add_argument("query")
    sub.add_parser("token")
    a = ap.parse_args()
    if a.cmd == "token": print(token()); return
    if a.cmd == "serve":
        srv = Server((a.host, a.port))
        print(f"listening on http://{a.host}:{a.port}  db={DB}", flush=True)
        print(f"upload token: {srv.token}", flush=True)
        srv.serve_forever(); return
    db = connect()
    if a.cmd == "sql":
        cur = db.execute(a.query)
        cols = [c[0] for c in cur.description or []]
        for r in cur: print(json.dumps(dict(zip(cols, r)), ensure_ascii=False))
        return
    where, args = ["1=1"], []
    if a.kind: where.append("kind like ?"); args.append(a.kind.replace("*", "%"))
    if a.since: where.append("ts >= ?"); args.append(since_ms(a.since))
    if a.turn: where.append("turn = ?"); args.append(a.turn)
    if a.level: where.append("level = ?"); args.append(a.level)
    rows = db.execute(f"select ts, level, kind, turn, msg, data from events where {' and '.join(where)} order by ts desc limit ?", args + [a.n]).fetchall()
    for ts, level, kind, turn, msg, data in reversed(rows):
        stamp = time.strftime("%m-%d %H:%M:%S", time.localtime(ts / 1000)) + ".%03d" % (ts % 1000)
        print(f"{stamp} {level or '-':5} {kind:22} {(turn or '')[:8]:8} {msg or ''}")
        if a.full and data: print("    " + data)

if __name__ == "__main__":
    main()
