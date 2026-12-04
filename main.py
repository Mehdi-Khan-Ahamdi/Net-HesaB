import os
import socket
import sqlite3
import threading
import time
from datetime import datetime
from typing import List, Optional
from fastapi import FastAPI, HTTPException, Request
from fastapi.responses import FileResponse
from pydantic import BaseModel
import modem

BASE_DIR = os.path.dirname(os.path.abspath(__file__))
DB_PATH = os.path.join(BASE_DIR, "net_hesab.db")
HTML_PATH = os.path.join(BASE_DIR, "index.html")

app = FastAPI(title="Net HesaB Server")
ADMIN_PIN = "2020"


def get_db():
    conn = sqlite3.connect(DB_PATH, timeout=10)
    conn.row_factory = sqlite3.Row
    return conn


def current_month_str() -> str:
    return datetime.now().strftime("%Y-%m")


def init_db():
    conn = get_db()
    conn.executescript("""
        CREATE TABLE IF NOT EXISTS users (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            name TEXT NOT NULL,
            mac TEXT UNIQUE NOT NULL,
            pin TEXT UNIQUE NOT NULL,
            device_id TEXT,
            limit_bytes INTEGER NOT NULL,
            used_bytes INTEGER DEFAULT 0,
            blocked INTEGER DEFAULT 0,
            last_seen TEXT,
            last_ip TEXT,
            sync_count INTEGER DEFAULT 0,
            billing_month TEXT
        );
        CREATE TABLE IF NOT EXISTS app_usage (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            user_id INTEGER NOT NULL,
            app_name TEXT NOT NULL,
            used_bytes INTEGER DEFAULT 0,
            UNIQUE(user_id, app_name),
            FOREIGN KEY(user_id) REFERENCES users(id)
        );
    """)
    for alter_sql in (
        "ALTER TABLE users ADD COLUMN last_ip TEXT",
        "ALTER TABLE users ADD COLUMN sync_count INTEGER DEFAULT 0",
        "ALTER TABLE users ADD COLUMN billing_month TEXT",
    ):
        try:
            conn.execute(alter_sql)
        except sqlite3.OperationalError:
            pass
    conn.commit()
    conn.close()


init_db()


def safe_allow_mac(mac: str):
    try:
        modem.allow_mac(mac)
    except Exception:
        pass


def safe_block_mac(mac: str):
    try:
        modem.block_mac(mac)
    except Exception:
        pass


def check_monthly_reset(conn):
    """اگر ماه میلادی عوض شده باشد، مصرف‌ها صفر و کاربران مسدود شده آزاد می‌شوند"""
    cur_month = current_month_str()
    users = conn.execute("SELECT id, mac, blocked, billing_month FROM users").fetchall()
    for u in users:
        if u["billing_month"] and u["billing_month"] != cur_month:
            conn.execute(
                "UPDATE users SET used_bytes = 0, blocked = 0, billing_month = ? WHERE id = ?",
                (cur_month, u["id"])
            )
            conn.execute("DELETE FROM app_usage WHERE user_id = ?", (u["id"],))
            if u["blocked"]:
                threading.Thread(target=safe_allow_mac, args=(u["mac"],), daemon=True).start()
        elif not u["billing_month"]:
            conn.execute("UPDATE users SET billing_month = ? WHERE id = ?", (cur_month, u["id"]))
    conn.commit()


def udp_discovery_server():
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    try:
        sock.bind(("0.0.0.0", 8888))
        while True:
            try:
                data, addr = sock.recvfrom(1024)
                msg = data.strip()
                if msg == b"NET_HESAB_DISCOVER":
                    sock.sendto(b"NET_HESAB_SERVER", addr)
                elif msg == b"NET_HESAB_LAPTOP_DISCOVER":
                    sock.sendto(b"NET_HESAB_LAPTOP", addr)
            except Exception:
                pass
    except Exception:
        pass


