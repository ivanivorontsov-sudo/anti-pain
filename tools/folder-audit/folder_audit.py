#!/usr/bin/env python3
"""Create and verify portable SHA-256 snapshots of local directory trees."""
from __future__ import annotations
import argparse
import csv
import hashlib
import json
import os
import re
import sys
import tempfile
from pathlib import Path, PurePosixPath
from typing import Any

APP_VERSION = "1.6.0"
FORMAT = "folder-audit-manifest"
VERSION = 1
CHUNK = 1024 * 1024
_DIGEST = re.compile(r"^[0-9a-f]{64}$")


def _stat_signature(info: os.stat_result) -> tuple[int, int, int, int, int]:
    """Fields used to detect a file changing or being replaced during a read."""
    return (
        info.st_size,
        info.st_mtime_ns,
        info.st_ctime_ns,
        info.st_dev,
        info.st_ino,
    )


def digest(path: Path) -> str:
    """Hash one stable file handle and reject changes or path replacement mid-read."""
    h = hashlib.sha256()
    with path.open("rb") as stream:
        before_fd = os.fstat(stream.fileno())
        before_path = path.stat()
        if _stat_signature(before_fd) != _stat_signature(before_path):
            raise OSError(f"File changed before it could be read: {path}")
        for chunk in iter(lambda: stream.read(CHUNK), b""):
            h.update(chunk)
        after_fd = os.fstat(stream.fileno())
        after_path = path.stat()
        if (
            _stat_signature(before_fd) != _stat_signature(after_fd)
            or _stat_signature(after_fd) != _stat_signature(after_path)
        ):
            raise OSError(f"File changed while being read: {path}")
    return h.hexdigest()


def inventory(root: Path) -> dict[str, dict[str, Any]]:
    root = root.resolve(strict=True)
    if not root.is_dir():
        raise ValueError(f"Not a directory: {root}")
    result: dict[str, dict[str, Any]] = {}
    for current, dirs, files in os.walk(root, followlinks=False):
        base = Path(current)
        dirs[:] = sorted(d for d in dirs if not (base / d).is_symlink())
        for name in sorted(files):
            path = base / name
            if path.is_symlink() or not path.is_file():
                continue
            file_hash = digest(path)
            after = path.stat()
            result[path.relative_to(root).as_posix()] = {"size": after.st_size, "sha256": file_hash}
    return dict(sorted(result.items()))


def _is_within(path: Path, root: Path) -> bool:
    return path == root or root in path.parents


def _validate_manifest(data: Any) -> dict[str, dict[str, Any]]:
    if not isinstance(data, dict):
        raise ValueError("Invalid manifest: top level must be an object")
    if data.get("format") != FORMAT or data.get("version") != VERSION:
        raise ValueError("Unsupported or invalid manifest")
    entries = data.get("files")
    if not isinstance(entries, dict):
        raise ValueError("Invalid manifest: files must be an object")
    validated: dict[str, dict[str, Any]] = {}
    for name, metadata in entries.items():
        if not isinstance(name, str) or not name or "\x00" in name or "\\" in name:
            raise ValueError("Invalid manifest path")
        relative = PurePosixPath(name)
        if relative.is_absolute() or relative.as_posix() != name or any(part in ("", ".", "..") for part in relative.parts):
            raise ValueError("Invalid manifest path")
        if not isinstance(metadata, dict) or set(metadata) != {"size", "sha256"}:
            raise ValueError(f"Invalid metadata for: {name}")
        size, checksum = metadata["size"], metadata["sha256"]
        if isinstance(size, bool) or not isinstance(size, int) or size < 0:
            raise ValueError(f"Invalid size for: {name}")
        if not isinstance(checksum, str) or not _DIGEST.fullmatch(checksum):
            raise ValueError(f"Invalid SHA-256 for: {name}")
        validated[name] = {"size": size, "sha256": checksum}
    return validated


def write_snapshot(folder: Path, output: Path, *, require_files: bool = False) -> dict[str, Any]:
    root = folder.resolve(strict=True)
    out = output.expanduser().resolve()
    if _is_within(out, root):
        raise ValueError("Manifest must be stored outside the folder being scanned")
    files = inventory(root)
    if require_files and not files:
        raise ValueError("Folder contains no regular files; refusing to create an empty snapshot")
    data = {"format": FORMAT, "version": VERSION, "files": files}
    out.parent.mkdir(parents=True, exist_ok=True)
    fd, temp_name = tempfile.mkstemp(prefix=out.name + ".", suffix=".tmp", dir=out.parent)
    try:
        with os.fdopen(fd, "w", encoding="utf-8", newline="\n") as stream:
            json.dump(data, stream, ensure_ascii=False, indent=2, sort_keys=True)
            stream.write("\n")
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(temp_name, out)
    except Exception:
        try:
            os.unlink(temp_name)
        except OSError:
            pass
        raise
    return data


