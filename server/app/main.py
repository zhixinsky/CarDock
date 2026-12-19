import asyncio
import hashlib
import logging
import mimetypes
import re
import zipfile
from contextlib import asynccontextmanager, suppress
from typing import Any, Optional

from fastapi import Depends, FastAPI, File, Form, Header, HTTPException, Query, UploadFile
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel, Field

from . import config, db

PACKAGE_RE = re.compile(r"^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$")

logger = logging.getLogger(__name__)

mimetypes.add_type("application/vnd.android.package-archive", ".apk")


async def scan_inbox() -> None:
    while True:
        await asyncio.sleep(20)
        try:
            await asyncio.to_thread(db.scan_apk_dir)
        except Exception:
            logger.exception("APK inbox scan failed")


@asynccontextmanager
async def lifespan(_: FastAPI):
    db.init_db()
    await asyncio.to_thread(db.scan_apk_dir)
    scanner = asyncio.create_task(scan_inbox())
    try:
        yield
    finally:
        scanner.cancel()
        with suppress(asyncio.CancelledError):
            await scanner


app = FastAPI(title="CarDock Store API", version="0.1.0", lifespan=lifespan)
app.mount("/icons", StaticFiles(directory=str(config.ICON_DIR)), name="icons")
app.mount("/apks", StaticFiles(directory=str(config.APK_DIR)), name="apks")


class ProbeReport(BaseModel):
    device_id: str
    android_id: Optional[str] = None
    manufacturer: Optional[str] = None
    brand: Optional[str] = None
    model: Optional[str] = None
    device: Optional[str] = None
    android_release: Optional[str] = None
    sdk_int: Optional[int] = None
    abi: Optional[list[str]] = None
    app_version: Optional[str] = None
    capabilities: dict[str, Any] = Field(default_factory=dict)

    model_config = {"extra": "allow"}


class InstallEvent(BaseModel):
    device_id: str
    package: str
    version_code: Optional[int] = None
    status: str
    message: str = ""


def require_admin(x_admin_token: Optional[str] = Header(default=None)) -> None:
    if x_admin_token != config.ADMIN_TOKEN:
        raise HTTPException(status_code=401, detail="invalid admin token")


def install_channel_of(capabilities: dict[str, Any]) -> str:
    if capabilities.get("root_available"):
        return "root"
    if capabilities.get("device_owner") or capabilities.get("is_system_app"):
        return "system"
    if capabilities.get("can_request_install_packages"):
        return "package_installer"
    return "blocked"


def download_url(apk_path: str) -> str:
    base = config.PUBLIC_BASE_URL
    return f"{base}/apks/{apk_path}" if base else f"/apks/{apk_path}"


def release_payload(release: Optional[dict[str, Any]]) -> Optional[dict[str, Any]]:
    if not release:
        return None
    return {
        "package": release["package"],
        "version_code": release["version_code"],
        "version_name": release["version_name"],
        "channel": release["channel"],
        "size": release["size"],
        "sha256": release["sha256"],
        "min_sdk": release["min_sdk"],
        "changelog": release["changelog"],
        "download_url": download_url(release["apk_path"]),
    }


@app.get("/healthz")
def healthz() -> dict[str, str]:
    return {"status": "ok", "time": db.now()}


@app.post("/api/v1/probes")
def report_probe(report: ProbeReport) -> dict[str, Any]:
    payload = report.model_dump()
    capabilities = report.capabilities or {}
    channel = install_channel_of(capabilities)
    db.upsert_device(payload, channel, capabilities)

    store_release = db.latest_release(config.STORE_PACKAGE, config.DEFAULT_CHANNEL)
    return {
        "ok": True,
        "device_id": report.device_id,
        "install_channel": channel,
        "server_time": db.now(),
        "store": release_payload(store_release),
    }


@app.post("/api/v1/events")
def report_event(event: InstallEvent) -> dict[str, bool]:
    db.insert_event(event.device_id, event.package, event.version_code, event.status, event.message)
    return {"ok": True}


@app.get("/api/v1/catalog")
def get_catalog(channel: str = Query(default=config.DEFAULT_CHANNEL)) -> dict[str, Any]:
    apps = []
    for row in db.catalog(channel):
        if not row.get("version_code"):
            continue
        apps.append(
            {
                "package": row["package"],
                "name": row["name"],
                "description": row["description"],
                "icon_url": row["icon_url"] or (f'/icons/{row["icon"]}' if row["icon"] else ""),
                "version_count": row["version_count"],
                "version_code": row["version_code"],
                "version_name": row["version_name"],
                "size": row["size"],
                "sha256": row["sha256"],
                "min_sdk": row["min_sdk"],
                "changelog": row["changelog"],
                "download_url": download_url(row["apk_path"]),
            }
        )
    return {"channel": channel, "apps": apps}


