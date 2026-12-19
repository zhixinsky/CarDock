"""从 APK 的二进制 AndroidManifest.xml 中读取包名与版本信息。"""

import struct
import zipfile
from typing import Any

RES_STRING_POOL = 0x0001
RES_XML_RESOURCE_MAP = 0x0180
RES_XML_START_ELEMENT = 0x0102

TYPE_STRING = 0x03
TYPE_INT_DEC = 0x10
TYPE_INT_HEX = 0x11
TYPE_INT_BOOLEAN = 0x12

ATTR_VERSION_CODE = 0x0101021B
ATTR_VERSION_NAME = 0x0101021C
ATTR_MIN_SDK = 0x0101020C

ATTR_NAMES = {
    ATTR_VERSION_CODE: "versionCode",
    ATTR_VERSION_NAME: "versionName",
    ATTR_MIN_SDK: "minSdkVersion",
}


def read_apk_meta(path) -> dict[str, Any]:
    """读取 APK 的 package / version_code / version_name / min_sdk，失败返回空字典。"""
    try:
        with zipfile.ZipFile(path) as archive:
            data = archive.read("AndroidManifest.xml")
    except (KeyError, zipfile.BadZipFile, OSError):
        return {}

    meta = parse_manifest(data)
    return meta


def parse_manifest(data: bytes) -> dict[str, Any]:
    strings: list[str] = []
    resource_map: list[int] = []
    result: dict[str, Any] = {}

    offset = 8
    total = len(data)
    while offset + 8 <= total:
        chunk_type, header_size, chunk_size = struct.unpack_from("<HHI", data, offset)
        if chunk_size <= 0:
            break

        if chunk_type == RES_STRING_POOL:
            strings = _parse_string_pool(data, offset, header_size, chunk_size)
        elif chunk_type == RES_XML_RESOURCE_MAP:
            count = (chunk_size - header_size) // 4
            resource_map = list(struct.unpack_from(f"<{count}I", data, offset + header_size))
        elif chunk_type == RES_XML_START_ELEMENT:
            parsed = _parse_start_element(data, offset, strings, resource_map)
            if parsed:
                name, attrs = parsed
                if name == "manifest" and "package" not in result:
                    result["package"] = attrs.get("package")
                    result["version_code"] = attrs.get("versionCode")
                    result["version_name"] = attrs.get("versionName")
                elif name == "uses-sdk" and "min_sdk" not in result:
                    result["min_sdk"] = attrs.get("minSdkVersion")

        offset += chunk_size

    return result


def _parse_string_pool(data: bytes, offset: int, header_size: int, chunk_size: int) -> list[str]:
    count, _style_count, flags, strings_start, _styles_start = struct.unpack_from("<IIIII", data, offset + 8)
    utf8 = bool(flags & 0x100)
    offsets = struct.unpack_from(f"<{count}I", data, offset + header_size)
    base = offset + strings_start

    out: list[str] = []
    for relative in offsets:
        pos = base + relative
        try:
            if utf8:
                _, pos = _length8(data, pos)
                byte_length, pos = _length8(data, pos)
                out.append(data[pos:pos + byte_length].decode("utf-8", "replace"))
            else:
                char_length, pos = _length16(data, pos)
                out.append(data[pos:pos + char_length * 2].decode("utf-16-le", "replace"))
        except Exception:
            out.append("")
    return out


def _parse_start_element(
    data: bytes,
    offset: int,
    strings: list[str],
    resource_map: list[int],
):
    try:
        (_line, _comment, _ns, name_index, attr_start,
         attr_size, attr_count, _id, _class, _style) = struct.unpack_from("<IIIIHHHHHH", data, offset + 8)
    except struct.error:
        return None

    attrs: dict[str, Any] = {}
    pos = offset + 16 + attr_start
    for _ in range(attr_count):
        if pos + 20 > len(data):
            break
        _ns_index, attr_name_index, raw_index, _value_size, _res0, data_type, value_data = struct.unpack_from(
            "<IIIHBBI", data, pos
        )
        pos += attr_size or 20

        resource_id = resource_map[attr_name_index] if attr_name_index < len(resource_map) else 0
        key = ATTR_NAMES.get(resource_id) or _string(strings, attr_name_index)

        if data_type == TYPE_STRING:
            value: Any = _string(strings, value_data)
        elif data_type in (TYPE_INT_DEC, TYPE_INT_HEX, TYPE_INT_BOOLEAN):
            value = value_data
        elif raw_index != 0xFFFFFFFF:
            value = _string(strings, raw_index)
        else:
            value = value_data
        attrs[key] = value

    return _string(strings, name_index), attrs


def _string(strings: list[str], index: int) -> str:
    if 0 <= index < len(strings):
        return strings[index]
    return ""


def _length8(data: bytes, pos: int) -> tuple[int, int]:
    value = data[pos]
    if value & 0x80:
        return ((value & 0x7F) << 8) | data[pos + 1], pos + 2
    return value, pos + 1


def _length16(data: bytes, pos: int) -> tuple[int, int]:
    value = struct.unpack_from("<H", data, pos)[0]
    if value & 0x8000:
        return ((value & 0x7FFF) << 16) | struct.unpack_from("<H", data, pos + 2)[0], pos + 4
    return value, pos + 2
