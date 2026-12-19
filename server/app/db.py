import hashlib
import json
import logging
import sqlite3
import time
from contextlib import contextmanager
from pathlib import Path
from threading import Lock
from typing import Any, Optional

from . import apkdetails, apkmeta, config

logger = logging.getLogger(__name__)
scan_lock = Lock()

SCHEMA = """
CREATE TABLE IF NOT EXISTS devices (
    device_id        TEXT PRIMARY KEY,
    android_id       TEXT,
    manufacturer     TEXT,
    brand            TEXT,
    model            TEXT,
    device           TEXT,
    android_release  TEXT,
    sdk_int          INTEGER,
    abi              TEXT,
    install_channel  TEXT,
    root_available   INTEGER,
    device_owner     INTEGER,
    can_install      INTEGER,
    app_version      TEXT,
    first_seen       TEXT NOT NULL,
    last_seen        TEXT NOT NULL,
    report_json      TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS apps (
    package      TEXT PRIMARY KEY,
    name         TEXT NOT NULL,
    description  TEXT NOT NULL DEFAULT '',
    icon_url     TEXT NOT NULL DEFAULT '',
    created_at   TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS releases (
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
    package       TEXT NOT NULL,
    version_code  INTEGER NOT NULL,
    version_name  TEXT NOT NULL,
    channel       TEXT NOT NULL,
    apk_path      TEXT NOT NULL,
    size          INTEGER NOT NULL,
    sha256        TEXT NOT NULL,
    min_sdk       INTEGER NOT NULL DEFAULT 21,
    changelog     TEXT NOT NULL DEFAULT '',
    rollout       INTEGER NOT NULL DEFAULT 100,
    created_at    TEXT NOT NULL,
    UNIQUE (package, version_code, channel)
);

CREATE TABLE IF NOT EXISTS apk_details (
    sha256 TEXT PRIMARY KEY,
    label TEXT NOT NULL,
    icon TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS events (
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
    device_id     TEXT NOT NULL,
    package       TEXT NOT NULL,
    version_code  INTEGER,
    status        TEXT NOT NULL,
    message       TEXT NOT NULL DEFAULT '',
    created_at    TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS probes (
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
    device_id     TEXT NOT NULL,
    payload_json  TEXT NOT NULL,
    created_at    TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_releases_package ON releases (package, channel, version_code);
CREATE INDEX IF NOT EXISTS idx_events_device ON events (device_id, created_at);
"""


def now() -> str:
    return time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())


@contextmanager
def connect():
    conn = sqlite3.connect(str(config.DB_PATH), timeout=10)
    conn.row_factory = sqlite3.Row
    try:
        yield conn
        conn.commit()
    except Exception:
        conn.rollback()
        raise
    finally:
        conn.close()


def init_db() -> None:
    config.APK_DIR.mkdir(parents=True, exist_ok=True)
    with connect() as conn:
        conn.executescript(SCHEMA)


def upsert_device(payload: dict[str, Any], channel: str, capabilities: dict[str, Any]) -> None:
    abi = payload.get("abi") or []
    if isinstance(abi, list):
        abi_text = ",".join(str(item) for item in abi)
    else:
        abi_text = str(abi)

    stamp = now()
    with connect() as conn:
        conn.execute(
            """
            INSERT INTO devices (
                device_id, android_id, manufacturer, brand, model, device,
                android_release, sdk_int, abi, install_channel, root_available,
                device_owner, can_install, app_version, first_seen, last_seen, report_json
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(device_id) DO UPDATE SET
                android_id=excluded.android_id,
                manufacturer=excluded.manufacturer,
                brand=excluded.brand,
                model=excluded.model,
                device=excluded.device,
                android_release=excluded.android_release,
                sdk_int=excluded.sdk_int,
                abi=excluded.abi,
                install_channel=excluded.install_channel,
                root_available=excluded.root_available,
                device_owner=excluded.device_owner,
                can_install=excluded.can_install,
                app_version=excluded.app_version,
                last_seen=excluded.last_seen,
                report_json=excluded.report_json
            """,
            (
                payload.get("device_id", ""),
                payload.get("android_id", ""),
                payload.get("manufacturer", ""),
                payload.get("brand", ""),
                payload.get("model", ""),
                payload.get("device", ""),
                payload.get("android_release", ""),
                payload.get("sdk_int") or 0,
                abi_text,
                channel,
                1 if capabilities.get("root_available") else 0,
                1 if capabilities.get("device_owner") else 0,
                1 if capabilities.get("can_request_install_packages") else 0,
                payload.get("app_version", ""),
                stamp,
                stamp,
                json.dumps(payload, ensure_ascii=False),
            ),
        )
        conn.execute(
            "INSERT INTO probes (device_id, payload_json, created_at) VALUES (?, ?, ?)",
            (payload.get("device_id", ""), json.dumps(payload, ensure_ascii=False), stamp),
        )


