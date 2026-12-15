#!/usr/bin/env python3
"""Create and verify portable SHA-256 snapshots of local directory trees."""
from __future__ import annotations
import argparse, hashlib, json, os, sys, tempfile
from pathlib import Path
from typing import Any

FORMAT = "folder-audit-manifest"
VERSION = 1
CHUNK = 1024 * 1024

def digest(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(CHUNK), b""):
            h.update(chunk)
    return h.hexdigest()

def inventory(root: Path) -> dict[str, dict[str, Any]]:
    root = root.resolve(strict=True)
    if not root.is_dir():
        raise ValueError(f"Not a directory: {root}")
    result = {}
    for current, dirs, files in os.walk(root, followlinks=False):
        base = Path(current)
        dirs[:] = sorted(d for d in dirs if not (base / d).is_symlink())
        for name in sorted(files):
            path = base / name
            if path.is_symlink() or not path.is_file():
                continue
            stat = path.stat()
            result[path.relative_to(root).as_posix()] = {"size": stat.st_size, "sha256": digest(path)}
    return dict(sorted(result.items()))

def write_snapshot(folder: Path, output: Path) -> dict[str, Any]:
    root = folder.resolve(strict=True)
    out = output.expanduser().resolve()
    if out == root or root in out.parents:
        raise ValueError("Manifest must be stored outside the folder being scanned")
    data = {"format": FORMAT, "version": VERSION, "files": inventory(root)}
    out.parent.mkdir(parents=True, exist_ok=True)
    fd, temp_name = tempfile.mkstemp(prefix=out.name + ".", suffix=".tmp", dir=out.parent)
    try:
        with os.fdopen(fd, "w", encoding="utf-8", newline="\n") as stream:
            json.dump(data, stream, ensure_ascii=False, indent=2, sort_keys=True)
            stream.write("\n"); stream.flush(); os.fsync(stream.fileno())
        os.replace(temp_name, out)
    except Exception:
        try: os.unlink(temp_name)
        except OSError: pass
        raise
    return data

def verify(folder: Path, manifest: Path) -> dict[str, Any]:
    root = folder.resolve(strict=True)
    data = json.loads(manifest.read_text(encoding="utf-8"))
    if data.get("format") != FORMAT or data.get("version") != VERSION or not isinstance(data.get("files"), dict):
        raise ValueError("Unsupported or invalid manifest")
    expected, actual = data["files"], inventory(root)
    rows = []
    for name in sorted(expected.keys() | actual.keys()):
        if name not in actual: status = "MISSING"
        elif name not in expected: status = "NEW"
        elif expected[name] != actual[name]: status = "CHANGED"
        else: status = "OK"
        rows.append({"path": name, "status": status, "expected": expected.get(name), "actual": actual.get(name)})
    counts = {key: sum(row["status"] == key for row in rows) for key in ("OK", "NEW", "CHANGED", "MISSING")}
    return {"root": str(root), "manifest": str(manifest.resolve()), "counts": counts,
            "ok": counts["NEW"] == counts["CHANGED"] == counts["MISSING"] == 0, "files": rows}

def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Offline SHA-256 folder snapshots and verification")
    sub = parser.add_subparsers(dest="command", required=True)
    snap = sub.add_parser("snapshot", help="Create a JSON snapshot")
    snap.add_argument("folder", type=Path); snap.add_argument("manifest", type=Path)
    check = sub.add_parser("verify", help="Compare a folder with a snapshot")
    check.add_argument("folder", type=Path); check.add_argument("manifest", type=Path)
    check.add_argument("--json", action="store_true", help="Print machine-readable report")
    args = parser.parse_args(argv)
    try:
        if args.command == "snapshot":
            data = write_snapshot(args.folder, args.manifest)
            print(f"Snapshot saved: {args.manifest} ({len(data['files'])} files)")
            return 0
        report = verify(args.folder, args.manifest)
        if args.json: print(json.dumps(report, ensure_ascii=False, indent=2))
        else:
            for row in report["files"]:
                if row["status"] != "OK": print(f"{row['status']:7} {row['path']}")
            c = report["counts"]
            print(f"OK {c['OK']} | NEW {c['NEW']} | CHANGED {c['CHANGED']} | MISSING {c['MISSING']}")
            print("VERIFIED" if report["ok"] else "DIFFERENCES FOUND")
        return 0 if report["ok"] else 1
    except (OSError, ValueError, json.JSONDecodeError) as exc:
        print(f"Error: {exc}", file=sys.stderr)
        return 2

if __name__ == "__main__":
    raise SystemExit(main())
