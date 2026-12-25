"""Release-source boundary and fresh v5 library contract."""
import json
import sqlite3
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
ASSET = "bridge/jsb/android/assets/library-v5.sql"
OLD_TABLES = {
    "run_intents", "result_outbox", "online_installation", "online_session",
    "song_display_titles", "playlist_legacy_members", "legacy_sources", "migration_items",
}


class V5RuntimeBoundary(unittest.TestCase):
    def test_release_excludes_legacy_entrypoints(self):
        files = json.loads((ROOT / "bridge/jsb/build-inputs.json").read_text(encoding="utf-8"))["files"]
        self.assertIn(ASSET, files)
        self.assertFalse(any(path.startswith(("tools/", "reference/", "app/tests/")) for path in files))
        self.assertFalse(any("library-v2.sql" in path or "Rm64LibraryMigration" in path
                             or "Rm64LibrarySnapshot" in path or "ShellPreview" in path for path in files))
        self.assertNotIn("layoutShell", (ROOT / "app/assets/shell/ShellLayout.ts").read_text(encoding="utf-8"))
        historical = ("framework_library_directory_v1", "rm-library-manager", "playlist_legacy_members",
                      "song_display_titles", "legacySnapshotFields", "selectSharedStorage", "migrateLegacy",
                      "papa-delay.bin", "legacy-scroll-speed", "rm64-papa-records-v1", "Rm64PapaRecord")
        converters = {"Rm64LibraryImport.java", "Rm64LegacyLibraryDirectory.java", "Rm64LegacyLibraryDatabase.java"}
        for path in files:
            if not path.endswith((".java", ".ts")):
                continue
            with self.subTest(path=path):
                content = (ROOT / path).read_text(encoding="utf-8-sig")
                name = Path(path).name
                if name != "Rm64LegacyLibraryDatabase.java":
                    self.assertFalse([word for word in historical if word in content])
                if name not in converters:
                    self.assertFalse([word for word in ("Rm64LegacyLibraryDirectory", "Rm64LegacyLibraryDatabase")
                                      if word in content])

    def test_v5_schema_keeps_durable_identity_without_legacy_tables(self):
        with sqlite3.connect(":memory:") as db:
            db.executescript((ROOT / ASSET).read_text(encoding="utf-8"))
            self.assertEqual(db.execute("PRAGMA application_id").fetchone()[0], 0x524D3634)
            self.assertEqual(db.execute("PRAGMA user_version").fetchone()[0], 5)
            tables = {name for (name,) in db.execute("SELECT name FROM sqlite_master WHERE type='table'")}
            self.assertFalse(tables & OLD_TABLES)
            self.assertTrue({"songs", "chart_revisions", "runs", "deletions", "identity_aliases"} <= tables)
            run_columns = {name for _, name, *_ in db.execute("PRAGMA table_info(runs)")}
            self.assertTrue({"original_payload", "run_identity_hash", "song_identity_hash", "chart_identity_hash"} <= run_columns)


if __name__ == "__main__":
    unittest.main()