@app.get("/api/v1/apps/{package}/latest")
def get_latest(package: str, channel: str = Query(default=config.DEFAULT_CHANNEL)) -> dict[str, Any]:
    release = db.latest_release(package, channel)
    if not release:
        raise HTTPException(status_code=404, detail="no release for this package")
    return release_payload(release) or {}


@app.get("/api/v1/apps/{package}/versions")
def get_versions(package: str, channel: str = Query(default=config.DEFAULT_CHANNEL)) -> dict[str, Any]:
    return {"versions": [
        release_payload(release) for release in db.list_releases(package)
        if release["channel"] == channel
    ]}


@app.get("/admin/devices")
def admin_devices(
    limit: int = Query(default=100, ge=1, le=500),
    _: None = Depends(require_admin),
) -> dict[str, Any]:
    return {"devices": db.list_devices(limit)}


@app.get("/admin/events")
def admin_events(
    device_id: Optional[str] = Query(default=None),
    limit: int = Query(default=100, ge=1, le=500),
    _: None = Depends(require_admin),
) -> dict[str, Any]:
    return {"events": db.list_events(device_id, limit)}


@app.get("/admin/apps")
def admin_apps(_: None = Depends(require_admin)) -> dict[str, Any]:
    return {"apps": db.catalog(config.DEFAULT_CHANNEL)}


@app.post("/admin/apps")
def admin_create_app(
    package: str = Form(...),
    name: str = Form(...),
    description: str = Form(default=""),
    _: None = Depends(require_admin),
) -> dict[str, bool]:
    if not PACKAGE_RE.match(package):
        raise HTTPException(status_code=400, detail="invalid package name")
    db.upsert_app(package, name, description)
    return {"ok": True}


@app.post("/admin/scan")
def admin_scan(_: None = Depends(require_admin)) -> dict[str, Any]:
    return {"ok": True, "added": db.scan_apk_dir()}


@app.get("/admin/releases")
def admin_releases(package: str = Query(...), _: None = Depends(require_admin)) -> dict[str, Any]:
    return {"releases": [dict(item, download_url=download_url(item["apk_path"])) for item in db.list_releases(package)]}


@app.post("/admin/releases")
async def admin_upload_release(
    package: str = Form(...),
    version_code: int = Form(...),
    version_name: str = Form(...),
    channel: str = Form(default=config.DEFAULT_CHANNEL),
    min_sdk: int = Form(default=21),
    changelog: str = Form(default=""),
    rollout: int = Form(default=100),
    name: Optional[str] = Form(default=None),
    file: UploadFile = File(...),
    _: None = Depends(require_admin),
) -> dict[str, Any]:
    if not PACKAGE_RE.match(package):
        raise HTTPException(status_code=400, detail="invalid package name")

    target_dir = config.APK_DIR / package
    target_dir.mkdir(parents=True, exist_ok=True)
    final_path = target_dir / f"{version_code}.apk"
    temp_path = target_dir / f"{version_code}.apk.part"

    digest = hashlib.sha256()
    size = 0
    with temp_path.open("wb") as out:
        while True:
            chunk = await file.read(1024 * 1024)
            if not chunk:
                break
            digest.update(chunk)
            size += len(chunk)
            out.write(chunk)

    if size == 0:
        temp_path.unlink(missing_ok=True)
        raise HTTPException(status_code=400, detail="empty file")

    if not zipfile.is_zipfile(temp_path):
        temp_path.unlink(missing_ok=True)
        raise HTTPException(status_code=400, detail="uploaded file is not an APK (zip)")

    temp_path.replace(final_path)
    apk_path = f"{package}/{version_code}.apk"

    db.upsert_app(package, name)
    release_id = db.insert_release(
        package=package,
        version_code=version_code,
        version_name=version_name,
        channel=channel,
        apk_path=apk_path,
        size=size,
        sha256=digest.hexdigest(),
        min_sdk=min_sdk,
        changelog=changelog,
        rollout=rollout,
    )

    return {
        "ok": True,
        "id": release_id,
        "package": package,
        "version_code": version_code,
        "size": size,
        "sha256": digest.hexdigest(),
        "download_url": download_url(apk_path),
    }