threading.Thread(target=udp_discovery_server, daemon=True).start()


class LoginReq(BaseModel):
    device_id: str
    pin: str


class AppStat(BaseModel):
    name: str
    bytes: int


class ReportReq(BaseModel):
    device_id: str
    pin: str
    apps: List[AppStat]


class UserCreateReq(BaseModel):
    name: str
    mac: str
    pin: str
    limit_gb: float


class ExtraGbReq(BaseModel):
    gb: float


class SyncUser(BaseModel):
    name: str
    mac: str
    pin: str
    device_id: Optional[str] = None
    limit_bytes: int
    used_bytes: int
    blocked: int
    last_seen: Optional[str] = None
    last_ip: Optional[str] = None
    billing_month: Optional[str] = None


class SyncPayload(BaseModel):
    users: List[SyncUser]


@app.get("/")
def serve_panel():
    return FileResponse(HTML_PATH)


@app.post("/api/sync")
def sync_databases(payload: SyncPayload):
    """همگام‌سازی دوطرفه بین لپ‌تاپ و گوشی مدیر"""
    conn = get_db()
    check_monthly_reset(conn)

    for u in payload.users:
        existing = conn.execute("SELECT * FROM users WHERE mac = ?", (u.mac.lower(),)).fetchone()
        if not existing:
            try:
                conn.execute(
                    """INSERT INTO users (name, mac, pin, device_id, limit_bytes, used_bytes, blocked, last_seen, last_ip, billing_month)
                       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                    (u.name, u.mac.lower(), u.pin, u.device_id, u.limit_bytes, u.used_bytes, u.blocked,
                     u.last_seen, u.last_ip, u.billing_month or current_month_str())
                )
            except sqlite3.IntegrityError:
                pass
        else:
            merged_limit = max(existing["limit_bytes"], u.limit_bytes)
            merged_used = max(existing["used_bytes"], u.used_bytes)
            merged_device = existing["device_id"] or u.device_id
            merged_ip = u.last_ip or existing["last_ip"]
            merged_seen = max(existing["last_seen"] or "", u.last_seen or "") or None
            merged_blocked = 1 if merged_used >= merged_limit else (1 if (existing["blocked"] and u.blocked) else 0)
            conn.execute(
                """UPDATE users SET limit_bytes=?, used_bytes=?, device_id=?, last_ip=?, last_seen=?, blocked=?
                   WHERE id=?""",
                (merged_limit, merged_used, merged_device, merged_ip, merged_seen, merged_blocked, existing["id"])
            )
    conn.commit()

    all_users = conn.execute("SELECT * FROM users").fetchall()
    result = [
        {
            "name": r["name"],
            "mac": r["mac"],
            "pin": r["pin"],
            "device_id": r["device_id"],
            "limit_bytes": r["limit_bytes"],
            "used_bytes": r["used_bytes"],
            "blocked": r["blocked"],
            "last_seen": r["last_seen"],
            "last_ip": r["last_ip"],
            "billing_month": r["billing_month"],
        }
        for r in all_users
    ]
    conn.close()
    return {"users": result}


@app.post("/api/login")
def login(req: LoginReq, request: Request):
    if req.pin.strip() == ADMIN_PIN:
        return {"status": "admin", "name": "مدیر سیستم", "limit_mb": 0.0, "used_mb": 0.0, "blocked": False}

    conn = get_db()
    check_monthly_reset(conn)
    user = conn.execute("SELECT * FROM users WHERE pin = ?", (req.pin.strip(),)).fetchone()
    if not user:
        conn.close()
        raise HTTPException(status_code=401, detail="رمز اشتباه است")

    if user["device_id"] and user["device_id"] != req.device_id:
        conn.close()
        raise HTTPException(status_code=403, detail="این رمز روی دستگاه دیگری قفل شده است")

    is_first_login = not bool(user["device_id"])
    now = datetime.now().strftime("%Y-%m-%d %H:%M:%S")
    client_ip = request.client.host if request.client else None

    conn.execute(
        "UPDATE users SET device_id = ?, last_seen = ?, last_ip = ? WHERE id = ?",
        (req.device_id, now, client_ip, user["id"])
    )
    conn.commit()

    is_blocked = bool(user["blocked"]) or (user["used_bytes"] >= user["limit_bytes"])
    if not is_blocked and is_first_login:
        threading.Thread(target=safe_allow_mac, args=(user["mac"],), daemon=True).start()

    res = {
        "status": "blocked" if is_blocked else "ok",
        "name": user["name"],
        "limit_mb": round(user["limit_bytes"] / (1024 ** 2), 2),
        "used_mb": round(user["used_bytes"] / (1024 ** 2), 2),
        "blocked": is_blocked,
    }
    conn.close()
    return res


@app.post("/api/report")
def report_usage(req: ReportReq, request: Request):
    conn = get_db()
    check_monthly_reset(conn)
    user = conn.execute("SELECT * FROM users WHERE pin = ? AND device_id = ?", (req.pin.strip(), req.device_id)).fetchone()
    if not user:
        conn.close()
        raise HTTPException(status_code=401, detail="دسترسی نامعتبر")

    total_bytes = 0
    for item in req.apps:
        total_bytes += item.bytes
        conn.execute("""
            INSERT INTO app_usage (user_id, app_name, used_bytes)
            VALUES (?, ?, ?)
            ON CONFLICT(user_id, app_name) DO UPDATE SET used_bytes = excluded.used_bytes
        """, (user["id"], item.name, item.bytes))

    now = datetime.now().strftime("%Y-%m-%d %H:%M:%S")
    client_ip = request.client.host if request.client else user["last_ip"]
    new_blocked = 1 if total_bytes >= user["limit_bytes"] else 0

    conn.execute(
        "UPDATE users SET used_bytes = ?, blocked = ?, last_seen = ?, last_ip = ?, sync_count = COALESCE(sync_count, 0) + 1 WHERE id = ?",
        (total_bytes, new_blocked, now, client_ip, user["id"])
    )
    conn.commit()

    if new_blocked and not user["blocked"]:
        threading.Thread(target=safe_block_mac, args=(user["mac"],), daemon=True).start()

    res = {
        "used_mb": round(total_bytes / (1024 ** 2), 2),
        "limit_mb": round(user["limit_bytes"] / (1024 ** 2), 2),
        "blocked": bool(new_blocked),
    }
    conn.close()
    return res


@app.post("/api/users/{user_id}/add_gb")
def add_extra_gb(user_id: int, req: ExtraGbReq):
    """افزودن حجم اضافه و رفع مسدودیت خودکار در صورت باز شدن سقف"""
    if req.gb <= 0:
        raise HTTPException(status_code=400, detail="مقدار حجم اضافه باید بزرگ‌تر از صفر باشد")
    conn = get_db()
    user = conn.execute("SELECT * FROM users WHERE id = ?", (user_id,)).fetchone()
    if not user:
        conn.close()
        raise HTTPException(status_code=404, detail="کاربر پیدا نشد")

    extra_bytes = int(req.gb * (1024 ** 3))
    new_limit = user["limit_bytes"] + extra_bytes
    should_unblock = bool(user["blocked"]) and (user["used_bytes"] < new_limit)
    new_blocked = 0 if should_unblock else user["blocked"]

    conn.execute(
        "UPDATE users SET limit_bytes = ?, blocked = ? WHERE id = ?",
        (new_limit, new_blocked, user_id)
    )
    conn.commit()
    conn.close()

    if should_unblock:
        threading.Thread(target=safe_allow_mac, args=(user["mac"],), daemon=True).start()

    return {"status": "ok", "unblocked": should_unblock}


@app.post("/api/users/{user_id}/pull")
def pull_user_report(user_id: int):
    conn = get_db()
    user = conn.execute("SELECT * FROM users WHERE id = ?", (user_id,)).fetchone()
    if not user:
        conn.close()
        raise HTTPException(status_code=404, detail="کاربر پیدا نشد")

    old_sync = user["sync_count"] or 0
    old_bytes = user["used_bytes"] or 0
    target_ip = user["last_ip"]
    conn.close()

    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    try:
        targets = []
        if target_ip:
            targets.append(target_ip)
        targets.extend(["192.168.1.255", "255.255.255.255"])
        for ip in targets:
            try:
                sock.sendto(b"NET_HESAB_PULL", (ip, 8889))
            except Exception:
                pass
    finally:
        sock.close()

    for _ in range(12):
        time.sleep(0.3)
        conn = get_db()
        updated = conn.execute("SELECT used_bytes, sync_count FROM users WHERE id = ?", (user_id,)).fetchone()
        conn.close()
        if updated and (updated["sync_count"] or 0) > old_sync:
            new_bytes = updated["used_bytes"] or 0
            diff_mb = round((new_bytes - old_bytes) / (1024 ** 2), 2)
            if diff_mb > 0:
                return {"status": "updated", "message": f"گزارش دریافت شد (+{diff_mb} MB مصرف جدید)"}
            else:
                return {"status": "no_change", "message": "گزارش دریافت شد (تغییری در مصرف نبود)"}

    return {"status": "timeout", "message": "پاسخی از گوشی دریافت نشد (گوشی آفلاین است)"}


@app.get("/api/dashboard")
def get_dashboard():
    conn = get_db()
    check_monthly_reset(conn)
    users = conn.execute("SELECT * FROM users ORDER BY id DESC").fetchall()
    result = []
    for u in users:
        apps = conn.execute(
            "SELECT app_name, used_bytes FROM app_usage WHERE user_id = ? ORDER BY used_bytes DESC LIMIT 6",
            (u["id"],)
        ).fetchall()
        result.append({
            "id": u["id"],
            "name": u["name"],
            "mac": u["mac"],
            "pin": u["pin"],
            "limit_mb": round(u["limit_bytes"] / (1024 ** 2), 1),
            "used_mb": round(u["used_bytes"] / (1024 ** 2), 2),
            "blocked": bool(u["blocked"]),
            "last_seen": u["last_seen"] or "هنوز وصل نشده",
            "apps": [{"name": a["app_name"], "mb": round(a["used_bytes"] / (1024 ** 2), 2)} for a in apps],
        })
    conn.close()
    return result


@app.post("/api/users")
def add_user(req: UserCreateReq):
    conn = get_db()
    clean_name = req.name.strip()
    clean_mac = req.mac.strip().replace("-", ":").lower()
    clean_pin = req.pin.strip()

    if not clean_name or not clean_mac or not clean_pin or req.limit_gb <= 0:
        conn.close()
        raise HTTPException(status_code=400, detail="همه فیلدها را با مقادیر معتبر پر کنید")

    limit_bytes = int(req.limit_gb * (1024 ** 3))
    try:
        conn.execute(
            "INSERT INTO users (name, mac, pin, limit_bytes, billing_month) VALUES (?, ?, ?, ?, ?)",
            (clean_name, clean_mac, clean_pin, limit_bytes, current_month_str())
        )
        conn.commit()
    except sqlite3.IntegrityError:
        conn.close()
        raise HTTPException(status_code=400, detail="این MAC یا رمز (PIN) قبلاً ثبت شده است")
    conn.close()
    return {"status": "created"}


@app.delete("/api/users/{user_id}")
def delete_user(user_id: int):
    conn = get_db()
    conn.execute("DELETE FROM app_usage WHERE user_id = ?", (user_id,))
    conn.execute("DELETE FROM users WHERE id = ?", (user_id,))
    conn.commit()
    conn.close()
    return {"status": "deleted"}