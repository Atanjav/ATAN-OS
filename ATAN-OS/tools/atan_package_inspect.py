#!/usr/bin/env python3
"""Safely inspect an ATAN .atanpkg ZIP without extracting files or installing apps."""
import argparse
import hashlib
import json
import re
import stat
import sys
import zipfile
import zlib
from pathlib import Path

from atan_manifest_check import unique_object, validate as validate_manifest

MAX_ARCHIVE_BYTES = 300 * 1024 * 1024
MAX_ENTRIES = 2048
MAX_MANIFEST_BYTES = 256 * 1024
MAX_FILE_BYTES = 64 * 1024 * 1024
MAX_TOTAL_BYTES = 256 * 1024 * 1024
MAX_COMPRESSION_RATIO = 100
MAX_HASHES_BYTES = 1024 * 1024
MAX_SIGNATURE_BYTES = 16 * 1024
CHUNK_SIZE = 1024 * 1024
SAFE_PATH = re.compile(r"^[A-Za-z0-9._/-]+$")

class PackageError(Exception):
    """Raised when a package violates the inspection policy."""

def fail(message):
    raise PackageError(message)

def safe_archive_name(name, is_dir):
    if not isinstance(name, str) or not name or "\x00" in name:
        fail("empty or invalid ZIP entry name")
    if "\\" in name or name.startswith("/") or not SAFE_PATH.fullmatch(name):
        fail(f"unsafe ZIP entry path: {name!r}")
    path = name[:-1] if is_dir and name.endswith("/") else name
    if not path or path.endswith("/") or "//" in path:
        fail(f"non-canonical ZIP entry path: {name!r}")
    parts = path.split("/")
    if any(part in ("", ".", "..") for part in parts):
        fail(f"unsafe ZIP entry path: {name!r}")
    if len(path) > 512:
        fail(f"ZIP entry path is too long: {name!r}")
    if is_dir and not name.endswith("/"):
        fail(f"directory entry lacks trailing slash: {name!r}")
    if not is_dir and name.endswith("/"):
        fail(f"file entry has directory suffix: {name!r}")
    return path

def check_file_type(info):
    mode = (info.external_attr >> 16) & 0xFFFF
    kind = stat.S_IFMT(mode)
    if info.create_system == 3 and kind not in (0, stat.S_IFREG, stat.S_IFDIR):
        fail(f"symlink or special file is forbidden: {info.filename!r}")
    if info.is_dir() and kind == stat.S_IFREG:
        fail(f"directory entry has regular-file mode: {info.filename!r}")
    if not info.is_dir() and kind == stat.S_IFDIR:
        fail(f"file entry has directory mode: {info.filename!r}")

def read_bounded(zf, info, limit, label):
    if info.file_size > limit:
        fail(f"{label} exceeds its size limit")
    data = bytearray()
    with zf.open(info, "r") as stream:
        while True:
            chunk = stream.read(min(CHUNK_SIZE, limit + 1 - len(data)))
            if not chunk:
                break
            data.extend(chunk)
            if len(data) > limit:
                fail(f"{label} exceeds its size limit")
    if len(data) != info.file_size:
        fail(f"{label} size differs from ZIP metadata")
    return bytes(data)

def hash_entry(zf, info, expected_size, expected_hash, label):
    digest = hashlib.sha256()
    actual_size = 0
    with zf.open(info, "r") as stream:
        while True:
            chunk = stream.read(CHUNK_SIZE)
            if not chunk:
                break
            actual_size += len(chunk)
            if actual_size > expected_size or actual_size > MAX_FILE_BYTES:
                fail(f"{label} expanded beyond its declared size")
            digest.update(chunk)
    if actual_size != expected_size:
        fail(f"{label} size mismatch: expected {expected_size}, got {actual_size}")
    actual_hash = digest.hexdigest()
    if actual_hash.lower() != expected_hash.lower():
        fail(f"{label} SHA-256 mismatch")
    return actual_size

