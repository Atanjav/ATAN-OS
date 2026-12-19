#!/usr/bin/env python3
"""ATAN OS local API service. Standard-library only; bind to loopback by default."""
from __future__ import annotations

import base64
import hashlib
import hmac
import json
import os
import secrets
import sqlite3
import time
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlparse

ROOT = Path(__file__).resolve().parent
DB_PATH = Path(os.environ.get("ATAN_DB_PATH", ROOT / "data" / "atan.db"))
HOST = os.environ.get("ATAN_HOST", "127.0.0.1")
PORT = int(os.environ.get("ATAN_PORT", "8765"))
TOKEN_SECRET = os.environ.get("ATAN_TOKEN_SECRET", "")
TOKEN_TTL = 12 * 60 * 60
MAX_BODY = 16 * 1024
MAX_MESSAGE = 4000
STARTED_AT = int(time.time())

LOGIN_WINDOW_SECONDS = 300
LOGIN_MAX_ATTEMPTS = 8


def login_attempt_key(handler, username: str) -> str:
    # This API currently binds to loopback. Never trust a client-supplied
    # X-Forwarded-For header; add proxy IP allowlisting before proxy support.
    client_ip = handler.client_address[0]
    return client_ip + ":" + username[:64].lower()


def reserve_login_attempt(key: str) -> bool:
    """Atomically reserve one attempt so concurrent requests cannot bypass the limit."""
    now = int(time.time())
    cutoff = now - LOGIN_WINDOW_SECONDS
    with db() as c:
        c.execute("BEGIN IMMEDIATE")
        c.execute("DELETE FROM login_attempts WHERE attempted_at<?", (cutoff,))
        count = c.execute(
            "SELECT COUNT(*) FROM login_attempts WHERE attempt_key=? AND attempted_at>=?",
            (key, cutoff)
        ).fetchone()[0]
        if count >= LOGIN_MAX_ATTEMPTS:
            return True
        c.execute("INSERT INTO login_attempts(attempt_key,attempted_at) VALUES(?,?)",
                  (key, now))
    return False


def clear_login_failures(key: str) -> None:
    with db() as c:
        c.execute("DELETE FROM login_attempts WHERE attempt_key=?", (key,))




def db():
    DB_PATH.parent.mkdir(parents=True, exist_ok=True)
    conn = sqlite3.connect(DB_PATH, timeout=10)
    conn.row_factory = sqlite3.Row
    conn.execute("PRAGMA foreign_keys=ON")
    conn.execute("PRAGMA journal_mode=WAL")
    return conn


