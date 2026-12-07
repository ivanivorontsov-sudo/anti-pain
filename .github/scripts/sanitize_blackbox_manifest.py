#!/usr/bin/env python3
"""Remove inherited permissions that the Anti-Pain host does not implement.

The virtual engine's upstream sample manifest includes hundreds of permissions
for unrelated phone features. The host exposes only basic networking,
notifications, wake locks and vibration. Apps needing other protected/runtime
capabilities may not work until a permission is added deliberately with a
matching in-app disclosure and user-controlled grant flow.
"""
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

MANIFEST = Path("vendor/MaxCloner/Bcore/src/main/AndroidManifest.xml")
ANDROID_NS = "http://schemas.android.com/apk/res/android"
TOOLS_NS = "http://schemas.android.com/tools"
ANDROID_NAME = f"{{{ANDROID_NS}}}name"

KEEP = {
    "android.permission.INTERNET",
    "android.permission.ACCESS_NETWORK_STATE",
    "android.permission.ACCESS_WIFI_STATE",
    "android.permission.WAKE_LOCK",
    "android.permission.VIBRATE",
    "android.permission.FOREGROUND_SERVICE",
    "android.permission.POST_NOTIFICATIONS",
}

def main() -> int:
    if not MANIFEST.is_file():
        print(f"Manifest not found: {MANIFEST}", file=sys.stderr)
        return 2

    ET.register_namespace("android", ANDROID_NS)
    ET.register_namespace("tools", TOOLS_NS)
    tree = ET.parse(MANIFEST)
    root = tree.getroot()

    removed = []
    kept = set()
    for node in list(root):
        local_name = node.tag.rsplit("}", 1)[-1]
        if local_name not in {
            "uses-permission",
            "uses-permission-sdk-23",
            "uses-permission-sdk-m",
        }:
            continue
        permission = node.attrib.get(ANDROID_NAME, "")
        if permission in KEEP and permission not in kept:
            kept.add(permission)
        else:
            removed.append(permission)
            root.remove(node)

    tree.write(MANIFEST, encoding="utf-8", xml_declaration=True)
    print(
        f"Sanitized {MANIFEST}: kept {len(kept)} permission entries, "
        f"removed {len(removed)}; remaining unique permissions: "
        f"{len(kept)}."
    )
    if any(p not in KEEP for p in kept):
        print("Unexpected permission survived filtering.", file=sys.stderr)
        return 1
    return 0

if __name__ == "__main__":
    raise SystemExit(main())
