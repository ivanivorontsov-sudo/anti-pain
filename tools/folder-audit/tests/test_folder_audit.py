import json
import tempfile
import unittest
from pathlib import Path
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from folder_audit import write_snapshot, verify

class SnapshotTests(unittest.TestCase):
    def test_roundtrip_and_detect_changes(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp); folder = base / "data"; folder.mkdir()
            (folder / "a.txt").write_text("alpha", encoding="utf-8")
            (folder / "sub").mkdir(); (folder / "sub" / "b.bin").write_bytes(b"\x00\xff")
            manifest = base / "snapshot.json"
            write_snapshot(folder, manifest)
            self.assertTrue(verify(folder, manifest)["ok"])
            (folder / "a.txt").write_text("beta", encoding="utf-8")
            (folder / "new.txt").write_text("new", encoding="utf-8")
            (folder / "sub" / "b.bin").unlink()
            report = verify(folder, manifest)
            self.assertEqual(report["counts"], {"OK": 0, "NEW": 1, "CHANGED": 1, "MISSING": 1})
            self.assertFalse(report["ok"])

    def test_refuses_manifest_inside_scanned_folder(self):
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            with self.assertRaises(ValueError): write_snapshot(folder, folder / "manifest.json")

    def test_rejects_unknown_manifest(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp); folder = base / "data"; folder.mkdir()
            bad = base / "bad.json"; bad.write_text(json.dumps({"format":"other","version":1,"files":{}}))
            with self.assertRaises(ValueError): verify(folder, bad)

if __name__ == "__main__": unittest.main()