def inspect_package(package_path):
    package_path = Path(package_path)
    try:
        archive_size = package_path.stat().st_size
    except OSError as exc:
        fail(f"cannot stat package: {exc}")
    if archive_size > MAX_ARCHIVE_BYTES:
        fail("compressed package exceeds the archive size limit")
    try:
        if not zipfile.is_zipfile(package_path):
            fail("input is not a valid ZIP archive")
    except OSError as exc:
        fail(f"cannot inspect ZIP file: {exc}")

    try:
        with zipfile.ZipFile(package_path, "r") as zf:
            infos = zf.infolist()
            if not infos or len(infos) > MAX_ENTRIES:
                fail("ZIP entry count is empty or exceeds the limit")

            by_path = {}
            directories = set()
            declared_total = 0
            for info in infos:
                is_dir = info.is_dir()
                path = safe_archive_name(info.filename, is_dir)
                if path in by_path or path in directories:
                    fail(f"duplicate ZIP entry: {path!r}")
                check_file_type(info)
                if info.flag_bits & 0x1:
                    fail(f"encrypted ZIP entries are not supported: {path!r}")
                if info.compress_type not in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED):
                    fail(f"unsupported ZIP compression method: {path!r}")
                if info.file_size < 0 or info.compress_size < 0:
                    fail(f"negative ZIP size metadata: {path!r}")
                if not is_dir:
                    ratio = info.file_size / max(info.compress_size, 1)
                    if ratio > MAX_COMPRESSION_RATIO:
                        fail(f"compression ratio exceeds limit: {path!r}")
                    declared_total += info.file_size
                    if declared_total > MAX_TOTAL_BYTES:
                        fail("total uncompressed package size exceeds the limit")
                    by_path[path] = info
                else:
                    directories.add(path)

            all_paths = set(by_path) | directories
            for path in all_paths:
                parts = path.split("/")
                for index in range(1, len(parts)):
                    parent = "/".join(parts[:index])
                    if parent in by_path:
                        fail(f"file/directory path conflict: {parent!r}")

            manifest_info = by_path.get("manifest.json")
            if manifest_info is None:
                fail("manifest.json is missing from the ZIP root")
            manifest_bytes = read_bounded(zf, manifest_info, MAX_MANIFEST_BYTES, "manifest.json")
            try:
                manifest = json.loads(
                    manifest_bytes.decode("utf-8"),
                    object_pairs_hook=unique_object
                )
            except (UnicodeError, json.JSONDecodeError, ValueError) as exc:
                fail(f"manifest.json is invalid: {exc}")

            manifest_errors = validate_manifest(manifest)
            if manifest_errors:
                fail("manifest validation failed: " + "; ".join(manifest_errors))

            expected = {}
            for item in manifest["files"]:
                rel = item["path"]
                archive_name = "payload/" + rel
                if archive_name in expected:
                    fail(f"duplicate manifest payload path: {rel!r}")
                expected[archive_name] = item

            actual_payload = {
                path for path in by_path
                if path.startswith("payload/")
            }
            if actual_payload != set(expected):
                missing = sorted(set(expected) - actual_payload)
                extra = sorted(actual_payload - set(expected))
                fail(f"payload file set mismatch; missing={missing}, extra={extra}")

            allowed_files = {"manifest.json"} | set(expected)
            metadata_limits = {
                "META-INF/atan/file-hashes.json": MAX_HASHES_BYTES,
                "META-INF/atan/signature.ed25519": MAX_SIGNATURE_BYTES,
            }
            for path in by_path:
                if path not in allowed_files and path not in metadata_limits:
                    fail(f"unexpected file outside manifest payload: {path!r}")
                if path in metadata_limits:
                    read_bounded(zf, by_path[path], metadata_limits[path], path)

            for directory in directories:
                if directory not in ("payload", "META-INF", "META-INF/atan") and not directory.startswith("payload/"):
                    fail(f"unexpected directory in package: {directory!r}")

            verified = []
            for archive_name, item in expected.items():
                info = by_path[archive_name]
                if info.file_size > MAX_FILE_BYTES:
                    fail(f"payload file exceeds per-file size limit: {archive_name!r}")
                if info.file_size != item["size"]:
                    fail(f"{archive_name}: ZIP size differs from manifest")
                hash_entry(zf, info, item["size"], item["sha256"], archive_name)
                verified.append(archive_name)

            return {
                "status": "valid_structure_and_hashes",
                "app_id": manifest["app_id"],
                "version": manifest["version"],
                "publisher": manifest["publisher"]["name"],
                "verified_payload_files": len(verified),
                "verified_payload_bytes": sum(expected[p]["size"] for p in expected),
                "metadata_present": sorted(set(by_path) & set(metadata_limits)),
                "signature_verified": False,
                "installed": False,
            }
    except (OSError, EOFError, zlib.error, zipfile.BadZipFile, zipfile.LargeZipFile, RuntimeError) as exc:
        fail(f"cannot safely read ZIP archive: {exc}")

def main():
    parser = argparse.ArgumentParser(
        description="Inspect an ATAN .atanpkg archive without extracting or installing it."
    )
    parser.add_argument("package", type=Path, help="path to .atanpkg ZIP archive")
    args = parser.parse_args()
    try:
        result = inspect_package(args.package)
    except PackageError as exc:
        print(f"INVALID: {exc}", file=sys.stderr)
        return 1
    print(json.dumps(result, ensure_ascii=False, indent=2))
    return 0

if __name__ == "__main__":
    raise SystemExit(main())
