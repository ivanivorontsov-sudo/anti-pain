import json
import tempfile
import unittest
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from folder_audit import verify, write_csv_report, write_snapshot


class SnapshotTests(unittest.TestCase):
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
            self.assertNotIn("=1+1.txt", content)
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


if __name__ == "__main__":
    unittest.main()
