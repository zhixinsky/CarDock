import os
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent.parent

DATA_DIR = Path(os.environ.get("DATA_DIR", BASE_DIR / "data")).resolve()
APK_DIR = DATA_DIR / "apks"
ICON_DIR = DATA_DIR / "icons"
DB_PATH = DATA_DIR / "cardock.sqlite3"

ADMIN_TOKEN = os.environ.get("ADMIN_TOKEN", "dev-token")
PUBLIC_BASE_URL = os.environ.get("PUBLIC_BASE_URL", "").rstrip("/")
DEFAULT_CHANNEL = os.environ.get("DEFAULT_CHANNEL", "stable")
STORE_PACKAGE = os.environ.get("STORE_PACKAGE", "com.cardock.store")

APK_DIR.mkdir(parents=True, exist_ok=True)
ICON_DIR.mkdir(parents=True, exist_ok=True)
