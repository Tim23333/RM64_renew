"""Production Java local owner/queue/SQL, backed by actual SQLite in separate processes."""
from contextlib import closing
import hashlib
import importlib.util
from pathlib import Path
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import unittest

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[3]
JAVA = ROOT / 'bridge/jsb/android/src/com/cocos/game'
BACKEND = HERE / 'sqlite_host.py'
spec = importlib.util.spec_from_file_location('sqlite_host', BACKEND)
backend = importlib.util.module_from_spec(spec)
spec.loader.exec_module(backend)


class LocalRunsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.work = tempfile.TemporaryDirectory()
        cls.build = Path(cls.work.name)
        stubs = dict(backend.STUBS)
        sql = stubs['android/database/sqlite/SQLiteDatabase.java']
        sql = sql.replace('    private final Process process;', '''
    public static final int OPEN_READONLY=1, OPEN_READWRITE=0;
    public static int opens;
    public static SQLiteDatabase openDatabase(String path,Object factory,int flags) {
        opens++;
        try { return new SQLiteDatabase(path); } catch(IOException e) { throw new IllegalStateException(e); }
    }
    private final Process process;''')
        sql = sql.replace('public void close() throws Exception { output.close(); input.close(); if(process.waitFor()!=0) throw new IOException("backend failed"); }',
                          'public void close() { try { output.close(); input.close(); if(process.waitFor()!=0) throw new IOException("backend failed"); } catch(Exception e) { throw new IllegalStateException(e); } }')
        stubs['android/database/sqlite/SQLiteDatabase.java'] = sql
        stubs['android/content/Context.java'] = '''package android.content;
public class Context {
    private final java.io.File directory;
    public Context(java.io.File directory) { this.directory=directory; }
    public Context getApplicationContext() { return this; }
    public java.io.File getNoBackupFilesDir() { directory.mkdirs(); return directory; }
}'''
        stubs['android/util/Log.java'] = """package android.util;
public final class Log {
    public static int e(String tag,String detail,Throwable error) { return 0; }
}"""
        stubs['com/cocos/game/Rm64LibraryLocation.java'] = """package com.cocos.game;
final class Rm64LibraryLocation {
    static java.io.File root() throws java.io.IOException {
        if (Boolean.getBoolean("rm64.storageDenied")) throw new java.io.IOException("storage_permission_required");
        return new java.io.File(System.getProperty("rm64.localRoot")).getCanonicalFile();
    }
}"""
        stubs['com/cocos/game/Rm64LibrarySchema.java'] = """package com.cocos.game;
import android.database.sqlite.SQLiteDatabase;
final class Rm64LibrarySchema {
    static final String DATABASE = "RM-library.sqlite";
    static SQLiteDatabase open(java.io.File root, boolean write) {
        return SQLiteDatabase.openDatabase(new java.io.File(root, DATABASE).getPath(), null,
            write ? SQLiteDatabase.OPEN_READWRITE : SQLiteDatabase.OPEN_READONLY);
    }
}"""
        sources = []
        for name, content in stubs.items():
            path = cls.build / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content, encoding='utf8')
            sources.append(path)
        cls.classes = cls.build / 'classes'
        cls.classes.mkdir()
        production = [JAVA / (name + '.java') for name in ['Rm64LocalRun', 'Rm64LocalRunQueue',
                      'Rm64LocalRunSql', 'Rm64LocalRunOwner']]
        subprocess.run([shutil.which('javac'), '-source', '8', '-target', '8', '-encoding', 'UTF-8', '-d', str(cls.classes),
                        *map(str, sources + production + [HERE / 'LocalRunsHost.java'])], check=True)

    @classmethod
    def tearDownClass(cls):
        cls.work.cleanup()

    def setUp(self):
        self.work = tempfile.TemporaryDirectory()
        self.root = Path(self.work.name)
        schema = (ROOT / 'bridge/jsb/android/assets/library-v5.sql').read_text(encoding='utf8')
        for folder, library in [('A', 'library-A'), ('B', 'library-B')]:
            directory = self.root / folder
            directory.mkdir()
            with closing(sqlite3.connect(directory / 'RM-library.sqlite')) as db:
                db.executescript(schema)
                db.execute("INSERT INTO metadata(id,schema_version,library_id,storage_state,created_at,updated_at) VALUES(1,5,?,'READY',0,0)", (library,))
                db.execute("INSERT INTO profiles(profile_id,profile_uuid) VALUES('shared','uuid')")
                db.commit()

    def tearDown(self):
        self.work.cleanup()

    def run_host(self, case):
        subprocess.run([shutil.which('java'), '-Dfile.encoding=UTF-8', f'-Dpython={sys.executable}', f'-Dbackend={BACKEND}',
                        '-cp', str(self.classes), 'com.cocos.game.LocalRunsHost', str(self.root), case], check=True)

    def rows(self, folder='A'):
        with closing(sqlite3.connect(self.root / folder / 'RM-library.sqlite')) as db:
            return db.execute('SELECT run_id,play_mode,keys,score,original_payload,payload_hash,song_id,song_identity_hash,chart_id,chart_identity_hash FROM runs ORDER BY run_id').fetchall()

    def pending(self):
        return list((self.root / 'private/rm64-local-runs-v1').glob('*/*.run'))

    def test_cold_recovery_lost_ack_and_modes(self):
        self.run_host('enqueue')
        self.assertEqual(len(self.pending()), 4)
        self.assertEqual(len(self.rows()), 1)
        self.run_host('recover')  # new JVM, no retained owner or connection
        rows = self.rows()
        self.assertEqual([(r[1], r[2]) for r in rows], [(0, 4), (0, 5), (0, 6), (1, 0)])
        self.assertFalse(self.pending())
        for r in rows:
            self.assertEqual(hashlib.sha256(r[4]).hexdigest(), r[5])
            self.assertEqual(hashlib.sha256(r[6].encode()).hexdigest(), r[7])
            self.assertEqual(hashlib.sha256(r[8].encode()).hexdigest(), r[9])
        self.assertEqual((self.root / 'private/rm64-papa-records-v1/old/old.run').read_bytes(), bytes([1, 2, 3]))

    def test_failed_commit_persists_until_cold_retry(self):
        self.run_host('pending')
        self.assertEqual(len(self.pending()), 1)
        self.assertFalse(self.rows())
        with closing(sqlite3.connect(self.root / 'A/RM-library.sqlite')) as db:
            db.execute('DROP TRIGGER unavailable')
        self.run_host('recover')
        self.assertEqual(len(self.rows()), 1)
        self.assertFalse(self.pending())

    def test_path_relocation_preserves_pending_and_lost_ack_for_same_library(self):
        self.run_host('enqueue')
        self.assertEqual(len(self.pending()), 4)
        self.run_host('recover-foreign')
        self.assertEqual(len(self.pending()), 4)
        self.assertFalse(self.rows('B'))
        (self.root / 'A').rename(self.root / 'relocated')
        self.run_host('recover-moved')
        self.assertEqual([int(row[0], 16) for row in self.rows('relocated')], [1, 2, 3, 4])
        self.assertFalse(self.pending())

    def test_cancelled_papa_restart_preserves_exit_without_starting_again(self):
        self.run_host('papa_restart')
        self.assertEqual(len(self.pending()), 1)
        with closing(sqlite3.connect(self.root / 'A/RM-library.sqlite')) as db:
            db.execute('DROP TRIGGER unavailable')
        self.run_host('recover')
        self.assertIn((format(2, '032x'), 1, 0), [row[:3] for row in self.rows()])
        self.assertFalse(self.pending())

    def test_permission_is_checked_before_opening_a_queued_target(self):
        self.run_host('permission')
        self.assertEqual([(r[1], r[2]) for r in self.rows()], [(1, 0)])
        self.assertFalse(self.pending())

    def test_failed_journal_publication_survives_leaving_round_in_process(self):
        self.run_host('journal')
        self.assertEqual([(r[1], r[2]) for r in self.rows()], [(1, 0)])
        self.assertFalse(self.pending())

    def test_delete_after_lost_ack_before_cold_replay(self):
        self.run_host('enqueue')
        run_id = format(4, '032x')
        with closing(sqlite3.connect(self.root / 'A/RM-library.sqlite')) as db:
            db.execute('DELETE FROM runs WHERE run_id=?', (run_id,))
            db.execute("INSERT INTO deletions(deletion_id,entity_kind,entity_id,permanent,deleted_at) VALUES('after-ack','run',?,1,1)", (run_id,))
            db.commit()
        self.run_host('recover')
        self.assertEqual([int(r[0], 16) for r in self.rows()], [1, 2, 3])
        self.assertFalse(self.pending())

    def test_frozen_root_and_library_identity(self):
        self.run_host('identity')
        self.assertEqual(len(self.rows()), 1)
        self.assertFalse(self.rows('B'))
        self.assertEqual(len(self.pending()), 1)

    def test_id_hash_tombstones_and_profile_scope(self):
        self.run_host('tombstones')
        self.assertEqual(len(self.rows()), 1)
        self.assertEqual(int(self.rows()[0][0], 16), 7)
        self.assertFalse(self.pending())

    def test_conflicts_corruption_and_good_entry_progress(self):
        self.run_host('conflicts')
        self.assertEqual([int(r[0], 16) for r in self.rows()], [1, 2])
        self.assertEqual(len(self.pending()), 2)

    def test_papa_immutable_payload_and_canonical_entry(self):
        self.run_host('papa')
        self.assertEqual([(r[1], r[2]) for r in self.rows()], [(1, 0)])

    def test_canonical_classic_payload_4_5_6k(self):
        self.run_host('classic')

    def test_v5_required_without_auto_migration(self):
        self.run_host('version')
        self.assertFalse(self.rows())
        self.assertEqual(len(self.pending()), 1)


if __name__ == '__main__':
    unittest.main()
