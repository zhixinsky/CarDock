import logging
import re
import shutil
import subprocess
import zipfile
from pathlib import Path

from . import config

logger = logging.getLogger(__name__)
LABEL = re.compile(r"^application-label(?::|-(\S+):)'(.*)'$")
ICON = re.compile(r"^application-icon-(\d+):'([^']+)'$")
APPLICATION_ICON = re.compile(r"^application: .* icon='([^']+)'")
SUPPORTED_IMAGES = {".png", ".webp", ".jpg", ".jpeg"}
MAX_ICON_SIZE = 1024 * 1024
EXTRACTOR_REVISION = 2
RESOURCE = re.compile(r"^\s*resource (0x[0-9a-fA-F]+)\s+[^:]+:\S+.*$")
RESOURCE_PATH = re.compile(r'^\s*\(string(?:8|16)?\) "(res/[^"]+)"\s*$')


def available() -> bool:
    return shutil.which("aapt") is not None


def read(apk: Path, sha256: str) -> tuple[str, str]:
    """Extract the APK's preferred Chinese label and best available raster icon."""
    try:
        output = dump(apk, "badging")
        labels = {}
        icons = []
        for line in output.splitlines():
            if match := LABEL.match(line):
                labels[match[1] or ""] = match[2].strip()
            elif match := ICON.match(line):
                icons.append((int(match[1]), match[2]))
            elif match := APPLICATION_ICON.match(line):
                icons.append((0, match[1]))
        chinese = [label for locale, label in labels.items() if locale.startswith("zh") and label]
        label = labels.get("zh-CN") or labels.get("zh-Hans") or next(iter(chinese), "") or labels.get("", "")
        icon = extract_icon(apk, sha256, icons)
        if not icon and any(Path(name).suffix.lower() == ".xml" for _, name in icons):
            try:
                icon = extract_icon(apk, sha256, raster_variants(apk, icons))
            except (OSError, subprocess.SubprocessError, zipfile.BadZipFile):
                logger.warning("Could not resolve adaptive icon in %s", apk.name, exc_info=True)
        return label, icon
    except (OSError, subprocess.SubprocessError, zipfile.BadZipFile):
        logger.warning("Could not extract display metadata from %s", apk.name, exc_info=True)
        return "", ""


def dump(apk: Path, kind: str) -> str:
    flags = ["--values"] if kind == "resources" else []
    return subprocess.run(
        ["aapt", "dump", *flags, kind, str(apk)],
        capture_output=True, check=True, timeout=20,
    ).stdout.decode("utf-8", errors="replace")


def raster_variants(apk: Path, candidates: list[tuple[int, str]]) -> list[tuple[int, str]]:
    """Find bitmap variants of the same resource as the selected adaptive icon."""
    paths: dict[str, list[str]] = {}
    resource_id = None
    for line in dump(apk, "resources").splitlines():
        if resource := RESOURCE.match(line):
            resource_id = resource[1]
        elif line.lstrip().startswith(("spec resource ", "config ")):
            resource_id = None
        elif resource_id and (entry := RESOURCE_PATH.match(line)):
            paths.setdefault(resource_id, []).append(entry[1])

    adaptive_paths = {name for _, name in candidates if Path(name).suffix.lower() == ".xml"}
    return [(index, path) for variants in paths.values() if adaptive_paths.intersection(variants)
            for index, path in enumerate(variants) if Path(path).suffix.lower() in SUPPORTED_IMAGES]


def extract_icon(apk: Path, sha256: str, candidates: list[tuple[int, str]]) -> str:
    with zipfile.ZipFile(apk) as archive:
        if any(Path(name).suffix == ".xml" for _, name in candidates):
            # Adaptive icons can still include a legacy raster launcher icon.
            candidates.extend((0, name) for name in archive.namelist()
                              if name.startswith(("res/mipmap", "res/drawable"))
                              and Path(name).stem in {"ic_launcher", "ic_launcher_round", "app_icon", "icon"})
        for _, entry in sorted(candidates, reverse=True):
            extension = Path(entry).suffix.lower()
            if extension not in SUPPORTED_IMAGES:
                continue
            try:
                info = archive.getinfo(entry)
            except KeyError:
                continue
            if not 0 < info.file_size <= MAX_ICON_SIZE:
                continue
            name = sha256 + extension
            (config.ICON_DIR / name).write_bytes(archive.read(info))
            return name
    return ""