def verify(folder: Path, manifest: Path) -> dict[str, Any]:
    root = folder.resolve(strict=True)
    manifest_path = manifest.expanduser().resolve(strict=True)
    if _is_within(manifest_path, root):
        raise ValueError("Manifest must be stored outside the folder being scanned")
    data = json.loads(manifest_path.read_text(encoding="utf-8"))
    expected = _validate_manifest(data)
    actual = inventory(root)
    rows = []
    for name in sorted(expected.keys() | actual.keys()):
        if name not in actual:
            status = "MISSING"
        elif name not in expected:
            status = "NEW"
        elif expected[name] != actual[name]:
            status = "CHANGED"
        else:
            status = "OK"
        rows.append({"path": name, "status": status, "expected": expected.get(name), "actual": actual.get(name)})
    counts = {key: sum(row["status"] == key for row in rows) for key in ("OK", "NEW", "CHANGED", "MISSING")}
    return {"root": str(root), "manifest": str(manifest_path), "counts": counts,
            "ok": counts["NEW"] == counts["CHANGED"] == counts["MISSING"] == 0, "files": rows}




def compare_manifests(first_path: Path, second_path: Path) -> dict[str, Any]:
    """Compare snapshots and identify unambiguous content moves by SHA-256."""
    first_file = first_path.expanduser().resolve(strict=True)
    second_file = second_path.expanduser().resolve(strict=True)
    if first_file == second_file:
        raise ValueError("Choose two different snapshot files")
    first_data = _validate_manifest(json.loads(first_file.read_text(encoding="utf-8")))
    second_data = _validate_manifest(json.loads(second_file.read_text(encoding="utf-8")))

    # A move is reported only when a digest occurs exactly once among paths
    # removed from the first snapshot and exactly once among paths added to
    # the second. Ambiguous duplicate-content groups remain ordinary additions
    # and removals; the tool never guesses which copy moved.
    first_only = set(first_data) - set(second_data)
    second_only = set(second_data) - set(first_data)
    first_by_hash: dict[str, list[str]] = {}
    second_by_hash: dict[str, list[str]] = {}
    for name in first_only:
        first_by_hash.setdefault(first_data[name]["sha256"], []).append(name)
    for name in second_only:
        second_by_hash.setdefault(second_data[name]["sha256"], []).append(name)

    moved_rows = []
    for checksum in first_by_hash.keys() & second_by_hash.keys():
        old_paths, new_paths = first_by_hash[checksum], second_by_hash[checksum]
        if len(old_paths) == 1 and len(new_paths) == 1:
            old_name, new_name = old_paths[0], new_paths[0]
            first_only.remove(old_name)
            second_only.remove(new_name)
            moved_rows.append({
                "path": f"{old_name} -> {new_name}",
                "status": "MOVED",
                "first_path": old_name,
                "second_path": new_name,
                "first": first_data[old_name],
                "second": second_data[new_name],
            })

    rows = list(moved_rows)
    for name in sorted(first_data.keys() | second_data.keys()):
        left, right = first_data.get(name), second_data.get(name)
        if name in first_only:
            status = "ONLY_FIRST"
        elif name in second_only:
            status = "ONLY_SECOND"
        elif left is not None and right is not None and left == right:
            status = "SAME"
        elif left is not None and right is not None:
            status = "CHANGED"
        else:
            continue
        rows.append({"path": name, "status": status, "first": left, "second": right})
    rows.sort(key=lambda row: row["path"])
    counts = {key: sum(row["status"] == key for row in rows)
              for key in ("SAME", "CHANGED", "MOVED", "ONLY_FIRST", "ONLY_SECOND")}
    return {
        "first_manifest": str(first_file),
        "second_manifest": str(second_file),
        "counts": counts,
        "ok": counts["CHANGED"] == counts["MOVED"] == counts["ONLY_FIRST"] == counts["ONLY_SECOND"] == 0,
        "files": rows,
    }


def _csv_safe(value: Any) -> str:
    """Prevent spreadsheet formula execution when opening exported reports."""
    text = "" if value is None else str(value)
    if text.startswith(("\t", "\r")) or text.lstrip(" \t\r\n").startswith(("=", "+", "-", "@")):
        return "'" + text
    return text


def write_csv_report(report: dict[str, Any], output: Path) -> Path:
    """Export a verification report atomically without writing into the scanned tree."""
    root = Path(report["root"]).resolve(strict=True)
    out = output.expanduser().resolve()
    if _is_within(out, root):
        raise ValueError("CSV report must be stored outside the folder being scanned")
    out.parent.mkdir(parents=True, exist_ok=True)
    fd, temp_name = tempfile.mkstemp(prefix=out.name + ".", suffix=".tmp", dir=out.parent)
    try:
        with os.fdopen(fd, "w", encoding="utf-8-sig", newline="") as stream:
            writer = csv.writer(stream)
            writer.writerow(("path", "status", "expected_size", "expected_sha256", "actual_size", "actual_sha256"))
            for row in report["files"]:
                expected = row.get("expected") or {}
                actual = row.get("actual") or {}
                writer.writerow(tuple(_csv_safe(value) for value in (
                    row["path"], row["status"], expected.get("size"), expected.get("sha256"),
                    actual.get("size"), actual.get("sha256"),
                )))
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(temp_name, out)
    except Exception:
        try:
            os.unlink(temp_name)
        except OSError:
            pass
        raise
    return out


