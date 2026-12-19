#!/usr/bin/env python3
"""Validate an ATAN OS package manifest (stdlib only; no installation is performed)."""
import argparse
import json
import re
import sys
from pathlib import Path
from urllib.parse import urlparse

APP_ID = re.compile(r"^[a-z][a-z0-9]*(?:[.-][a-z0-9]+)+(?:\.[a-z][a-z0-9]*)+$")
SEMVER = re.compile(r"^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)(?:-[0-9A-Za-z.-]+)?(?:\+[0-9A-Za-z.-]+)?$")
API_MIN = re.compile(r"^[0-9]+\.[0-9]+$")
API_MAX = re.compile(r"^(?:[0-9]+\.[0-9]+|[0-9]+\.x)$")
PUBLISHER_ID = re.compile(r"^[a-z0-9][a-z0-9._-]{1,63}$")
PERMISSION = re.compile(r"^[a-z][a-z0-9]*(?:\.[a-z][a-z0-9_]*)+$")
LOCALE = re.compile(r"^[a-z]{2,3}(?:-[A-Z]{2})?$")
SHA256 = re.compile(r"^[a-fA-F0-9]{64}$")
PATH_CHARS = re.compile(r"^[A-Za-z0-9._/-]+$")

def unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("duplicate JSON key: " + key)
        result[key] = value
    return result

def fail(errors, where, message):
    errors.append(f"{where}: {message}")

def check_payload_path(value, where, errors):
    if not isinstance(value, str) or not value or len(value) > 512:
        fail(errors, where, "must be a non-empty path of at most 512 characters")
        return
    parts = value.split("/")
    if (value.startswith("/") or "\\" in value or "//" in value or
        any(part in ("", ".", "..") for part in parts) or
        not PATH_CHARS.fullmatch(value)):
        fail(errors, where, "unsafe or invalid relative payload path")