def initialize():
    with db() as c:
        c.executescript("""
        CREATE TABLE IF NOT EXISTS users(
          id INTEGER PRIMARY KEY, username TEXT UNIQUE NOT NULL,
          display_name TEXT NOT NULL, role TEXT NOT NULL CHECK(role IN ('owner','user')),
          salt BLOB NOT NULL, password_hash BLOB NOT NULL, created_at INTEGER NOT NULL
        );
        CREATE UNIQUE INDEX IF NOT EXISTS one_owner ON users(role) WHERE role='owner';
        CREATE TABLE IF NOT EXISTS messages(
          id INTEGER PRIMARY KEY, sender_id INTEGER NOT NULL REFERENCES users(id),
          recipient_id INTEGER NOT NULL REFERENCES users(id),
          body TEXT NOT NULL, created_at INTEGER NOT NULL,
          reply_to INTEGER REFERENCES messages(id)
        );
        CREATE INDEX IF NOT EXISTS messages_inbox ON messages(recipient_id, id);
        CREATE TABLE IF NOT EXISTS revoked_tokens(
          token_hash TEXT PRIMARY KEY, expires_at INTEGER NOT NULL
        );
        CREATE TABLE IF NOT EXISTS login_attempts(
          id INTEGER PRIMARY KEY, attempt_key TEXT NOT NULL, attempted_at INTEGER NOT NULL
        );
        CREATE INDEX IF NOT EXISTS login_attempts_key_time
          ON login_attempts(attempt_key,attempted_at);
        CREATE TABLE IF NOT EXISTS system_control(
          id INTEGER PRIMARY KEY CHECK(id=1),
          mode TEXT NOT NULL CHECK(mode IN ('active','maintenance')),
          reason TEXT NOT NULL DEFAULT '',
          updated_by INTEGER REFERENCES users(id),
          updated_at INTEGER NOT NULL
        );
        CREATE TABLE IF NOT EXISTS admin_audit(
          id INTEGER PRIMARY KEY,
          actor_id INTEGER REFERENCES users(id),
          action TEXT NOT NULL,
          details_json TEXT NOT NULL DEFAULT '{}',
          created_at INTEGER NOT NULL
        );
        CREATE TABLE IF NOT EXISTS account_controls(
          user_id INTEGER PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
          is_blocked INTEGER NOT NULL DEFAULT 0 CHECK(is_blocked IN (0,1)),
          reason TEXT NOT NULL DEFAULT '',
          updated_by INTEGER REFERENCES users(id),
          updated_at INTEGER NOT NULL
        );
        CREATE TABLE IF NOT EXISTS user_activity(
          id INTEGER PRIMARY KEY,
          user_id INTEGER REFERENCES users(id) ON DELETE SET NULL,
          event TEXT NOT NULL,
          created_at INTEGER NOT NULL
        );
        CREATE INDEX IF NOT EXISTS user_activity_recent ON user_activity(id DESC);
        CREATE TABLE IF NOT EXISTS user_presence(
          user_id INTEGER PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
          last_seen INTEGER NOT NULL DEFAULT 0
        );
        CREATE TABLE IF NOT EXISTS managed_services(
          service_id TEXT PRIMARY KEY, name TEXT NOT NULL, category TEXT NOT NULL,
          details TEXT NOT NULL DEFAULT '', last_seen INTEGER NOT NULL DEFAULT 0,
          updated_at INTEGER NOT NULL
        );
        CREATE TABLE IF NOT EXISTS user_requests(
          id INTEGER PRIMARY KEY, user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
          title TEXT NOT NULL, category TEXT NOT NULL, body TEXT NOT NULL,
          status TEXT NOT NULL DEFAULT 'open'
            CHECK(status IN ('open','reviewing','approved','rejected','completed')),
          owner_note TEXT NOT NULL DEFAULT '', reviewed_by INTEGER REFERENCES users(id),
          created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL
        );
        CREATE INDEX IF NOT EXISTS user_requests_recent ON user_requests(id DESC);
        CREATE INDEX IF NOT EXISTS managed_services_seen ON managed_services(last_seen DESC);
        INSERT OR IGNORE INTO system_control(id,mode,reason,updated_by,updated_at)
          VALUES(1,'active','',NULL,strftime('%s','now'));
        """)
        service_catalog = [
            ("ATS-001", "ATAN Service", "runtime"),
            ("ATS-002", "ATAN Server", "server"),
            ("ATS-003", "ATAN Kernel / QEMU", "kernel"),
            ("ATS-004", "Accounts & Sessions", "accounts"),
            ("ATS-005", "System Updates", "updates"),
            ("ATS-006", "Communications", "communications"),
            ("ATS-007", "Protection Center", "security"),
        ]
        with db() as c:
            now = int(time.time())
            c.executemany(
                "INSERT OR IGNORE INTO managed_services(service_id,name,category,details,last_seen,updated_at) "
                "VALUES(?,?,?,'لم يرسل الوكيل إشارة تحقق بعد',0,?)",
                [(sid, name, category, now) for sid, name, category in service_catalog]
            )


def report_service_state(service_id: str, details: str, online: bool = True):
    """Internal device-agent heartbeat; never mark a service online from the dashboard UI."""
    if not DB_PATH.exists():
        return False
    now = int(time.time())
    with db() as c:
        cur = c.execute(
            "UPDATE managed_services SET details=?,last_seen=?,updated_at=? WHERE service_id=?",
            (str(details)[:240], now if online else 0, now, service_id)
        )
    return cur.rowcount > 0


def get_system_control():
    with db() as c:
        row = c.execute(
            "SELECT mode,reason,updated_by,updated_at FROM system_control WHERE id=1"
        ).fetchone()
    return dict(row) if row else {
        "mode": "active", "reason": "", "updated_by": None, "updated_at": int(time.time())
    }


def write_admin_audit(actor_id, action: str, details: dict):
    with db() as c:
        c.execute(
            "INSERT INTO admin_audit(actor_id,action,details_json,created_at) VALUES(?,?,?,?)",
            (actor_id, action, json.dumps(details, ensure_ascii=False), int(time.time()))
        )


def password_hash(password: str, salt: bytes) -> bytes:
    return hashlib.scrypt(password.encode("utf-8"), salt=salt, n=2**14, r=8, p=1, dklen=32)


def issue_token(user):
    if not TOKEN_SECRET:
        raise RuntimeError("ATAN_TOKEN_SECRET must be set before starting the API")
    now = int(time.time())
    payload = json.dumps({"sub": user["id"], "role": user["role"], "iat": now,
                          "exp": now + TOKEN_TTL}, separators=(",", ":")).encode()
    body = base64.urlsafe_b64encode(payload).rstrip(b"=")
    sig = hmac.new(TOKEN_SECRET.encode(), body, hashlib.sha256).digest()
    return (body + b"." + base64.urlsafe_b64encode(sig).rstrip(b"=")).decode()


