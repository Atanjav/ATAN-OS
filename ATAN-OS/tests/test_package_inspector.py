import hashlib
import importlib.util
import json
import stat
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

ROOT = Path(__file__).parents[1]
TOOLS = ROOT / "tools"
sys.path.insert(0, str(TOOLS))

def load_module(name, filename):
    spec = importlib.util.spec_from_file_location(name, TOOLS / filename)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module

checker = load_module("atan_manifest_check", "atan_manifest_check.py")
inspector = load_module("atan_package_inspect", "atan_package_inspect.py")

class PackageInspectorTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.package = Path(self.temp.name) / "sample.atanpkg"
        self.payload = b"ATAN sample application payload\n"
        self.manifest = {
            "format": "atan-package",
            "format_version": 1,
            "app_id": "org.atan.example",
            "name": {"ar": "تطبيق تجريبي"},
            "version": "1.0.0",
            "release": "stable",
            "publisher": {"id": "atan-official", "name": "ATAN"},
            "atan_api": {"min": "1.0", "max": "1.x"},
            "entrypoint": "bin/example",
            "permissions": [],
            "files": [{
                "path": "bin/example",
                "size": len(self.payload),
                "sha256": hashlib.sha256(self.payload).hexdigest()
            }]
        }

    def write_zip(self, entries):
        with zipfile.ZipFile(self.package, "w", zipfile.ZIP_DEFLATED) as zf:
            for name, data in entries:
                zf.writestr(name, data)

    def valid_entries(self):
        return [
            ("manifest.json", json.dumps(self.manifest).encode("utf-8")),
            ("payload/bin/example", self.payload),
        ]

    def test_accepts_valid_package_without_extraction(self):
        self.write_zip(self.valid_entries())
        result = inspector.inspect_package(self.package)
        self.assertEqual(result["status"], "valid_structure_and_hashes")
        self.assertEqual(result["verified_payload_files"], 1)
        self.assertFalse(result["signature_verified"])
        self.assertFalse(result["installed"])

    def test_rejects_missing_payload(self):
        self.write_zip([self.valid_entries()[0]])
        with self.assertRaises(inspector.PackageError):
            inspector.inspect_package(self.package)

    def test_rejects_unlisted_extra_file(self):
        entries = self.valid_entries() + [("payload/extra.txt", b"extra")]
        self.write_zip(entries)
        with self.assertRaises(inspector.PackageError):
            inspector.inspect_package(self.package)

    def test_rejects_payload_hash_mismatch(self):
        entries = [
            self.valid_entries()[0],
            ("payload/bin/example", b"tampered")
        ]
        self.write_zip(entries)
        with self.assertRaises(inspector.PackageError):
            inspector.inspect_package(self.package)

    def test_rejects_payload_size_mismatch(self):
        self.manifest["files"][0]["size"] += 1
        self.write_zip(self.valid_entries())
        with self.assertRaises(inspector.PackageError):
            inspector.inspect_package(self.package)

    def test_rejects_duplicate_zip_names(self):
        entries = self.valid_entries() + [("payload/bin/example", self.payload)]
        self.write_zip(entries)
        with self.assertRaises(inspector.PackageError):
            inspector.inspect_package(self.package)

    def test_rejects_zip_slip(self):
        entries = self.valid_entries() + [("../outside", b"bad")]
        self.write_zip(entries)
        with self.assertRaises(inspector.PackageError):
            inspector.inspect_package(self.package)

    def test_rejects_absolute_zip_path(self):
        entries = self.valid_entries() + [("/outside", b"bad")]
        self.write_zip(entries)
        with self.assertRaises(inspector.PackageError):
            inspector.inspect_package(self.package)

    def test_rejects_backslash_zip_path(self):
        entries = self.valid_entries() + [(r"payload\..\outside", b"bad")]
        self.write_zip(entries)
        with self.assertRaises(inspector.PackageError):
            inspector.inspect_package(self.package)

    def test_rejects_file_directory_conflict(self):
        entries = self.valid_entries() + [("payload/bin/example/child", b"bad")]
        self.write_zip(entries)
        with self.assertRaises(inspector.PackageError):
            inspector.inspect_package(self.package)

    def test_rejects_symlink_entry(self):
        with zipfile.ZipFile(self.package, "w", zipfile.ZIP_DEFLATED) as zf:
            for name, data in self.valid_entries():
                zf.writestr(name, data)
            link = zipfile.ZipInfo("payload/link")
            link.create_system = 3
            link.external_attr = (stat.S_IFLNK | 0o777) << 16
            zf.writestr(link, "target")
        with self.assertRaises(inspector.PackageError):
            inspector.inspect_package(self.package)

    def test_rejects_duplicate_manifest_json_keys(self):
        raw = b'{"format":"atan-package","format":"other"}'
        self.write_zip([
            ("manifest.json", raw),
            ("payload/bin/example", self.payload)
        ])
        with self.assertRaises(inspector.PackageError):
            inspector.inspect_package(self.package)

if __name__ == "__main__":
    unittest.main()