def upsert_app(package: str, name: Optional[str] = None, description: str = "") -> None:
    with connect() as conn:
        conn.execute(
            """
            INSERT INTO apps (package, name, description, created_at)
            VALUES (?, ?, ?, ?)
            ON CONFLICT(package) DO UPDATE SET
                name=COALESCE(?, apps.name),
                description=CASE WHEN excluded.description <> '' THEN excluded.description ELSE apps.description END
            """,
            (package, name or package, description, now(), name or None),
        )


def insert_release(
    package: str,
    version_code: int,
    version_name: str,
    channel: str,
    apk_path: str,
    size: int,
    sha256: str,
    min_sdk: int,
    changelog: str,
    rollout: int,
) -> int:
    with connect() as conn:
        cur = conn.execute(
            """
            INSERT INTO releases (
                package, version_code, version_name, channel, apk_path,
                size, sha256, min_sdk, changelog, rollout, created_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(package, version_code, channel) DO UPDATE SET
                version_name=excluded.version_name,
                apk_path=excluded.apk_path,
                size=excluded.size,
                sha256=excluded.sha256,
                min_sdk=excluded.min_sdk,
                changelog=excluded.changelog,
                rollout=excluded.rollout,
                created_at=excluded.created_at
            """,
            (
                package,
                version_code,
                version_name,
                channel,
                apk_path,
                size,
                sha256,
                min_sdk,
                changelog,
                rollout,
                now(),
            ),
        )
        if cur.lastrowid:
            return int(cur.lastrowid)
        row = conn.execute(
            "SELECT id FROM releases WHERE package=? AND version_code=? AND channel=?",
            (package, version_code, channel),
        ).fetchone()
        return int(row["id"]) if row else 0


def latest_release(package: str, channel: str) -> Optional[dict[str, Any]]:
    with connect() as conn:
        row = conn.execute(
            """
            SELECT * FROM releases
            WHERE package = ? AND channel = ?
            ORDER BY version_code DESC LIMIT 1
            """,
            (package, channel),
        ).fetchone()
        return dict(row) if row else None


def catalog(channel: str) -> list[dict[str, Any]]:
    with connect() as conn:
        rows = conn.execute(
            """
            SELECT a.package, a.description, a.icon_url, d.icon,
                   CASE WHEN a.name = a.package THEN COALESCE(NULLIF(d.label, ''), a.name)
                        ELSE a.name END AS name,
                   (SELECT COUNT(*) FROM releases WHERE package = a.package AND channel = r.channel) AS version_count,
                   r.version_code, r.version_name, r.size, r.sha256,
                   r.apk_path, r.changelog, r.min_sdk, r.rollout
            FROM apps a
            LEFT JOIN releases r ON r.id = (
                SELECT id FROM releases
                WHERE package = a.package AND channel = ?
                ORDER BY version_code DESC LIMIT 1
            )
            LEFT JOIN apk_details d ON d.sha256 = r.sha256
            ORDER BY name
            """,
            (channel,),
        ).fetchall()
        return [dict(row) for row in rows]


def list_releases(package: str) -> list[dict[str, Any]]:
    with connect() as conn:
        rows = conn.execute(
            "SELECT * FROM releases WHERE package = ? ORDER BY version_code DESC",
            (package,),
        ).fetchall()
        return [dict(row) for row in rows]


def list_devices(limit: int = 100) -> list[dict[str, Any]]:
    with connect() as conn:
        rows = conn.execute(
            """
            SELECT device_id, manufacturer, brand, model, android_release, sdk_int,
                   install_channel, root_available, device_owner, can_install,
                   app_version, first_seen, last_seen
            FROM devices ORDER BY last_seen DESC LIMIT ?
            """,
            (limit,),
        ).fetchall()
        return [dict(row) for row in rows]


def insert_event(
    device_id: str,
    package: str,
    version_code: Optional[int],
    status: str,
    message: str,
) -> None:
    with connect() as conn:
        conn.execute(
            """
            INSERT INTO events (device_id, package, version_code, status, message, created_at)
            VALUES (?, ?, ?, ?, ?, ?)
            """,
            (device_id, package, version_code, status, message, now()),
        )


