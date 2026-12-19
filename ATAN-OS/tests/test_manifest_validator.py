import copy
import importlib.util
import unittest
from pathlib import Path

MODULE_PATH = Path(__file__).parents[1] / "tools" / "atan_manifest_check.py"
spec = importlib.util.spec_from_file_location("atan_manifest_check", MODULE_PATH)
checker = importlib.util.module_from_spec(spec)
spec.loader.exec_module(checker)

VALID = {
    "format": "atan-package",
    "format_version": 1,
    "app_id": "org.atan.example",
    "name": {"ar": "تطبيق تجريبي", "en": "Example App"},
    "version": "1.0.0",
    "release": "stable",
    "publisher": {"id": "atan-official", "name": "ATAN"},
    "atan_api": {"min": "1.0", "max": "1.x"},
    "entrypoint": "bin/example",
    "permissions": [],
    "files": [{
        "path": "bin/example",
        "size": 4096,
        "sha256": "a" * 64
    }]
}

class ManifestValidatorTests(unittest.TestCase):
    def test_valid_manifest(self):
        self.assertEqual(checker.validate(copy.deepcopy(VALID)), [])

    def test_rejects_parent_path(self):
        data = copy.deepcopy(VALID)
        data["entrypoint"] = "../outside"
        self.assertTrue(any("unsafe" in e for e in checker.validate(data)))

    def test_rejects_bad_hash(self):
        data = copy.deepcopy(VALID)
        data["files"][0]["sha256"] = "xyz"
        self.assertTrue(any("sha256" in e for e in checker.validate(data)))

    def test_rejects_unlisted_entrypoint(self):
        data = copy.deepcopy(VALID)
        data["entrypoint"] = "bin/missing"
        self.assertTrue(any("listed in files" in e for e in checker.validate(data)))

    def test_rejects_unknown_field(self):
        data = copy.deepcopy(VALID)
        data["is_root"] = True
        self.assertTrue(any("unknown field" in e for e in checker.validate(data)))

    def test_rejects_duplicate_paths(self):
        data = copy.deepcopy(VALID)
        data["files"].append(copy.deepcopy(data["files"][0]))
        self.assertTrue(any("duplicate file path" in e for e in checker.validate(data)))

    def test_rejects_boolean_as_integer(self):
        data = copy.deepcopy(VALID)
        data["files"][0]["size"] = True
        self.assertTrue(any("non-negative integer" in e for e in checker.validate(data)))


    def test_rejects_dot_segment(self):
        data = copy.deepcopy(VALID)
        data["entrypoint"] = "bin/./example"
        self.assertTrue(any("unsafe" in e for e in checker.validate(data)))

    def test_rejects_trailing_slash(self):
        data = copy.deepcopy(VALID)
        data["files"][0]["path"] = "bin/example/"
        self.assertTrue(any("unsafe" in e for e in checker.validate(data)))

    def test_rejects_invalid_dependency_id(self):
        data = copy.deepcopy(VALID)
        data["dependencies"] = [{"app_id": "not-valid", "version": "1.x"}]
        self.assertTrue(any("dependencies[0].app_id" in e for e in checker.validate(data)))

    def test_rejects_duplicate_json_keys(self):
        with self.assertRaises(ValueError):
            checker.unique_object([("format", "atan-package"), ("format", "other")])

if __name__ == "__main__":
    unittest.main()