def verify_token(token):
    try:
        body, signature = token.encode().split(b".", 1)
        expected = hmac.new(TOKEN_SECRET.encode(), body, hashlib.sha256).digest()
        supplied = base64.urlsafe_b64decode(signature + b"=" * (-len(signature) % 4))
        if not hmac.compare_digest(expected, supplied):
            return None
        payload = base64.urlsafe_b64decode(body + b"=" * (-len(body) % 4))
        data = json.loads(payload)
        if int(data["exp"]) < int(time.time()):
            return None
        token_hash = hashlib.sha256(token.encode("utf-8")).hexdigest()
        with db() as c:
            revoked = c.execute("SELECT 1 FROM revoked_tokens WHERE token_hash=? AND expires_at>=?",
                                (token_hash, int(time.time()))).fetchone()
            if revoked:
                return None
            user = c.execute("SELECT id,username,display_name,role FROM users WHERE id=?",
                             (int(data["sub"]),)).fetchone()
            if user and user["role"] != "owner":
                control = c.execute("SELECT is_blocked FROM account_controls WHERE user_id=?",
                                    (user["id"],)).fetchone()
                if control and control["is_blocked"]:
                    return None
        if not user or user["role"] != data["role"]:
            return None
        return dict(user)
    except (ValueError, KeyError, TypeError, json.JSONDecodeError):
        return None


