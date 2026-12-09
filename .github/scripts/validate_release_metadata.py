#!/usr/bin/env python3
"""Fail release builds when branch, Gradle metadata, APK manifest, and asset disagree."""

from __future__ import annotations

import argparse
import os
from pathlib import Path
import re
import subprocess
import sys


ROOT = Path(__file__).resolve().parents[2]


def required(pattern: str, text: str, label: str) -> str:
    match = re.search(pattern, text, re.MULTILINE)
    if not match:
        raise RuntimeError(f"Could not read {label} from app/build.gradle.kts")
    return match.group(1)


def source_metadata(version: str) -> tuple[str, int, str]:
    gradle = (ROOT / "app/build.gradle.kts").read_text(encoding="utf-8")
    strings = (ROOT / "app/src/main/res/values/strings.xml").read_text(encoding="utf-8")

    configured_name = required(r'val appVersionName = "([^"]+)"', gradle, "appVersionName")
    configured_code = int(required(r"val appVersionCode = (\d+)", gradle, "appVersionCode"))
    application_id = required(r'applicationId = "([^"]+)"', gradle, "applicationId")

    if configured_name != version:
        raise RuntimeError(
            f"Release branch says {version}, but appVersionName is {configured_name}"
        )
    if configured_code <= 0:
        raise RuntimeError(f"Invalid appVersionCode: {configured_code}")

    expected_suffix = ".v" + re.sub(r"\D", "", version)
    if not application_id.endswith(expected_suffix):
        raise RuntimeError(
            f"applicationId {application_id} must end with {expected_suffix}"
        )
    if not any(
        candidate in gradle
        for candidate in (
            'archivesName.set("CloneStudio-$appVersionName")',
            'archivesName.set("CloneStudio-v$appVersionName")',
        )
    ):
        raise RuntimeError("APK archive base name must be derived from appVersionName")
    if f'<string name="version_label">v{version}</string>' not in strings:
        raise RuntimeError("In-app version_label does not match the release version")
    if f'<string name="settings_about_desc">v{version} ' not in strings:
        raise RuntimeError("Settings version description does not match the release version")

    return application_id, configured_code, configured_name


def validate_apk(apk_path: Path, version: str, application_id: str, version_code: int) -> None:
    expected_names = {
        f"CloneStudio-{version}-release.apk",
        f"CloneStudio-v{version}-release.apk",
    }
    if apk_path.name not in expected_names:
        raise RuntimeError(
            "APK filename must include the verified release version; "
            f"expected one of {sorted(expected_names)}, got {apk_path.name}"
        )
    if not apk_path.is_file() or apk_path.stat().st_size == 0:
        raise RuntimeError(f"Release APK is missing or empty: {apk_path}")

    sdk_root = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not sdk_root:
        raise RuntimeError("ANDROID_HOME / ANDROID_SDK_ROOT is missing")

    build_tools = sorted((Path(sdk_root) / "build-tools").glob("*/aapt"))
    if not build_tools:
        raise RuntimeError("Android aapt tool was not found in the SDK")
    aapt = build_tools[-1]

    result = subprocess.run(
        [str(aapt), "dump", "badging", str(apk_path)],
        check=True,
        capture_output=True,
        text=True,
    )
    match = re.search(
        r"^package: name='([^']+)' versionCode='([^']+)' versionName='([^']+)'",
        result.stdout,
        re.MULTILINE,
    )
    if not match:
        raise RuntimeError("Could not read package/version metadata from the built APK")

    actual_id, actual_code, actual_name = match.groups()
    expected = (application_id, str(version_code), version)
    actual = (actual_id, actual_code, actual_name)
    if actual != expected:
        raise RuntimeError(
            "APK manifest mismatch: expected "
            f"{expected}, found {actual}"
        )


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--version", required=True, help="Version suffix from release/<version>")
    parser.add_argument("--apk", help="Built APK to verify after assembleRelease")
    args = parser.parse_args()

    try:
        version = args.version.removeprefix("v")
        if not re.fullmatch(r"\d+\.\d+\.\d+", version):
            raise RuntimeError(f"Invalid release version: {args.version}")

        application_id, version_code, configured_name = source_metadata(version)
        if args.apk:
            validate_apk(Path(args.apk), version, application_id, version_code)

        print(
            f"Release metadata verified: version={configured_name}, "
            f"versionCode={version_code}, applicationId={application_id}"
        )
        return 0
    except Exception as error:
        print(f"Release metadata validation failed: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