def list_events(device_id: Optional[str] = None, limit: int = 100) -> list[dict[str, Any]]:
    with connect() as conn:
        if device_id:
            rows = conn.execute(
                "SELECT * FROM events WHERE device_id = ? ORDER BY id DESC LIMIT ?",
                (device_id, limit),
            ).fetchall()
        else:
            rows = conn.execute(
                "SELECT * FROM events ORDER BY id DESC LIMIT ?",
                (limit,),
            ).fetchall()
        return [dict(row) for row in rows]


def _release_exists(package: str, version_code: int, channel: str) -> bool:
    with connect() as conn:
        return conn.execute(
            "SELECT 1 FROM releases WHERE package = ? AND version_code = ? AND channel = ?",
            (package, version_code, channel),
        ).fetchone() is not None


def _register_release(
    package: str,
    version_code: int,
    apk_path: Path,
    meta: dict[str, Any],
    channel: str,
) -> bool:
    if _release_exists(package, version_code, channel):
        return False

    digest = hashlib.sha256()
    with apk_path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)

    version_name = meta.get("version_name")
    if not isinstance(version_name, str) or not version_name:
        version_name = str(version_code)
    min_sdk = meta.get("min_sdk")
    if not isinstance(min_sdk, int):
        min_sdk = 21

    upsert_app(package)
    insert_release(
        package=package,
        version_code=version_code,
        version_name=version_name,
        channel=channel,
        apk_path=f"{package}/{apk_path.name}",
        size=apk_path.stat().st_size,
        sha256=digest.hexdigest(),
        min_sdk=min_sdk,
        changelog="",
        rollout=100,
    )
    return True


def scan_apk_dir(channel: Optional[str] = None) -> int:
    with scan_lock:
        added = _scan_apk_dir(channel)
        _refresh_apk_details()
        return added


def _refresh_apk_details() -> None:
    if not apkdetails.available():
        return
    with connect() as conn:
        releases = conn.execute("""
            SELECT DISTINCT r.sha256, r.apk_path FROM releases r
            LEFT JOIN apk_details d ON d.sha256 = r.sha256
            WHERE d.sha256 IS NULL
        """).fetchall()
    for release in releases:
        sha256 = release["sha256"]
        apk = config.APK_DIR / release["apk_path"]
        if not apk.is_file():
            continue
        label, icon = apkdetails.read(apk, sha256)
        with connect() as conn:
            conn.execute(
                "INSERT OR IGNORE INTO apk_details (sha256, label, icon) VALUES (?, ?, ?)",
                (sha256, label, icon),
            )


def _scan_apk_dir(channel: Optional[str] = None) -> int:
    """登记 apks 目录下的 APK。

    - apks/inbox/*.apk：解析包名与 versionCode，自动移动到 apks/<包名>/<versionCode>.apk
    - apks/<包名>/<versionCode>.apk：按路径登记
    """
    channel = channel or config.DEFAULT_CHANNEL
    added = 0

    inbox = config.APK_DIR / "inbox"
    inbox.mkdir(parents=True, exist_ok=True)

    for apk in sorted(inbox.glob("*.apk")):
        meta = apkmeta.read_apk_meta(apk)
        package = meta.get("package")
        version_code = meta.get("version_code")
        if not isinstance(package, str) or not package or not isinstance(version_code, int):
            continue

        target_dir = config.APK_DIR / package
        target_dir.mkdir(parents=True, exist_ok=True)
        target = target_dir / f"{version_code}.apk"

        if target.exists():
            with target.open("rb") as published_file, apk.open("rb") as inbox_file:
                matches = hashlib.file_digest(published_file, "sha256").digest() == hashlib.file_digest(
                    inbox_file, "sha256"
                ).digest()
            if not matches:
                logger.warning(
                    "Conflicting APK retained in inbox: %s (%s version %s)",
                    apk.name, package, version_code,
                )
                continue
            apk.unlink()
        else:
            apk.replace(target)

        if _register_release(package, version_code, target, meta, channel):
            added += 1

    for package_dir in sorted(config.APK_DIR.iterdir()):
        if not package_dir.is_dir() or package_dir.name == "inbox":
            continue
        package = package_dir.name

        for apk in sorted(package_dir.glob("*.apk")):
            try:
                version_code = int(apk.stem)
            except ValueError:
                continue
            if _release_exists(package, version_code, channel):
                continue
            if _register_release(package, version_code, apk, apkmeta.read_apk_meta(apk), channel):
                added += 1

    return added