class Handler(BaseHTTPRequestHandler):
    server_version = "ATAN-OS-API/0.1"

    def log_message(self, fmt, *args):
        print("%s - %s" % (self.address_string(), fmt % args))

    def send_json(self, code, payload):
        raw = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header("Strict-Transport-Security", "max-age=31536000")
        self.end_headers()
        self.wfile.write(raw)

    def read_json(self):
        try:
            size = int(self.headers.get("Content-Length", "0"))
            if size < 1 or size > MAX_BODY:
                raise ValueError("حجم الطلب غير صالح")
            value = json.loads(self.rfile.read(size))
            if not isinstance(value, dict):
                raise ValueError("يجب إرسال كائن JSON")
            return value
        except (ValueError, json.JSONDecodeError):
            self.send_json(400, {"error": "invalid_request", "message": "بيانات JSON غير صالحة أو كبيرة"})
            return None

    def current_user(self):
        header = self.headers.get("Authorization", "")
        if not header.startswith("Bearer "):
            return None
        return verify_token(header[7:].strip())

    def require_user(self):
        user = self.current_user()
        if not user:
            self.send_json(401, {"error": "unauthorized", "message": "يلزم تسجيل الدخول"})
            return None
        control = get_system_control()
        if control["mode"] == "maintenance" and user["role"] != "owner":
            self.send_json(503, {
                "error": "system_maintenance",
                "message": "النظام في وضع الصيانة. الحسابات محفوظة وسيعود الدخول عند استئناف التشغيل."
            })
            return None
        return user

    def do_GET(self):
        path = urlparse(self.path).path
        if path == "/api/status":
            control = get_system_control()
            self.send_json(200, {
                "system": "ATAN OS", "service": "api",
                "status": "maintenance" if control["mode"] == "maintenance" else "running",
                "mode": control["mode"], "user_login_enabled": control["mode"] == "active",
                "reason": control["reason"], "api_version": "v1", "database": "sqlite"
            })
            return
        if path == "/api/v1/admin/overview":
            user = self.require_user()
            if not user:
                return
            if user["role"] != "owner":
                self.send_json(403, {"error": "owner_only"})
                return
            control = get_system_control()
            with db() as c:
                user_count = c.execute("SELECT COUNT(*) FROM users").fetchone()[0]
                revoked_tokens = c.execute(
                    "SELECT COUNT(*) FROM revoked_tokens WHERE expires_at>=?", (int(time.time()),)
                ).fetchone()[0]
                audit_count = c.execute("SELECT COUNT(*) FROM admin_audit").fetchone()[0]
                service_rows = c.execute(
                    "SELECT service_id,name,category,details,last_seen,updated_at "
                    "FROM managed_services ORDER BY service_id"
                ).fetchall()
            now = int(time.time())
            services = []
            for row in service_rows:
                item = dict(row)
                item["status"] = ("online" if item["last_seen"] and now - item["last_seen"] <= 45
                                  else "offline" if item["last_seen"] else "not_reported")
                services.append(item)
            self.send_json(200, {
                "system": "ATAN OS", "server": "ATAN Server",
                "server_process": "running", "mode": control["mode"],
                "user_login_enabled": control["mode"] == "active",
                "maintenance_reason": control["reason"],
                "updated_at": control["updated_at"],
                "uptime_seconds": max(0, int(time.time()) - STARTED_AT),
                "database": "sqlite", "user_count": user_count,
                "revoked_tokens": revoked_tokens, "audit_entries": audit_count,
                "managed_services": services,
                "monitoring": "heartbeat-based",
                "note": "لا تظهر الخدمة متصلة إلا بعد إشارة تحقق حديثة من وكيلها."
            })
            return
        if path == "/api/v1/admin/config":
            user = self.require_user()
            if not user:
                return
            if user["role"] != "owner":
                self.send_json(403, {"error": "owner_only"})
                return
            self.send_json(200, {
                "api": {"bind_host": HOST, "port": PORT, "transport": "HTTP loopback only"},
                "database": {"engine": "SQLite", "journal_mode": "WAL", "foreign_keys": True},
                "security": {
                    "token_ttl_seconds": TOKEN_TTL,
                    "password_hash": "scrypt",
                    "login_max_attempts": LOGIN_MAX_ATTEMPTS,
                    "login_window_seconds": LOGIN_WINDOW_SECONDS,
                    "login_rate_limit_storage": "sqlite_persistent",
                    "max_request_body_bytes": MAX_BODY
                },
                "monitoring": {
                    "managed_service_online_seconds": 45,
                    "user_presence_online_seconds": 90,
                    "audit_entries_returned": 100
                },
                "network_exposure": "API داخلي على loopback فقط؛ الوصول عبر بوابة HTTPS محلية مثبتة الشهادة."
            })
            return
        if path == "/api/v1/admin/connections":
            user = self.require_user()
            if not user:
                return
            if user["role"] != "owner":
                self.send_json(403, {"error": "owner_only"})
                return
            with db() as c:
                rows = c.execute(
                    "SELECT a.id,u.username,a.event,a.created_at FROM user_activity a "
                    "LEFT JOIN users u ON u.id=a.user_id ORDER BY a.id DESC LIMIT 100"
                ).fetchall()
                presence_rows = c.execute(
                    "SELECT u.username,u.display_name,p.last_seen FROM user_presence p "
                    "JOIN users u ON u.id=p.user_id WHERE p.last_seen>=? ORDER BY p.last_seen DESC",
                    (int(time.time()) - 90,)
                ).fetchall()
            self.send_json(200, {"events": [dict(row) for row in rows],
                                 "online_users": [dict(row) for row in presence_rows],
                                 "presence_window_seconds": 90,
                                 "privacy": "الحضور يرسل فقط أثناء استخدام التطبيق. لا يتم جمع الموقع الدقيق أو محتوى الجهاز أو عنوان IP."})
            return
        if path == "/api/v1/admin/audit":
            user = self.require_user()
            if not user:
                return
            if user["role"] != "owner":
                self.send_json(403, {"error": "owner_only"})
                return
            with db() as c:
                rows = c.execute(
                    "SELECT a.id,u.username AS actor,a.action,a.details_json,a.created_at "
                    "FROM admin_audit a LEFT JOIN users u ON u.id=a.actor_id "
                    "ORDER BY a.id DESC LIMIT 100"
                ).fetchall()
            entries = []
            for row in rows:
                item = dict(row)
                item["details"] = json.loads(item.pop("details_json"))
                entries.append(item)
            self.send_json(200, {"entries": entries})
            return
        if path == "/api/v1/admin/services":
            user = self.require_user()
            if not user:
                return
            if user["role"] != "owner":
                self.send_json(403, {"error": "owner_only"})
                return
            with db() as c:
                rows = c.execute(
                    "SELECT service_id,name,category,details,last_seen,updated_at "
                    "FROM managed_services ORDER BY service_id"
                ).fetchall()
            now = int(time.time())
            services = []
            for row in rows:
                item = dict(row)
                item["status"] = ("online" if item["last_seen"] and now - item["last_seen"] <= 45
                                  else "offline" if item["last_seen"] else "not_reported")
                services.append(item)
            self.send_json(200, {"services": services, "online_window_seconds": 45})
            return
        if path == "/api/v1/requests":
            user = self.require_user()
            if not user:
                return
            with db() as c:
                if user["role"] == "owner":
                    rows = c.execute(
                        "SELECT r.id,u.username,r.title,r.category,r.body,r.status,r.owner_note,"
                        "r.created_at,r.updated_at FROM user_requests r "
                        "JOIN users u ON u.id=r.user_id ORDER BY r.id DESC LIMIT 200"
                    ).fetchall()
                else:
                    rows = c.execute(
                        "SELECT r.id,u.username,r.title,r.category,r.body,r.status,r.owner_note,"
                        "r.created_at,r.updated_at FROM user_requests r "
                        "JOIN users u ON u.id=r.user_id WHERE r.user_id=? "
                        "ORDER BY r.id DESC LIMIT 100", (user["id"],)
                    ).fetchall()
            self.send_json(200, {"requests": [dict(row) for row in rows]})
            return
        if path == "/api/v1/setup-status":
            with db() as c:
                owner_exists = c.execute("SELECT 1 FROM users WHERE role='owner' LIMIT 1").fetchone() is not None
                user_count = c.execute("SELECT COUNT(*) FROM users").fetchone()[0]
            self.send_json(200, {"system": "ATAN OS", "setup_required": not owner_exists,
                                 "owner_exists": owner_exists, "user_count": user_count})
            return
        if path == "/api/v1/me":
            user = self.require_user()
            if user:
                self.send_json(200, {"user": user})
            return
        if path == "/api/v1/users":
            user = self.require_user()
            if not user:
                return
            if user["role"] != "owner":
                self.send_json(403, {"error": "owner_only"})
                return
            with db() as c:
                rows = c.execute(
                    "SELECT u.id,u.username,u.display_name,u.role,u.created_at,"
                    "COALESCE(ac.is_blocked,0) AS is_blocked,COALESCE(ac.reason,'') AS block_reason "
                    "FROM users u LEFT JOIN account_controls ac ON ac.user_id=u.id ORDER BY u.id"
                ).fetchall()
            self.send_json(200, {"users": [dict(row) for row in rows]})
            return
        if path == "/api/v1/messages":
            user = self.require_user()
            if not user:
                return
            with db() as c:
                rows = c.execute("""
                  SELECT m.id,m.body,m.created_at,m.reply_to,
                         s.username AS sender,r.username AS recipient
                  FROM messages m JOIN users s ON s.id=m.sender_id
                  JOIN users r ON r.id=m.recipient_id
                  WHERE m.recipient_id=? OR m.sender_id=? ORDER BY m.id DESC LIMIT 100
                """, (user["id"], user["id"])).fetchall()
            self.send_json(200, {"messages": [dict(row) for row in reversed(rows)]})
            return
        self.send_json(404, {"error": "not_found"})

    def do_DELETE(self):
        path = urlparse(self.path).path
        prefix = "/api/v1/users/"
        if not path.startswith(prefix) or len(path) <= len(prefix):
            self.send_json(404, {"error": "not_found"})
            return
        user = self.require_user()
        if not user:
            return
        from urllib.parse import unquote
        target_name = unquote(path[len(prefix):]).strip().lower()
        with db() as c:
            target = c.execute("SELECT id,username,role FROM users WHERE username=?",
                               (target_name,)).fetchone()
            if not target:
                self.send_json(404, {"error": "user_not_found"})
                return
            is_self = int(target["id"]) == int(user["id"])
            if target["role"] == "owner":
                self.send_json(403, {"error": "owner_account_protected",
                                     "message": "لا يمكن حذف حساب المالك الرئيسي من واجهة المستخدم."})
                return
            if user["role"] != "owner" and not is_self:
                self.send_json(403, {"error": "forbidden"})
                return
            c.execute("DELETE FROM messages WHERE sender_id=? OR recipient_id=?",
                      (target["id"], target["id"]))
            c.execute("DELETE FROM users WHERE id=?", (target["id"],))
        if user["role"] == "owner":
            write_admin_audit(user["id"], "user_deleted", {"username": target_name})
        self.send_json(200, {"status": "account_deleted", "username": target_name})

    def do_POST(self):
        path = urlparse(self.path).path
        data = self.read_json()
        if data is None:
            return
        if path == "/api/v1/bootstrap-owner":
            attempt_key = login_attempt_key(self, "__owner_bootstrap__")
            if reserve_login_attempt(attempt_key):
                self.send_json(429, {"error": "too_many_attempts",
                                     "message": "تم إيقاف إعداد المالك مؤقتاً. حاول بعد خمس دقائق."})
                return
            key = os.environ.get("ATAN_OWNER_BOOTSTRAP_KEY", "")
            supplied = str(data.get("bootstrap_key", ""))
            username = str(data.get("username", "owner")).strip().lower()
            password = str(data.get("password", ""))
            display = str(data.get("display_name", "مالك ATAN"))
            if not key or not hmac.compare_digest(key, supplied):
                self.send_json(403, {"error": "bootstrap_denied"})
                return
            if not username or len(username) > 32 or len(password) < 12 or len(password) > 256:
                self.send_json(400, {"error": "weak_credentials", "message": "اسم صالح وكلمة مرور من 12 محرفاً على الأقل مطلوبة"})
                return
            salt = secrets.token_bytes(16)
            try:
                with db() as c:
                    if c.execute("SELECT 1 FROM users WHERE role='owner'").fetchone():
                        self.send_json(409, {"error": "owner_already_exists"})
                        return
                    cur = c.execute("INSERT INTO users(username,display_name,role,salt,password_hash,created_at) VALUES(?,?,?,?,?,?)",
                                    (username, display[:80], "owner", salt, password_hash(password, salt), int(time.time())))
                    user = c.execute("SELECT id,username,display_name,role FROM users WHERE id=?", (cur.lastrowid,)).fetchone()
                clear_login_failures(attempt_key)
                self.send_json(201, {"user": dict(user), "token": issue_token(user)})
            except sqlite3.IntegrityError:
                self.send_json(409, {"error": "username_exists"})
            return
        if path == "/api/v1/login":
            username = str(data.get("username", "")).strip().lower()
            password = str(data.get("password", ""))
            if not username or len(username) > 32 or len(password) > 256:
                self.send_json(400, {"error": "invalid_credentials_format"})
                return
            attempt_key = login_attempt_key(self, username)
            if reserve_login_attempt(attempt_key):
                self.send_json(429, {"error": "too_many_attempts",
                                     "message": "تم إيقاف محاولات الدخول مؤقتاً. حاول بعد خمس دقائق."})
                return
            with db() as c:
                row = c.execute("SELECT * FROM users WHERE username=?", (username,)).fetchone()
            if not row or not hmac.compare_digest(password_hash(password, row["salt"]), row["password_hash"]):
                self.send_json(401, {"error": "invalid_credentials"})
                return
            clear_login_failures(attempt_key)
            control = get_system_control()
            if control["mode"] == "maintenance" and row["role"] != "owner":
                self.send_json(503, {
                    "error": "system_maintenance",
                    "message": "تسجيل دخول المستخدمين متوقف مؤقتاً للصيانة. الحساب لم يُحذف."
                })
                return
            with db() as c:
                account_control = c.execute(
                    "SELECT is_blocked,reason FROM account_controls WHERE user_id=?", (row["id"],)
                ).fetchone()
            if row["role"] != "owner" and account_control and account_control["is_blocked"]:
                self.send_json(403, {"error": "account_blocked",
                                     "message": account_control["reason"] or "تم تقييد هذا الحساب من قبل المالك."})
                return
            user = {"id": row["id"], "username": row["username"],
                    "display_name": row["display_name"], "role": row["role"]}
            with db() as c:
                c.execute("INSERT INTO user_activity(user_id,event,created_at) VALUES(?,?,?)",
                          (row["id"], "login", int(time.time())))
            self.send_json(200, {"user": user, "token": issue_token(user)})
            return
        user = self.require_user()
        if not user:
            return
        if path == "/api/v1/requests":
            title = str(data.get("title", "")).strip()[:120]
            category = str(data.get("category", "general")).strip()[:40]
            body = str(data.get("body", "")).strip()
            if not title or not body or len(body) > MAX_MESSAGE:
                self.send_json(400, {"error": "invalid_request",
                                     "message": "العنوان والمحتوى مطلوبان، والحد الأقصى 4000 محرف."})
                return
            now = int(time.time())
            with db() as c:
                cur = c.execute(
                    "INSERT INTO user_requests(user_id,title,category,body,status,created_at,updated_at) "
                    "VALUES(?,?,?,?, 'open', ?, ?)",
                    (user["id"], title, category, body, now, now)
                )
            self.send_json(201, {"request_id": cur.lastrowid, "status": "open",
                                 "message": "وصل طلبك إلى مركز ATAN المركزي."})
            return
        request_prefix = "/api/v1/admin/requests/"
        if path.startswith(request_prefix) and path.endswith("/status"):
            if user["role"] != "owner":
                self.send_json(403, {"error": "owner_only"})
                return
            raw_id = path[len(request_prefix):-len("/status")].strip("/")
            try:
                request_id = int(raw_id)
            except ValueError:
                self.send_json(400, {"error": "invalid_request_id"})
                return
            status = str(data.get("status", "")).strip().lower()
            note = str(data.get("owner_note", "")).strip()[:500]
            if status not in ("reviewing", "approved", "rejected", "completed"):
                self.send_json(400, {"error": "invalid_request_status"})
                return
            now = int(time.time())
            with db() as c:
                cur = c.execute(
                    "UPDATE user_requests SET status=?,owner_note=?,reviewed_by=?,updated_at=? WHERE id=?",
                    (status, note, user["id"], now, request_id)
                )
                if cur.rowcount == 0:
                    self.send_json(404, {"error": "request_not_found"})
                    return
            write_admin_audit(user["id"], "user_request_" + status, {"request_id": request_id})
            self.send_json(200, {"status": status, "request_id": request_id})
            return
        if path == "/api/v1/presence/heartbeat":
            now = int(time.time())
            with db() as c:
                c.execute(
                    "INSERT INTO user_presence(user_id,last_seen) VALUES(?,?) "
                    "ON CONFLICT(user_id) DO UPDATE SET last_seen=excluded.last_seen",
                    (user["id"], now)
                )
            self.send_json(200, {"status": "online", "last_seen": now})
            return
        if path == "/api/v1/presence/offline":
            with db() as c:
                c.execute("UPDATE user_presence SET last_seen=0 WHERE user_id=?", (user["id"],))
            self.send_json(200, {"status": "offline"})
            return
        admin_user_prefix = "/api/v1/admin/users/"
        if path.startswith(admin_user_prefix) and path.endswith("/block"):
            if user["role"] != "owner":
                self.send_json(403, {"error": "owner_only"})
                return
            username = path[len(admin_user_prefix):-len("/block")].strip().lower()
            if not username or "/" in username:
                self.send_json(400, {"error": "invalid_username"})
                return
            blocked = data.get("blocked")
            reason = str(data.get("reason", "")).strip()[:240]
            if not isinstance(blocked, bool):
                self.send_json(400, {"error": "invalid_block_state"})
                return
            with db() as c:
                target = c.execute("SELECT id,role FROM users WHERE username=?", (username,)).fetchone()
                if not target:
                    self.send_json(404, {"error": "user_not_found"})
                    return
                if target["role"] == "owner":
                    self.send_json(403, {"error": "owner_account_protected"})
                    return
                c.execute(
                    "INSERT INTO account_controls(user_id,is_blocked,reason,updated_by,updated_at) "
                    "VALUES(?,?,?,?,?) ON CONFLICT(user_id) DO UPDATE SET "
                    "is_blocked=excluded.is_blocked,reason=excluded.reason,"
                    "updated_by=excluded.updated_by,updated_at=excluded.updated_at",
                    (target["id"], int(blocked), reason, user["id"], int(time.time()))
                )
            write_admin_audit(user["id"], "user_blocked" if blocked else "user_unblocked",
                              {"username": username, "reason": reason})
            self.send_json(200, {"status": "blocked" if blocked else "unblocked",
                                 "username": username, "blocked": blocked})
            return
        if path == "/api/v1/admin/system-state":
            if user["role"] != "owner":
                self.send_json(403, {"error": "owner_only"})
                return
            mode = str(data.get("mode", "")).strip().lower()
            reason = str(data.get("reason", "")).strip()[:240]
            if mode not in ("active", "maintenance"):
                self.send_json(400, {"error": "invalid_mode",
                                     "message": "القيمة المسموحة: active أو maintenance"})
                return
            with db() as c:
                c.execute(
                    "UPDATE system_control SET mode=?,reason=?,updated_by=?,updated_at=? WHERE id=1",
                    (mode, reason, user["id"], int(time.time()))
                )
            write_admin_audit(user["id"], "system_mode_changed", {
                "mode": mode, "reason": reason
            })
            self.send_json(200, {
                "status": "updated", "mode": mode,
                "user_login_enabled": mode == "active", "reason": reason
            })
            return
        if path == "/api/v1/logout":
            raw_token = self.headers.get("Authorization", "")[7:].strip()
            token_hash = hashlib.sha256(raw_token.encode("utf-8")).hexdigest()
            try:
                payload_part = raw_token.split(".", 1)[0]
                payload = json.loads(base64.urlsafe_b64decode(payload_part + "=" * (-len(payload_part) % 4)))
                expires_at = int(payload.get("exp", int(time.time())))
            except Exception:
                expires_at = int(time.time())
            with db() as c:
                c.execute("INSERT OR REPLACE INTO revoked_tokens(token_hash,expires_at) VALUES(?,?)",
                          (token_hash, expires_at))
                c.execute("DELETE FROM revoked_tokens WHERE expires_at<?", (int(time.time()),))
            self.send_json(200, {"status": "logged_out"})
            return
        if path == "/api/v1/users":
            if user["role"] != "owner":
                self.send_json(403, {"error": "owner_only"})
                return
            username = str(data.get("username", "")).strip().lower()
            password = str(data.get("password", ""))
            display = str(data.get("display_name", username))
            if not username or len(username) > 32 or len(password) < 12 or len(password) > 256:
                self.send_json(400, {"error": "weak_credentials"})
                return
            salt = secrets.token_bytes(16)
            try:
                with db() as c:
                    cur = c.execute("INSERT INTO users(username,display_name,role,salt,password_hash,created_at) VALUES(?,?,?,?,?,?)",
                                    (username, display[:80], "user", salt, password_hash(password, salt), int(time.time())))
                    row = c.execute("SELECT id,username,display_name,role FROM users WHERE id=?", (cur.lastrowid,)).fetchone()
                write_admin_audit(user["id"], "user_created", {"username": username})
                self.send_json(201, {"user": dict(row)})
            except sqlite3.IntegrityError:
                self.send_json(409, {"error": "username_exists"})
            return
        if path == "/api/v1/messages":
            recipient = str(data.get("recipient", "")).strip().lower()
            body = str(data.get("body", "")).strip()
            reply_to = data.get("reply_to")
            if not body or len(body) > MAX_MESSAGE:
                self.send_json(400, {"error": "invalid_message"})
                return
            with db() as c:
                target = c.execute("SELECT id FROM users WHERE username=?", (recipient,)).fetchone()
                if not target:
                    self.send_json(404, {"error": "recipient_not_found"})
                    return
                if reply_to is not None:
                    parent = c.execute("SELECT sender_id,recipient_id FROM messages WHERE id=?", (reply_to,)).fetchone()
                    if not parent or user["id"] not in (parent["sender_id"], parent["recipient_id"]):
                        self.send_json(403, {"error": "reply_forbidden"})
                        return
                cur = c.execute("INSERT INTO messages(sender_id,recipient_id,body,created_at,reply_to) VALUES(?,?,?,?,?)",
                                (user["id"], target["id"], body, int(time.time()), reply_to))
                message_id = cur.lastrowid
            self.send_json(201, {"message_id": message_id, "status": "sent"})
            return
        self.send_json(404, {"error": "not_found"})


