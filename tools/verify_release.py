"""Offline BT Relay release checks. Requires Python 3.8+, JDK and Android Build Tools."""
import argparse
import hashlib
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parent.parent
SUFFIX = ".exe" if os.name == "nt" else ""
BRIDGE = "com.blelay.permission.SCAN_LINK"


def check(condition, message):
    if not condition:
        raise ValueError(message)


def run(*args):
    result = subprocess.run(list(map(str, args)), capture_output=True, encoding="utf-8", errors="replace")
    check(result.returncode == 0, f"{Path(args[0]).name} failed: {(result.stderr or result.stdout)[-600:]}")
    return result.stdout


def defined_classes(dex):
    """Read the descriptors in class_defs. A type reference alone does not define a class."""
    check(dex[:4] == b"dex\n", "Not a DEX file")
    u32 = lambda offset: struct.unpack_from("<I", dex, offset)[0]
    strings, types = u32(60), u32(68)
    count, classes = u32(96), u32(100)
    for n in range(count):
        type_id = u32(classes + 32 * n)
        string_id = u32(types + 4 * type_id)
        offset = u32(strings + 4 * string_id)
        while dex[offset] & 128:
            offset += 1
        yield dex[offset + 1:dex.index(b"\0", offset + 1)]


def check_zip(apk, version_code):
    with zipfile.ZipFile(apk) as z:
        files = z.namelist()
        check(len(set(files)) == len(files) and z.testzip() is None, "Corrupt or duplicate ZIP entries")
        check(not any(re.search(r"(?i)(\.p12|\.jks|\.keystore|\.dpapi|\.pem|\.key|\.log)$", f)
                      for f in files), "Unexpected sensitive file inside APK")
        check(z.read("assets/xposed_init").strip() == b"com.blelay.hook.HookEntry", "Xposed entry mismatch")
        dexes = [z.read(f) for f in files if re.fullmatch(r"classes\d*\.dex", f)]
        classes = {cls for dex in dexes for cls in defined_classes(dex)}
        required = ["BleRelayApp", "RelayService", "ui/MainActivity", "hook/HookEntry",
                    "hook/GattPlatform", "hook/GattRuntime", "hook/ScanRuntime"]
        for name in required:
            check(("Lcom/blelay/" + name + ";").encode() in classes, f"R8 removed/renamed {name}")
        for symbol in (BRIDGE, "com.blelay.SCAN_LINK", "com.android.bluetooth",
                       "onConnectedFromNative", "onGetGattDbFromNative", "doOnScanThread", "TLSv1.3"):
            check(any(symbol.encode() in dex for dex in dexes), f"Missing constant {symbol}")
        for name in ("LICENSE", "NOTICE", "licenses/Apache-2.0.txt"):
            check(z.read("assets/" + Path(name).name) == (ROOT / name).read_bytes(),
                  "License asset missing or changed: " + name)
        if int(version_code) >= 20301:
            for marker in (b"AndroidKeyStore", b"AES/GCM/NoPadding", b"active-listener-v1.bin",
                           b"BTRelay:ActiveSession"):
                check(any(marker in dex for dex in dexes), "Missing listener marker " + marker.decode())
            check(b"Bouncy Castle" in z.read("META-INF/LICENSE.md"), "Missing bcprov license")
        check(not any(c.startswith((b"Lde/robv/android/xposed/", b"Lorg/robolectric/", b"Lorg/junit/"))
                      for c in classes), "Unexpected runtime or testing dependency")
    print("ZIP integrity, Xposed entry, app classes, BLE hooks and TLS constants OK")


