"""Check a clean pilot build, its final manifest, and its test and lint evidence."""
import hashlib
import os
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET
import zipfile

base = Path("app/build")
apks = base / "outputs/apk/release"
tools = Path(os.environ["ANDROID_HOME"]) / "build-tools/35.0.0"


def check(condition, explanation):
    if not condition:
        raise SystemExit(explanation)


def run(apk, cmd, *args):
    return subprocess.check_output([tools / cmd, *args, apk], text=True)


def verify_apk(abi):
    apk = apks / f"app-{abi}-release.apk"
    print(apk.name)
    check(apk.stat().st_size <= 25000000, "APK exceeds the size budget")
    signature = run(apk, "apksigner", "verify", "--verbose", "--print-certs")
    check("Verified using v2 scheme (APK Signature Scheme v2): true" in signature, "No v2 signature")
    check("Android Debug" not in signature, "Debug signing key detected")
    print(next(s for s in signature.splitlines() if "certificate SHA-256 digest:" in s))
    run(apk, "zipalign", "-c", "-P", "16", "4")
    manifest = run(apk, "aapt", "dump", "badging")
    check("package: name='he.traillite.pilot'" in manifest, "Unexpected application ID")
    check("versionName='0.4.1-rc1'" in manifest and "versionCode='5'" in manifest, "Unexpected release")
    check("application-debuggable" not in manifest, "Release is debuggable")
    check("sdkVersion:'26'" in manifest and "targetSdkVersion:'35'" in manifest, "SDK mismatch")
    check("launchable-activity: name='he.traillite.MainActivity'" in manifest, "Missing launcher")
    permissions = set(re.findall("uses-permission: name='android.permission.([^']+)'", manifest))
    forbid = {"ACCESS_BACKGROUND_LOCATION", "MANAGE_EXTERNAL_STORAGE", "READ_EXTERNAL_STORAGE",
              "WRITE_EXTERNAL_STORAGE", "CAMERA", "RECORD_AUDIO", "READ_CONTACTS"}
    check(not (permissions & forbid), "Review new sensitive permissions")
    print("Android permissions:", ", ".join(sorted(permissions)))
    with zipfile.ZipFile(apk) as package:
        natives = [n for n in package.namelist() if n.endswith(".so")]
        check(any("libAMapSDK_MAP" in n for n in natives), "AMap native library missing")
        check(all(n.startswith(f"lib/{abi}/") for n in natives), "Unexpected ABI")
        check(package.testzip() is None, "APK CRC error")
        check(not any(s.endswith((".jks", ".p12", ".keystore", ".gpx")) for s in package.namelist()),
              "Unexpected data in APK")
    print("APK bytes:", apk.stat().st_size)
    print("SHA-256:", hashlib.sha256(apk.read_bytes()).hexdigest())
    return next(s for s in signature.splitlines() if "certificate SHA-256 digest:" in s)


check(verify_apk("arm64-v8a") == verify_apk("armeabi-v7a"), "Different signing keys")
for variant in ("debug", "release"):
    report = ET.parse(base / f"reports/lint-results-{variant}.xml")
    issues = report.findall("issue")
    check(not issues, f"Inspect {variant} lint report")
    print(f"{variant} lint: clean")
results = list((base / "test-results/testDebugUnitTest").glob("TEST-*.xml"))
suites = [ET.parse(p).getroot() for p in results]
names = {r.attrib["name"].split(".")[-1] for r in suites}
check({"DeviceTest", "LayoutTest", "TrailTest", "AreaTest", "MapSourcesTest", "CommunityTest", "MapLocatorTest"} <= names, "Missing test suites")
total = 0
for suite in suites:
    cases = suite.findall("testcase")
    check(cases and len(cases) == int(suite.attrib["tests"]), "Missing tests")
    for tag in ("failures", "errors", "skipped"):
        check(int(suite.attrib[tag]) == 0, suite.attrib["name"] + " " + tag)
    total += len(cases)
    print(suite.attrib["name"], len(cases))
print("Tests passed:", total)