def main():
    # The current API is plain HTTP. Refuse non-loopback binds until a
    # separately reviewed HTTPS deployment is implemented.
    if HOST not in ("127.0.0.1", "localhost"):
        raise SystemExit(
            "Refusing non-loopback bind: ATAN API requires HTTPS before network exposure."
        )
    if not TOKEN_SECRET:
        raise SystemExit("Set ATAN_TOKEN_SECRET to a long random secret before starting.")
    initialize()
    server = ThreadingHTTPServer((HOST, PORT), Handler)
    print(f"ATAN OS API listening on http://{HOST}:{PORT}")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\\nStopping ATAN OS API...")
    finally:
        server.server_close()


if __name__ == "__main__":
    main()


# Embedded Android lifecycle. The service binds only to loopback; the API is not
# exposed to the phone's Wi-Fi/LAN interfaces.
_EMBEDDED_SERVER = None
_EMBEDDED_SERVER_THREAD = None
_EMBEDDED_MONITOR_STOP = None
_EMBEDDED_MONITOR_THREAD = None
_EMBEDDED_BOOTSTRAP_KEY_PREVIOUS = None


def _embedded_service_monitor():
    while _EMBEDDED_MONITOR_STOP is not None and not _EMBEDDED_MONITOR_STOP.wait(15):
        server = _EMBEDDED_SERVER
        thread = _EMBEDDED_SERVER_THREAD
        alive = server is not None and thread is not None and thread.is_alive()
        for service_id, label in (
            ("ATS-001", "ATAN Service / embedded runtime active"),
            ("ATS-002", "ATAN Server API accepting requests"),
            ("ATS-004", "Accounts & Sessions API available"),
        ):
            report_service_state(service_id, label if alive else "service process unavailable", alive)
        if not alive:
            return


