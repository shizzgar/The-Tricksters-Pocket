#!/usr/bin/env python3
"""Sign an ARM64 release, verify its permanent identity, and record provenance.

Passwords are read by apksigner from REBRO_STORE_PASSWORD/REBRO_KEY_PASSWORD.
The keystore is supplied separately and never copied into the output directory.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile

CERTIFICATE_SHA256 = "0fac079e040d97cce1786ceb21dc0855c0d09b2df3222a43e71c46dd2c517805"
PACKAGE = "excp.rikkahub.rebro"


def command(*args):
    return subprocess.check_output([str(arg) for arg in args], text=True)


def release_identity(badging, tag=""):
    package = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badging, re.M)
    if not package or package[1] != PACKAGE or "application-debuggable" in badging:
        raise ValueError("Expected a non-debuggable Pocket release APK")
    version = package[3]
    if not re.fullmatch(r"\d+\.\d+\.\d+-pocket\.\d+", version):
        raise ValueError("Unexpected Pocket version")
    if tag and tag != f"v{version}":
        raise ValueError("Release tag does not match the APK version")
    if "native-code: 'arm64-v8a'" not in badging:
        raise ValueError("Expected the ARM64 APK")
    return {"package": package[1], "version_code": int(package[2]), "version_name": version}


def verify_release_certificate(report):
    # SDK 37 uses "V3.0 Signer:" where older build-tools used "Signer #1".
    count = re.search(r"(?m)^Number of signers:\s*(\d+)\s*$", report)
    fingerprints = {
        value.replace(":", "").lower()
        for value in re.findall(r"(?m)^.*\bcertificate SHA-256 digest:\s*([0-9a-fA-F:]+)\s*$", report)
    }
    if not count or count[1] != "1" or fingerprints != {CERTIFICATE_SHA256}:
        raise ValueError(f"Expected the original single release signer; found certificate hashes: {sorted(fingerprints)}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--sdk", type=Path, required=True)
    parser.add_argument("--keystore", type=Path, required=True)
    parser.add_argument("--tag", default="")
    args = parser.parse_args()
    for name in ("REBRO_KEY_ALIAS", "REBRO_STORE_PASSWORD", "REBRO_KEY_PASSWORD"):
        if not os.environ.get(name):
            raise SystemExit(f"Missing signing environment variable: {name}")
    build_tools = args.sdk / "build-tools/37.0.0"
    badging = command(build_tools / "aapt2", "dump", "badging", args.apk)
    metadata = release_identity(badging, args.tag)
    args.out.mkdir(parents=True, exist_ok=True)
    if any(args.out.iterdir()):
        raise SystemExit("Release output directory must be empty")
    filename = f"tricksters-pocket-{metadata['version_name']}-arm64.apk"
    # Publish only after alignment, signing and certificate checks all pass.
    with tempfile.TemporaryDirectory() as temp:
        aligned = Path(temp) / "aligned.apk"
        signed = Path(temp) / filename
        command(build_tools / "zipalign", "-P", "16", "-f", "4", args.apk, aligned)
        command(build_tools / "apksigner", "sign", "--ks", args.keystore,
                "--ks-key-alias", os.environ["REBRO_KEY_ALIAS"],
                "--ks-pass", "env:REBRO_STORE_PASSWORD", "--key-pass", "env:REBRO_KEY_PASSWORD",
                "--out", signed, aligned)
        verification = command(build_tools / "apksigner", "verify", "--verbose", "--print-certs", signed)
        verify_release_certificate(verification)
        command(build_tools / "zipalign", "-c", "-P", "16", "4", signed)
        assert release_identity(command(build_tools / "aapt2", "dump", "badging", signed), args.tag) == metadata
        metadata.update({
            "commit": command("git", "rev-parse", "HEAD").strip(),
            "certificate_sha256": CERTIFICATE_SHA256,
            "apk": filename,
            "apk_sha256": hashlib.sha256(signed.read_bytes()).hexdigest(),
            "unsigned_apk_sha256": hashlib.sha256(args.apk.read_bytes()).hexdigest(),
        })
        (args.out / filename).write_bytes(signed.read_bytes())
    (args.out / "APK-BADGING.txt").write_text(badging)
    (args.out / "SIGNATURE.txt").write_text(verification)
    (args.out / "COMMIT.txt").write_text(metadata["commit"] + "\n")
    (args.out / "provenance.json").write_text(json.dumps(metadata, indent=2) + "\n")
    (args.out / "SHA256SUMS").write_text("".join(
        f"{hashlib.sha256(path.read_bytes()).hexdigest()}  {path.name}\n"
        for path in sorted(args.out.iterdir()) if path.is_file()
    ))
    print(f"Verified signed release: {filename}")


if __name__ == "__main__":
    main()