def write_compare_csv_report(report: dict[str, Any], output: Path) -> Path:
    """Export a snapshot comparison as an atomic, spreadsheet-safe CSV file."""
    out = output.expanduser().resolve()
    protected = {
        Path(report["first_manifest"]).expanduser().resolve(),
        Path(report["second_manifest"]).expanduser().resolve(),
    }
    if out in protected:
        raise ValueError("CSV report must not overwrite either input manifest")
    out.parent.mkdir(parents=True, exist_ok=True)
    fd, temp_name = tempfile.mkstemp(prefix=out.name + ".", suffix=".tmp", dir=out.parent)
    try:
        with os.fdopen(fd, "w", encoding="utf-8-sig", newline="") as stream:
            writer = csv.writer(stream)
            writer.writerow((
                "path", "status", "first_path", "second_path",
                "first_size", "first_sha256", "second_size", "second_sha256",
            ))
            for row in report["files"]:
                first = row.get("first") or {}
                second = row.get("second") or {}
                first_path = row.get("first_path", row["path"])
                second_path = row.get("second_path", row["path"])
                writer.writerow(tuple(_csv_safe(value) for value in (
                    row["path"], row["status"], first_path, second_path,
                    first.get("size"), first.get("sha256"),
                    second.get("size"), second.get("sha256"),
                )))
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(temp_name, out)
    except Exception:
        try:
            os.unlink(temp_name)
        except OSError:
            pass
        raise
    return out


def main(argv: list[str] | None = None):
    parser = argparse.ArgumentParser(description="Offline SHA-256 folder snapshots and verification")
    parser.add_argument("--version", action="version", version=f"Folder Audit {APP_VERSION}")
    sub = parser.add_subparsers(dest="command", required=True)
    snap = sub.add_parser("snapshot", help="Create a JSON snapshot")
    snap.add_argument("folder", type=Path)
    snap.add_argument("manifest", type=Path)
    snap.add_argument("--require-files", action="store_true", help="Refuse to create or replace a snapshot when the folder has no regular files")
    check = sub.add_parser("verify", help="Compare a folder with a snapshot")
    check.add_argument("folder", type=Path)
    check.add_argument("manifest", type=Path)
    check.add_argument("--json", action="store_true", help="Print machine-readable report")
    check.add_argument("--csv", type=Path, metavar="FILE", help="Export the verification report as CSV")
    compare = sub.add_parser("compare", help="Compare two snapshots without scanning source folders")
    compare.add_argument("first", type=Path, help="First JSON snapshot")
    compare.add_argument("second", type=Path, help="Second JSON snapshot")
    compare.add_argument("--json", action="store_true", help="Print machine-readable report")
    compare.add_argument("--csv", type=Path, metavar="FILE", help="Export the comparison as a spreadsheet-safe CSV report")
    args = parser.parse_args(argv)
    try:
        if args.command == "snapshot":
            data = write_snapshot(args.folder, args.manifest, require_files=args.require_files)
            print(f"Snapshot saved: {args.manifest} ({len(data['files'])} files)")
            return 0
        if args.command == "compare":
            report = compare_manifests(args.first, args.second)
            if args.csv:
                write_compare_csv_report(report, args.csv)
                print(f"CSV report saved: {args.csv}")
            if args.json:
                print(json.dumps(report, ensure_ascii=False, indent=2))
            else:
                for row in report["files"]:
                    if row["status"] != "SAME":
                        print(f"{row['status']:11} {row['path']}")
                c = report["counts"]
                print(f"SAME {c['SAME']} | CHANGED {c['CHANGED']} | MOVED {c['MOVED']} | ONLY_FIRST {c['ONLY_FIRST']} | ONLY_SECOND {c['ONLY_SECOND']}")
                print("SNAPSHOTS MATCH" if report["ok"] else "DIFFERENCES FOUND")
            return 0 if report["ok"] else 1
        report = verify(args.folder, args.manifest)
        if args.csv:
            write_csv_report(report, args.csv)
            print(f"CSV report saved: {args.csv}")
        if args.json:
            print(json.dumps(report, ensure_ascii=False, indent=2))
        else:
            for row in report["files"]:
                if row["status"] != "OK":
                    print(f"{row['status']:7} {row['path']}")
            c = report["counts"]
            print(f"OK {c['OK']} | NEW {c['NEW']} | CHANGED {c['CHANGED']} | MISSING {c['MISSING']}")
            print("VERIFIED" if report["ok"] else "DIFFERENCES FOUND")
        return 0 if report["ok"] else 1
    except (OSError, ValueError, json.JSONDecodeError) as exc:
        print(f"Error: {exc}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
