import hashlib
import struct
import subprocess
import tempfile
import unittest
from pathlib import Path

from create_manifest import build_payload, MANIFEST_FORMAT


class ManifestToolTests(unittest.TestCase):
    def test_payload_fields_and_digest(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            artifact = root / "update.pkg"
            artifact.write_bytes(b"example signed package")
            payload = build_payload(artifact, 17, 3)
            magic, fmt, arch, reserved, version, epoch, size, digest = struct.unpack(
                MANIFEST_FORMAT, payload
            )
            self.assertEqual((magic, fmt, arch, reserved), (b"ATUP", 1, 1, 0))
            self.assertEqual((version, epoch, size), (17, 3, artifact.stat().st_size))
            self.assertEqual(digest, hashlib.sha256(artifact.read_bytes()).digest())
            self.assertEqual(len(payload), 64)

    def test_payload_rejects_invalid_versions_and_empty_files(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            artifact = root / "empty.pkg"
            artifact.write_bytes(b"")
            with self.assertRaises(ValueError):
                build_payload(artifact, 1, 0)
            artifact.write_bytes(b"x")
            with self.assertRaises(ValueError):
                build_payload(artifact, 0, 0)

    def test_openssl_ed25519_sign_and_verify(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            private_key = root / "private.pem"
            public_key = root / "public.pem"
            artifact = root / "update.pkg"
            payload_file = root / "manifest.bin"
            signature_file = root / "manifest.sig"
            artifact.write_bytes(b"OTA release test package")
            subprocess.run(
                ["openssl", "genpkey", "-algorithm", "ED25519",
                 "-out", str(private_key)], check=True,
                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL
            )
            subprocess.run(
                ["openssl", "pkey", "-in", str(private_key), "-pubout",
                 "-out", str(public_key)], check=True,
                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL
            )
            payload_file.write_bytes(build_payload(artifact, 2, 1))
            subprocess.run(
                ["openssl", "pkeyutl", "-sign", "-rawin", "-inkey",
                 str(private_key), "-in", str(payload_file),
                 "-out", str(signature_file)], check=True,
                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL
            )
            self.assertEqual(signature_file.stat().st_size, 64)
            subprocess.run(
                ["openssl", "pkeyutl", "-verify", "-rawin", "-pubin",
                 "-inkey", str(public_key), "-in", str(payload_file),
                 "-sigfile", str(signature_file)], check=True,
                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL
            )
            damaged = bytearray(payload_file.read_bytes())
            damaged[8] ^= 1
            payload_file.write_bytes(damaged)
            rejected = subprocess.run(
                ["openssl", "pkeyutl", "-verify", "-rawin", "-pubin",
                 "-inkey", str(public_key), "-in", str(payload_file),
                 "-sigfile", str(signature_file)],
                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL
            )
            self.assertNotEqual(rejected.returncode, 0)


if __name__ == "__main__":
    unittest.main()
