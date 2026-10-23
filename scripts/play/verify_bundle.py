"""Verify an already-signed AAB without making the upload private key available to CI."""
import hashlib
import json
import os
from pathlib import Path
import re
import ssl
import subprocess
import urllib.request
import xml.etree.ElementTree as ET

PACKAGE = "me.kamyk.openkamigami"
SIGNER_SHA256 = "780ea53321cfd35189cc25eb1d769beaa619fb8145828a039e56361afde13eb9"
BUNDLETOOL_SHA256 = "a099cfa1543f55593bc2ed16a70a7c67fe54b1747bb7301f37fdfd6d91028e29"


def verify_signers(certs):
    pems = re.findall(r"-----BEGIN CERTIFICATE-----.*?-----END CERTIFICATE-----", certs, re.S)
    if not pems or any(hashlib.sha256(ssl.PEM_cert_to_DER_cert(pem)).hexdigest() != SIGNER_SHA256 for pem in pems):
        raise ValueError("Every bundle signer must be the recorded Open Kamigami upload certificate")


def verify_bundle(bundle, expected_sha, bundletool):
    if not re.fullmatch(r"[0-9a-fA-F]{64}", expected_sha):
        raise ValueError("A trusted local SHA-256 is required")
    digest = hashlib.sha256(bundle.read_bytes()).hexdigest()
    if digest != expected_sha.lower():
        raise ValueError("Bundle SHA-256 does not match the selected local build")
    signed = subprocess.run(["jarsigner", "-verify", "-strict", str(bundle)], capture_output=True, text=True)
    # Exit bit 4 permits the deliberately self-signed upload certificate. Other
    # strict failures, including unsigned entries, must reject the bundle.
    if signed.returncode not in (0, 4):
        raise ValueError("Bundle signature verification failed")
    certs = subprocess.check_output(["keytool", "-printcert", "-jarfile", str(bundle), "-rfc"], text=True)
    verify_signers(certs)
    bt = ["java", "-jar", str(bundletool)]
    subprocess.run(bt + ["validate", "--bundle=" + str(bundle)], check=True, capture_output=True)
    xml = subprocess.check_output(bt + ["dump", "manifest", "--bundle=" + str(bundle)], text=True)
    root = ET.fromstring(xml)
    android = "{http://schemas.android.com/apk/res/android}"
    if root.attrib.get("package") != PACKAGE:
        raise ValueError("Only Open Kamigami may be published by this workflow")
    application = root.find("application")
    if application is None:
        raise ValueError("Bundle manifest has no application")
    if application.attrib.get(android + "debuggable", "false") != "false":
        raise ValueError("Debuggable bundles cannot be published")
    sdk = root.find("uses-sdk")
    if sdk is None or int(sdk.attrib.get(android + "minSdkVersion", "0")) < 24:
        raise ValueError("Minimum API 24 is required for the established Play protection setting")
    version = int(root.attrib.get(android + "versionCode", "0"))
    if version <= 0:
        raise ValueError("Invalid version code")
    return {"package": PACKAGE, "versionCode": version, "sha256": digest, "path": str(bundle)}


def main():
    tag = os.environ.get("RELEASE_TAG", "")
    expected = os.environ.get("BUNDLE_SHA256", "")
    if not tag or tag.startswith("-") or not re.fullmatch(r"[A-Za-z0-9._/-]+", tag):
        raise ValueError("Select an existing GitHub release tag")
    if not re.fullmatch(r"[0-9a-fA-F]{64}", expected):
        raise ValueError("Supply SHA-256 from the local signed build")
    work = Path(os.environ["RUNNER_TEMP"]) / "play-upload"
    work.mkdir(mode=0o700, exist_ok=True)
    subprocess.run(["gh", "release", "download", tag, "--repo", os.environ["GITHUB_REPOSITORY"],
                    "--pattern", "open-kamigami.aab", "--dir", str(work)], check=True)
    tool = work / "bundletool.jar"
    with urllib.request.urlopen("https://github.com/google/bundletool/releases/download/1.18.3/bundletool-all-1.18.3.jar", timeout=120) as response:
        tool.write_bytes(response.read())
    if hashlib.sha256(tool.read_bytes()).hexdigest() != BUNDLETOOL_SHA256:
        raise ValueError("Pinned bundletool checksum mismatch")
    metadata = verify_bundle(work / "open-kamigami.aab", expected, tool)
    (work / "verified.json").write_text(json.dumps(metadata))
    print(f"Verified Open Kamigami version code {metadata['versionCode']} and recorded upload signer")


if __name__ == "__main__":
    main()
