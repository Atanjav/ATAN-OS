#!/usr/bin/env python3
"""Create the canonical signed ATAN OS OTA manifest.

The Ed25519 private key is supplied by the release operator from outside the
repository. This tool never generates, stores, or uploads signing keys.
"""
from __future__ import annotations

import argparse
import hashlib
import struct
import subprocess
from pathlib import Path

MANIFEST_FORMAT = ">4sBBHQQQ32s"
MAGIC = b"ATUP"
ARCH_AARCH64 = 1


def build_payload(artifact: Path, version: int, security_epoch: int) -> bytes:
    if version <= 0 or security_epoch < 0:
        raise ValueError("version must be positive and security epoch non-negative")
    size = artifact.stat().st_size
    if size <= 0:
        raise ValueError("artifact must not be empty")
    digest = hashlib.sha256(artifact.read_bytes()).digest()
    payload = struct.pack(
        MANIFEST_FORMAT, MAGIC, 1, ARCH_AARCH64, 0,
        version, security_epoch, size, digest
    )
    if len(payload) != 64:
        raise AssertionError("internal manifest format error")
    return payload


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--artifact", required=True, type=Path)
    parser.add_argument("--version", required=True, type=int)
    parser.add_argument("--security-epoch", required=True, type=int)
    parser.add_argument("--private-key", required=True, type=Path)
    parser.add_argument("--out-dir", required=True, type=Path)
    args = parser.parse_args()

    if not args.artifact.is_file():
        parser.error("artifact file does not exist")
    if not args.private_key.is_file():
        parser.error("private key file does not exist; never commit it to Git")
    args.out_dir.mkdir(parents=True, exist_ok=True)

    payload = build_payload(args.artifact, args.version, args.security_epoch)
    manifest_path = args.out_dir / "manifest.bin"
    signature_path = args.out_dir / "manifest.sig"
    temporary_signature = args.out_dir / "manifest.sig.tmp"

    manifest_path.write_bytes(payload)
    try:
        subprocess.run(
            ["openssl", "pkeyutl", "-sign", "-rawin",
             "-inkey", str(args.private_key), "-in", str(manifest_path),
             "-out", str(temporary_signature)],
            check=True,
        )
        signature = temporary_signature.read_bytes()
        if len(signature) != 64:
            raise RuntimeError("OpenSSL did not produce a 64-byte Ed25519 signature")
        temporary_signature.replace(signature_path)
    finally:
        temporary_signature.unlink(missing_ok=True)

    print(f"Manifest: {manifest_path}")
    print(f"Signature: {signature_path}")
    print(f"Artifact SHA-256: {payload[32:64].hex()}")
    print("Keep the private signing key offline or in a protected release signer.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
