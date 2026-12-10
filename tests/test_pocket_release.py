import importlib.util
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location("package_pocket_release", Path(__file__).parents[1] / "scripts/package_pocket_release.py")
release = importlib.util.module_from_spec(spec)
spec.loader.exec_module(release)


class ReleaseIdentityTest(unittest.TestCase):
    badging = "package: name='excp.rikkahub.rebro' versionCode='197' versionName='2.5.1-pocket.8'\nnative-code: 'arm64-v8a'\n"

    def test_release_identity_and_matching_tag(self):
        self.assertEqual(197, release.release_identity(self.badging, "v2.5.1-pocket.8")["version_code"])

    def test_rejects_mismatched_tag_debug_package_and_debuggable_apk(self):
        for badging, tag in [
            (self.badging, "v2.5.1-pocket.7"),
            (self.badging.replace(".rebro", ".debug"), ""),
            (self.badging + "application-debuggable\n", ""),
            (self.badging.replace("arm64-v8a", "x86_64"), ""),
            ("", ""),
        ]:
            with self.subTest(badging=badging, tag=tag), self.assertRaises(ValueError):
                release.release_identity(badging, tag)

    def test_old_and_current_apksigner_certificate_formats(self):
        for prefix in ("Signer #1", "V3.0 Signer:", "V3.1 Signer:"):
            with self.subTest(prefix=prefix):
                release.verify_release_certificate(
                    f"Number of signers: 1\n{prefix} certificate SHA-256 digest: {release.CERTIFICATE_SHA256.upper()}\n"
                )

    def test_certificate_checks_reject_missing_wrong_and_multiple_signers(self):
        for report in (
            "Number of signers: 1\n",
            f"Number of signers: 2\nV3.0 Signer: certificate SHA-256 digest: {release.CERTIFICATE_SHA256}\n",
            f"Number of signers: 1\nV3.0 Signer: public key SHA-256 digest: {release.CERTIFICATE_SHA256}\n",
            "Number of signers: 1\nV3.0 Signer: certificate SHA-256 digest: " + "0" * 64 + "\n",
        ):
            with self.subTest(report=report), self.assertRaises(ValueError):
                release.verify_release_certificate(report)