def start_embedded(data_dir: str, token_secret: str,
                   host: str = "127.0.0.1", port: int = 8765):
    global DB_PATH, HOST, PORT, TOKEN_SECRET, _EMBEDDED_SERVER, _EMBEDDED_SERVER_THREAD
    global _EMBEDDED_MONITOR_STOP, _EMBEDDED_MONITOR_THREAD, _EMBEDDED_BOOTSTRAP_KEY_PREVIOUS
    if host not in ("127.0.0.1", "localhost"):
        raise ValueError("Embedded ATAN API must bind to loopback only")
    if not token_secret or len(token_secret) < 40:
        raise ValueError("A persistent random API signing secret is required")
    if _EMBEDDED_SERVER is not None:
        if _EMBEDDED_SERVER_THREAD is not None and _EMBEDDED_SERVER_THREAD.is_alive():
            return {"status": "running", "host": HOST, "port": _EMBEDDED_SERVER.server_port}
        _EMBEDDED_SERVER = None

    DB_PATH = Path(data_dir) / "atan" / "data" / "atan.db"
    HOST = host
    PORT = int(port)
    TOKEN_SECRET = token_secret
    _EMBEDDED_BOOTSTRAP_KEY_PREVIOUS = os.environ.get("ATAN_OWNER_BOOTSTRAP_KEY")
    os.environ["ATAN_OWNER_BOOTSTRAP_KEY"] = token_secret
    initialize()

    server = ThreadingHTTPServer((HOST, PORT), Handler)
    server.daemon_threads = True
    _EMBEDDED_SERVER = server
    thread = threading.Thread(
        target=server.serve_forever, name="atan-account-api", daemon=True
    )
    _EMBEDDED_SERVER_THREAD = thread
    thread.start()
    _EMBEDDED_MONITOR_STOP = threading.Event()
    for service_id, label in (
        ("ATS-001", "ATAN Service / embedded runtime active"),
        ("ATS-002", "ATAN Server API accepting requests"),
        ("ATS-004", "Accounts & Sessions API available"),
    ):
        report_service_state(service_id, label, True)
    _EMBEDDED_MONITOR_THREAD = threading.Thread(
        target=_embedded_service_monitor, name="atan-service-heartbeat", daemon=True
    )
    _EMBEDDED_MONITOR_THREAD.start()
    return {"status": "running", "host": HOST, "port": server.server_port}


