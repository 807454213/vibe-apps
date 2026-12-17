import json
import tempfile
import unittest
from pathlib import Path

from ops import backup, restore, verify
from service import Application, Config


class BackupTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.source = self.root / "live.sqlite3"
        self.app = Application(Config(self.source))

    def test_live_wal_backup_restores_complete_data_in_new_file(self):
        with self.app.store.connect() as live:
            live.execute("INSERT INTO daily VALUES(123,42)")
            manifest = backup(self.source, self.root / "backup")
            self.assertTrue(verify(manifest).is_file())
            target = restore(manifest, self.root / "restored.sqlite3")
        restored = Application(Config(target))
        with restored.store.connect() as db:
            self.assertEqual(42, db.execute("SELECT attempts FROM daily WHERE day=123").fetchone()[0])

    def test_restore_refuses_to_overwrite_existing_database(self):
        manifest = backup(self.source, self.root / "backup")
        with self.assertRaises(FileExistsError):
            restore(manifest, self.source)

    def test_tampered_copy_is_not_restored(self):
        manifest = backup(self.source, self.root / "backup")
        target = verify(manifest)
        with target.open("ab") as stream:
            stream.write(b"modified")
        with self.assertRaises(ValueError):
            restore(manifest, self.root / "must-not-exist.sqlite3")
        self.assertFalse((self.root / "must-not-exist.sqlite3").exists())

    def test_manifest_cannot_select_a_file_outside_its_directory(self):
        manifest = self.root / "manifest.json"
        manifest.write_text(json.dumps({"file": "../elsewhere.sqlite3", "sha256": "0" * 64}), encoding="utf-8")
        with self.assertRaises(ValueError):
            verify(manifest)


if __name__ == "__main__":
    unittest.main()
