import json
from unittest.mock import patch
import tempfile
import unittest
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from folder_audit import compare_manifests, digest, verify, write_compare_csv_report, write_csv_report, write_snapshot


class SnapshotTests(unittest.TestCase):
    def test_digest_rejects_file_modified_during_read(self):
        with tempfile.TemporaryDirectory() as tmp:
            target = Path(tmp) / "changing.bin"
            target.write_bytes(b"a" * 4096)
            original_open = Path.open

            class MutatingReader:
                def __init__(self, stream):
                    self.stream = stream
                    self.mutated = False

                def __enter__(self):
                    return self

                def __exit__(self, *args):
                    self.stream.close()

                def fileno(self):
                    return self.stream.fileno()

                def read(self, size):
                    chunk = self.stream.read(size)
                    if not self.mutated:
                        with original_open(target, "r+b") as writer:
                            writer.write(b"b" * 4096)
                            writer.flush()
                        self.mutated = True
                    return chunk

            def patched_open(path, *args, **kwargs):
                stream = original_open(path, *args, **kwargs)
                if path == target and args and args[0] == "rb":
                    return MutatingReader(stream)
                return stream

            with patch.object(Path, "open", patched_open):
                with self.assertRaisesRegex(OSError, "changed while being read"):
                    digest(target)

    def test_require_files_refuses_empty_snapshot_without_overwriting_existing_manifest(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            folder = base / "empty"
            folder.mkdir()
            manifest = base / "snapshot.json"
            original = b"previous trusted snapshot"
            manifest.write_bytes(original)
            with self.assertRaisesRegex(ValueError, "no regular files"):
                write_snapshot(folder, manifest, require_files=True)
            self.assertEqual(manifest.read_bytes(), original)

    def test_empty_snapshot_remains_available_without_guard(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            folder = base / "empty"
            folder.mkdir()
            manifest = base / "snapshot.json"
            data = write_snapshot(folder, manifest)
            self.assertEqual(data["files"], {})
            self.assertTrue(manifest.is_file())

    def test_roundtrip_and_detect_changes(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            folder = base / "data"
            folder.mkdir()
            (folder / "a.txt").write_text("alpha", encoding="utf-8")
            (folder / "sub").mkdir()
            (folder / "sub" / "b.bin").write_bytes(b"\x00\xff")
            manifest = base / "snapshot.json"
            write_snapshot(folder, manifest)
            self.assertTrue(verify(folder, manifest)["ok"])
            (folder / "a.txt").write_text("beta", encoding="utf-8")
            (folder / "new.txt").write_text("new", encoding="utf-8")
            (folder / "sub" / "b.bin").unlink()
            report = verify(folder, manifest)
            self.assertEqual(
                report["counts"],
                {"OK": 0, "NEW": 1, "CHANGED": 1, "MISSING": 1},
            )
            self.assertFalse(report["ok"])

    def test_refuses_manifest_inside_scanned_folder(self):
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            with self.assertRaises(ValueError):
                write_snapshot(folder, folder / "manifest.json")

    def test_verify_refuses_manifest_inside_scanned_folder(self):
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            (folder / "manifest.json").write_text(
                json.dumps({"format": "folder-audit-manifest", "version": 1, "files": {}}),
                encoding="utf-8",
            )
            with self.assertRaises(ValueError):
                verify(folder, folder / "manifest.json")

    def test_rejects_unknown_manifest(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            folder = base / "data"
            folder.mkdir()
            bad = base / "bad.json"
            bad.write_text(json.dumps({"format": "other", "version": 1, "files": {}}))
            with self.assertRaises(ValueError):
                verify(folder, bad)

    def test_rejects_unsafe_manifest_paths(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            folder = base / "data"
            folder.mkdir()
            manifest = base / "bad.json"
            manifest.write_text(
                json.dumps({
                    "format": "folder-audit-manifest",
                    "version": 1,
                    "files": {"../outside.txt": {"size": 0, "sha256": "0" * 64}},
                }),
                encoding="utf-8",
            )
            with self.assertRaises(ValueError):
                verify(folder, manifest)

    def test_rejects_malformed_file_metadata(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            folder = base / "data"
            folder.mkdir()
            manifest = base / "bad.json"
            manifest.write_text(
                json.dumps({
                    "format": "folder-audit-manifest",
                    "version": 1,
                    "files": {"file.txt": {"size": -1, "sha256": "not-a-hash"}},
                }),
                encoding="utf-8",
            )
            with self.assertRaises(ValueError):
                verify(folder, manifest)


    def test_csv_export_contains_all_statuses_and_is_excel_safe(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            folder = base / "data"
            folder.mkdir()
            (folder / "=1+1.txt").write_text("original", encoding="utf-8")
            (folder / "changed.txt").write_text("old", encoding="utf-8")
            manifest = base / "snapshot.json"
            write_snapshot(folder, manifest)
            (folder / "changed.txt").write_text("new", encoding="utf-8")
            (folder / "new.txt").write_text("added", encoding="utf-8")
            (folder / "=1+1.txt").unlink()
            report = verify(folder, manifest)
            output = base / "report.csv"
            self.assertEqual(write_csv_report(report, output), output.resolve())
            content = output.read_text(encoding="utf-8-sig")
            self.assertIn("path,status,expected_size,expected_sha256,actual_size,actual_sha256", content)
            self.assertIn("MISSING", content)
            self.assertIn("CHANGED", content)
            self.assertIn("NEW", content)
            self.assertIn("'=1+1.txt", content)

    def test_csv_export_refuses_destination_inside_scanned_folder(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            folder = base / "data"
            folder.mkdir()
            manifest = base / "snapshot.json"
            write_snapshot(folder, manifest)
            report = verify(folder, manifest)
            with self.assertRaises(ValueError):
                write_csv_report(report, folder / "report.csv")


    def test_compare_two_snapshots_without_source_folders(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            first = base / "first.json"
            second = base / "second.json"
            first.write_text(json.dumps({
                "format": "folder-audit-manifest", "version": 1,
                "files": {
                    "same.txt": {"size": 2, "sha256": "a" * 64},
                    "changed.txt": {"size": 2, "sha256": "b" * 64},
                    "removed.txt": {"size": 2, "sha256": "c" * 64},
                },
            }), encoding="utf-8")
            second.write_text(json.dumps({
                "format": "folder-audit-manifest", "version": 1,
                "files": {
                    "same.txt": {"size": 2, "sha256": "a" * 64},
                    "changed.txt": {"size": 3, "sha256": "d" * 64},
                    "added.txt": {"size": 2, "sha256": "e" * 64},
                },
            }), encoding="utf-8")
            report = compare_manifests(first, second)
            self.assertEqual(report["counts"], {
                "SAME": 1, "CHANGED": 1, "MOVED": 0, "ONLY_FIRST": 1, "ONLY_SECOND": 1,
            })
            self.assertFalse(report["ok"])

    def test_compare_rejects_same_manifest_path(self):
        with tempfile.TemporaryDirectory() as tmp:
            manifest = Path(tmp) / "snapshot.json"
            manifest.write_text(json.dumps({
                "format": "folder-audit-manifest", "version": 1, "files": {},
            }), encoding="utf-8")
            with self.assertRaises(ValueError):
                compare_manifests(manifest, manifest)


    def test_compare_detects_unique_file_move_by_content(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            first = base / "first.json"
            second = base / "second.json"
            metadata = {"size": 5, "sha256": "a" * 64}
            first.write_text(json.dumps({
                "format": "folder-audit-manifest", "version": 1,
                "files": {"old/location/report.txt": metadata},
            }), encoding="utf-8")
            second.write_text(json.dumps({
                "format": "folder-audit-manifest", "version": 1,
                "files": {"new/location/report.txt": metadata},
            }), encoding="utf-8")
            report = compare_manifests(first, second)
            self.assertEqual(report["counts"], {
                "SAME": 0, "CHANGED": 0, "MOVED": 1, "ONLY_FIRST": 0, "ONLY_SECOND": 0,
            })
            self.assertEqual(report["files"][0]["status"], "MOVED")
            self.assertEqual(report["files"][0]["first_path"], "old/location/report.txt")
            self.assertEqual(report["files"][0]["second_path"], "new/location/report.txt")
            self.assertFalse(report["ok"])

    def test_compare_does_not_guess_ambiguous_duplicate_moves(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            first = base / "first.json"
            second = base / "second.json"
            metadata = {"size": 5, "sha256": "b" * 64}
            first.write_text(json.dumps({
                "format": "folder-audit-manifest", "version": 1,
                "files": {"old/a.txt": metadata, "old/b.txt": metadata},
            }), encoding="utf-8")
            second.write_text(json.dumps({
                "format": "folder-audit-manifest", "version": 1,
                "files": {"new/a.txt": metadata},
            }), encoding="utf-8")
            report = compare_manifests(first, second)
            self.assertEqual(report["counts"]["MOVED"], 0)
            self.assertEqual(report["counts"]["ONLY_FIRST"], 2)
            self.assertEqual(report["counts"]["ONLY_SECOND"], 1)


    def test_compare_csv_export_contains_statuses_and_escapes_formulas(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            first = base / "first.json"
            second = base / "second.json"
            same = {"size": 1, "sha256": "a" * 64}
            old_move = {"size": 2, "sha256": "b" * 64}
            first.write_text(json.dumps({
                "format": "folder-audit-manifest", "version": 1,
                "files": {
                    "same.txt": same,
                    "changed.txt": {"size": 2, "sha256": "c" * 64},
                    "old/moved.txt": old_move,
                    "=1+1.txt": {"size": 3, "sha256": "d" * 64},
                },
            }), encoding="utf-8")
            second.write_text(json.dumps({
                "format": "folder-audit-manifest", "version": 1,
                "files": {
                    "same.txt": same,
                    "changed.txt": {"size": 2, "sha256": "e" * 64},
                    "new/moved.txt": old_move,
                    "added.txt": {"size": 4, "sha256": "f" * 64},
                },
            }), encoding="utf-8")
            report = compare_manifests(first, second)
            output = base / "comparison.csv"
            self.assertEqual(write_compare_csv_report(report, output), output.resolve())
            rows = output.read_text(encoding="utf-8-sig")
            self.assertIn("path,status,first_path,second_path,first_size,first_sha256,second_size,second_sha256", rows)
            for status in ("SAME", "CHANGED", "MOVED", "ONLY_FIRST", "ONLY_SECOND"):
                self.assertIn(status, rows)
            self.assertIn("'=1+1.txt", rows)
            self.assertIn("old/moved.txt,new/moved.txt", rows)

    def test_compare_csv_export_refuses_to_overwrite_input_manifest(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            first = base / "first.json"
            second = base / "second.json"
            payload = {"format": "folder-audit-manifest", "version": 1, "files": {}}
            first.write_text(json.dumps(payload), encoding="utf-8")
            second.write_text(json.dumps(payload), encoding="utf-8")
            report = compare_manifests(first, second)
            with self.assertRaises(ValueError):
                write_compare_csv_report(report, first)


if __name__ == "__main__":
    unittest.main()