def stop_embedded():
    global _EMBEDDED_SERVER, _EMBEDDED_SERVER_THREAD, _EMBEDDED_MONITOR_STOP
    global _EMBEDDED_MONITOR_THREAD, _EMBEDDED_BOOTSTRAP_KEY_PREVIOUS
    server = _EMBEDDED_SERVER
    if server is None:
        return {"status": "stopped"}
    if _EMBEDDED_MONITOR_STOP is not None:
        _EMBEDDED_MONITOR_STOP.set()
    for service_id in ("ATS-001", "ATS-002", "ATS-004"):
        report_service_state(service_id, "ATAN service stopped", False)
    _EMBEDDED_SERVER = None
    server.shutdown()
    server.server_close()
    if _EMBEDDED_BOOTSTRAP_KEY_PREVIOUS is None:
        os.environ.pop("ATAN_OWNER_BOOTSTRAP_KEY", None)
    else:
        os.environ["ATAN_OWNER_BOOTSTRAP_KEY"] = _EMBEDDED_BOOTSTRAP_KEY_PREVIOUS
    _EMBEDDED_BOOTSTRAP_KEY_PREVIOUS = None
    _EMBEDDED_SERVER_THREAD = None
    _EMBEDDED_MONITOR_STOP = None
    _EMBEDDED_MONITOR_THREAD = None
    return {"status": "stopped"}