def check_manifest(apk, aapt, version, version_code):
    badging = run(aapt, "dump", "badging", apk)
    for item in (f"package: name='com.blelay' versionCode='{version_code}' versionName='{version}'",
                 "minSdkVersion:'35'", "targetSdkVersion:'37'", "application-label:'BT Relay'",
                 "launchable-activity: name='com.blelay.ui.MainActivity'"):
        check(item in badging, "Missing release metadata: " + item)
    check("application-debuggable" not in badging and "application-testOnly" not in badging,
          "Non-release build flags")
    perms = set(re.findall(r"uses-permission(?:-sdk-\d+)?: name='([^']+)'", badging))
    expected = {"android.permission." + n for n in (
        "BLUETOOTH_SCAN", "BLUETOOTH_CONNECT", "ACCESS_COARSE_LOCATION", "ACCESS_FINE_LOCATION",
        "ACCESS_LOCAL_NETWORK", "INTERNET", "ACCESS_NETWORK_STATE", "WAKE_LOCK", "FOREGROUND_SERVICE",
        "FOREGROUND_SERVICE_CONNECTED_DEVICE", "FOREGROUND_SERVICE_LOCATION", "POST_NOTIFICATIONS"
    )} | {BRIDGE, "com.blelay.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"}
    check(perms == expected, "Unexpected permission changes: " + repr(perms ^ expected))
    tree = run(aapt, "dump", "xmltree", "--file", "AndroidManifest.xml", apk)
    parts = re.split(r"(?m)^[ \t]*E: ", tree)[1:]

    def node(kind, name):
        entries = [block for block in parts if block.startswith(kind + " ") and
                   re.search(r':name\([^)]+\)="' + re.escape(name) + '"', block)]
        check(len(entries) == 1, "Missing or duplicate component " + name)
        return re.sub(r"\(0x[0-9a-fA-F]+\)", "", entries[0])

    app = node("application", "com.blelay.BleRelayApp")
    check(":allowBackup=false" in app and ":usesCleartextTraffic=false" in app
          and ":testOnly=true" not in app and ":debuggable=true" not in app, "Application flags")
    service = node("service", "com.blelay.RelayService")
    mask = "0x00000018"
    check(":exported=false" in service and ":foregroundServiceType=" + mask in service,
          "Relay service visibility or type")
    check(":protectionLevel=0x00000002" in node("permission", BRIDGE), "Missing signature protection")
    check(":value=true" in node("meta-data", "xposedmodule") and
          ":value=93" in node("meta-data", "xposedminversion"), "Incorrect Xposed metadata")
    resources = run(aapt, "dump", "resources", apk)
    match = re.search(r'resource (0x[0-9a-f]+) array/xposed_scope\s+\(\) [^\n]*\n?\s*'
                      r'\["com\.android\.bluetooth"\]', resources)
    check(match and ":resource=@" + match[1] in node("meta-data", "xposedscope"),
          "Xposed scope must contain only com.android.bluetooth")
    print(f"com.blelay {version} ({version_code}), API 35-37, release permissions and scope OK")


def verify(args):
    build_tools = Path(os.environ["ANDROID_HOME"]) / "build-tools" / args.build_tools
    java = Path(os.environ["JAVA_HOME"]) / "bin" / ("java" + SUFFIX)
    fingerprint = (ROOT / "tools" / "release-cert.sha256").read_text(encoding="utf-8").strip()
    check(re.fullmatch("[0-9a-f]{64}", fingerprint), "Invalid release certificate pin")
    # Some Windows SDK utilities cannot handle non-ASCII file names.
    with tempfile.TemporaryDirectory(prefix="bt-relay-check-") as temp:
        apk = Path(temp) / "release.apk"
        shutil.copyfile(args.apk, apk)
        digest = hashlib.sha256(apk.read_bytes()).hexdigest()
        check(not args.sha256 or args.sha256.lower() == digest, "APK checksum mismatch")
        result = run(java, "-jar", build_tools / "lib/apksigner.jar", "verify", "--verbose", "--print-certs", apk)
        check("Number of signers: 1" in result and "Verified using v3 scheme (APK Signature Scheme v3): true" in result
              and "Signer #1 certificate SHA-256 digest: " + fingerprint in result.splitlines(),
              "APK signature scheme, signer count or certificate mismatch")
        run(build_tools / ("zipalign" + SUFFIX), "-c", "-P", "16", "4", apk)
        print("Signature v3, release certificate and ZIP alignment OK")
        check_manifest(apk, build_tools / ("aapt2" + SUFFIX), args.version, args.code)
        check_zip(apk, args.code)
        print("Certificate SHA-256", fingerprint)
        print("APK SHA-256", digest)
        print("APK bytes", apk.stat().st_size)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--build-tools", default="36.0.0")
    parser.add_argument("--version", default="2.3.1")
    parser.add_argument("--code", default="20301")
    parser.add_argument("--sha256", help="Expected APK SHA-256")
    try:
        verify(parser.parse_args())
    except (KeyError, OSError, ValueError, struct.error, zipfile.BadZipFile) as error:
        sys.exit(f"Verification failed: {error}")