def validate(data):
    errors = []
    if not isinstance(data, dict):
        return ["manifest: top-level JSON value must be an object"]
    required = {"format","format_version","app_id","name","version","release","publisher","atan_api","entrypoint","permissions","files"}
    optional = {"description","icon","homepage","license","dependencies"}
    for key in sorted(required - data.keys()):
        fail(errors, "manifest", f"missing required field '{key}'")
    for key in sorted(data.keys() - required - optional):
        fail(errors, "manifest", f"unknown field '{key}'")
    if data.get("format") != "atan-package":
        fail(errors, "format", "must equal 'atan-package'")
    if type(data.get("format_version")) is not int or data.get("format_version") != 1:
        fail(errors, "format_version", "must be integer 1")
    app_id = data.get("app_id")
    if not isinstance(app_id, str) or len(app_id) > 255 or not APP_ID.fullmatch(app_id):
        fail(errors, "app_id", "must be a reverse-DNS identifier")
    for field in ("name", "description"):
        if field not in data:
            continue
        value = data[field]
        if not isinstance(value, dict) or not 1 <= len(value) <= 32:
            fail(errors, field, "must be a non-empty localized text object")
            continue
        for locale, text in value.items():
            if not LOCALE.fullmatch(locale) or not isinstance(text, str) or not text.strip() or len(text) > 512:
                fail(errors, f"{field}.{locale}", "invalid locale or text (1..512 characters required)")
    version = data.get("version")
    if not isinstance(version, str) or len(version) > 128 or not SEMVER.fullmatch(version):
        fail(errors, "version", "must be a SemVer version")
    if data.get("release") not in ("stable", "beta", "alpha", "development"):
        fail(errors, "release", "must be stable, beta, alpha, or development")
    publisher = data.get("publisher")
    if not isinstance(publisher, dict):
        fail(errors, "publisher", "must be an object")
    else:
        if set(publisher) != {"id","name"}:
            fail(errors, "publisher", "must contain only id and name")
        if not isinstance(publisher.get("id"), str) or not PUBLISHER_ID.fullmatch(publisher.get("id","")):
            fail(errors, "publisher.id", "invalid publisher identifier")
        if not isinstance(publisher.get("name"), str) or not publisher.get("name","").strip() or len(publisher.get("name","")) > 128:
            fail(errors, "publisher.name", "must contain 1..128 characters")
    api = data.get("atan_api")
    if not isinstance(api, dict):
        fail(errors, "atan_api", "must be an object")
    else:
        if set(api) != {"min","max"}:
            fail(errors, "atan_api", "must contain only min and max")
        if not isinstance(api.get("min"), str) or not API_MIN.fullmatch(api.get("min","")):
            fail(errors, "atan_api.min", "expected MAJOR.MINOR")
        if not isinstance(api.get("max"), str) or not API_MAX.fullmatch(api.get("max","")):
            fail(errors, "atan_api.max", "expected MAJOR.MINOR or MAJOR.x")
    check_payload_path(data.get("entrypoint"), "entrypoint", errors)
    permissions = data.get("permissions")
    if not isinstance(permissions, list):
        fail(errors, "permissions", "must be an array")
    else:
        seen = set()
        for i, item in enumerate(permissions):
            where = f"permissions[{i}]"
            if not isinstance(item, dict) or set(item) != {"name","reason"}:
                fail(errors, where, "must contain only name and reason")
                continue
            name, reason = item["name"], item["reason"]
            if not isinstance(name, str) or len(name) > 128 or not PERMISSION.fullmatch(name):
                fail(errors, where+".name", "invalid permission name")
            elif name in seen:
                fail(errors, where+".name", "duplicate permission")
            seen.add(name)
            if not isinstance(reason, str) or not reason.strip() or len(reason) > 500:
                fail(errors, where+".reason", "must contain 1..500 characters")
    files = data.get("files")
    file_paths = set()
    if not isinstance(files, list) or not files:
        fail(errors, "files", "must be a non-empty array")
    else:
        for i, item in enumerate(files):
            where = f"files[{i}]"
            if not isinstance(item, dict) or set(item) != {"path","size","sha256"}:
                fail(errors, where, "must contain only path, size, and sha256")
                continue
            path = item["path"]
            check_payload_path(path, where+".path", errors)
            if isinstance(path, str):
                if path in file_paths:
                    fail(errors, where+".path", "duplicate file path")
                file_paths.add(path)
            if type(item["size"]) is not int or item["size"] < 0:
                fail(errors, where+".size", "must be a non-negative integer")
            if not isinstance(item["sha256"], str) or not SHA256.fullmatch(item["sha256"]):
                fail(errors, where+".sha256", "must be 64 hexadecimal characters")
    if isinstance(data.get("entrypoint"), str) and data["entrypoint"] not in file_paths:
        fail(errors, "entrypoint", "must reference a path listed in files")
    if "icon" in data:
        check_payload_path(data["icon"], "icon", errors)
        if isinstance(data["icon"], str) and data["icon"] not in file_paths:
            fail(errors, "icon", "must reference a path listed in files")
    if "homepage" in data:
        url = data["homepage"]
        parsed = urlparse(url) if isinstance(url, str) else None
        if not isinstance(url, str) or len(url) > 2048 or parsed.scheme not in ("https","http") or not parsed.netloc:
            fail(errors, "homepage", "must be an absolute HTTP(S) URL")
    if "license" in data and (not isinstance(data["license"], str) or not data["license"].strip() or len(data["license"]) > 128):
        fail(errors, "license", "must contain 1..128 characters")
    if "dependencies" in data:
        deps = data["dependencies"]
        if not isinstance(deps, list):
            fail(errors, "dependencies", "must be an array")
        else:
            dep_ids = set()
            for i, dep in enumerate(deps):
                where = f"dependencies[{i}]"
                if not isinstance(dep, dict) or set(dep) != {"app_id","version"}:
                    fail(errors, where, "must contain only app_id and version")
                    continue
                did, constraint = dep["app_id"], dep["version"]
                if not isinstance(did, str) or len(did) > 255 or not APP_ID.fullmatch(did):
                    fail(errors, where+".app_id", "invalid reverse-DNS identifier")
                elif did in dep_ids:
                    fail(errors, where+".app_id", "duplicate dependency")
                dep_ids.add(did)
                if not isinstance(constraint, str) or not constraint.strip() or len(constraint) > 128:
                    fail(errors, where+".version", "must be a non-empty version constraint")
    return errors

def main():
    parser = argparse.ArgumentParser(description="Check an ATAN package manifest; does not install packages.")
    parser.add_argument("manifest", type=Path, help="path to manifest.json")
    args = parser.parse_args()
    try:
        data = json.loads(args.manifest.read_text(encoding="utf-8"), object_pairs_hook=unique_object)
    except (OSError, UnicodeError, json.JSONDecodeError, ValueError) as exc:
        print(f"INVALID: cannot read manifest: {exc}", file=sys.stderr)
        return 2
    errors = validate(data)
    if errors:
        for error in errors:
            print("ERROR: " + error, file=sys.stderr)
        print(f"INVALID: {len(errors)} error(s)")
        return 1
    print("VALID: manifest structure accepted (package not installed or trusted)")
    return 0

if __name__ == "__main__":
    raise SystemExit(main())
