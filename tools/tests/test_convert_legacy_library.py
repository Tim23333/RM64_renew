import hashlib
from contextlib import closing
import importlib.util
import json
from pathlib import Path
import sqlite3
import struct
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from legacy_library_fixture import create

REPO = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location('converter', REPO / 'tools/convert_legacy_library.py')
c = importlib.util.module_from_spec(spec)
spec.loader.exec_module(c)
SCHEMA = c.DEFAULT_SCHEMA
SCRATCH = REPO / 'work/v5-converter'
SCRATCH.mkdir(parents=True, exist_ok=True)


class ConverterTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(dir=SCRATCH)
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.source = create(self.root / 'old')
        self.target = self.root / 'local-v5'

    def edit(self, sql, args=()):
        with closing(sqlite3.connect(self.source / c.DATABASE)) as db, db:
            db.execute(sql, args)

    def run_convert(self, **kwargs):
        return c.convert(self.source, self.target, SCHEMA, **kwargs)

    def setting(self, scope, key):
        with closing(sqlite3.connect(self.target / c.DATABASE)) as db:
            return db.execute('SELECT value,value_type FROM settings WHERE scope=? AND key=?', (scope, key)).fetchone()

    def put(self, scope, key, value):
        self.edit("INSERT OR REPLACE INTO settings(profile_id,scope,key,value,value_type) VALUES('shared',?,?,?,'utf8')", (scope, key, value))

    def assert_rejected(self, contains):
        before = c.sha_file(self.source / c.DATABASE)
        with self.assertRaises((c.ConversionError, OSError, sqlite3.Error)) as error:
            self.run_convert()
        self.assertIn(contains, str(error.exception))
        self.assertFalse(self.target.exists())
        self.assertEqual(before, c.sha_file(self.source / c.DATABASE))
        self.assertEqual([], list(self.root.glob('.local-v5.converting-*')))

    def test_papa_offset_converts_only_at_external_boundary(self):
        ms = -35
        magic = 0x31445050
        blob = struct.pack('<4i', magic, 1, ms, magic ^ 1 ^ ms ^ 0x7E2A51C3)
        self.edit("INSERT INTO settings(profile_id,scope,key,value,value_type) VALUES('shared','native','papa-delay.bin',?,'blob')", (blob,))
        self.run_convert()
        self.assertEqual(self.setting('rm64.papa', 'judge-offset-ms'), (b'-35', 'utf8'))
        self.assertIsNone(self.setting('native', 'papa-delay.bin'))

    def test_all_versions_preserve_current_rows_and_exclude_history(self):
        for version in (2, 3, 4):
            with self.subTest(version=version):
                source = create(self.root / f'v{version}', version)
                target = self.root / f'out{version}'
                before = c.sha_file(source / c.DATABASE)
                receipt = c.convert(source, target, SCHEMA)
                self.assertEqual(before, c.sha_file(source / c.DATABASE))
                self.assertEqual(1, receipt['orphans']['hashOnlyTombstones'])
                self.assertEqual(1, receipt['orphans']['runsWithoutSong'])
                self.assertEqual({'copied': 3}, receipt['mediaSummary'])
                self.assertEqual(2, receipt['targetRows']['runs'])
                with closing(sqlite3.connect(source / c.DATABASE)) as old, closing(sqlite3.connect(target / c.DATABASE)) as new:
                    self.assertEqual(5, new.execute('PRAGMA user_version').fetchone()[0])
                    self.assertEqual(c.APP_ID, new.execute('PRAGMA application_id').fetchone()[0])
                    self.assertEqual(5, new.execute('SELECT schema_version FROM metadata').fetchone()[0])
                    for table in ('deletions', 'identity_aliases', 'wallets', 'chart_revisions',
                                  'wallet_initializations', 'wallet_ledger', 'tx_receipts',
                                  'profiles', 'media_refs', 'platform_bindings', 'playlist_slots'):
                        self.assertEqual(old.execute('SELECT * FROM ' + table).fetchall(), new.execute('SELECT * FROM ' + table).fetchall())
                    self.assertEqual(old.execute('SELECT original_payload FROM runs ORDER BY run_id').fetchall(), new.execute('SELECT original_payload FROM runs ORDER BY run_id').fetchall())
                    self.assertFalse(set(c.tables(new)) & c.HISTORICAL)
                    if version >= 3:
                        self.assertEqual(('显示题',), new.execute("SELECT value FROM song_attributes WHERE key='rm64.display.title'").fetchone())
                        self.assertEqual(1, receipt['oldQueue']['result_outbox']['rows'])
                serialized = json.dumps(receipt)
                self.assertNotIn('secret-body', serialized)
                self.assertNotIn('private-ciphertext', serialized)
                self.assertNotIn('private-session', serialized)
                self.assertEqual(c.sha_file(target / c.DATABASE), receipt['targetDatabaseSha256'])

    def test_snapshot_roles_differ_and_speed_offset_migrate(self):
        self.run_convert()
        self.assertEqual((b'0', 'utf8'), self.setting('rm64.classic', 'entry-role'))
        self.assertEqual((b'1012', 'utf8'), self.setting('rm64.papa', 'entry-role'))
        self.assertEqual((b'3', 'utf8'), self.setting('rm64.classic', 'scroll-speed'))
        self.assertEqual((b'20', 'utf8'), self.setting('rm64.classic', 'judge-offset-ms'))
        self.assertIsNone(self.setting('game', 'snapshot'))

    def test_explicit_classic_selection_synchronizes_both_modes(self):
        self.put('rm64.classic', 'entry-role', b'1017')
        self.put('rm64.papa', 'entry-role', b'1002')
        self.run_convert()
        for scope in ('rm64.classic', 'rm64.papa'):
            self.assertEqual((b'1017', 'utf8'), self.setting(scope, 'entry-role'))

    def test_existing_current_settings_take_priority(self):
        self.put('rm64.classic', 'scroll-speed', b'4')
        self.put('rm64.classic', 'legacy-scroll-speed', b'2')
        self.put('rm64.classic', 'judge-offset-ms', b'-10')
        self.put('rm64.papa', 'entry-role', b'1003')
        self.run_convert()
        self.assertEqual((b'4', 'utf8'), self.setting('rm64.classic', 'scroll-speed'))
        self.assertIsNone(self.setting('rm64.classic', 'legacy-scroll-speed'))
        self.assertEqual((b'-10', 'utf8'), self.setting('rm64.classic', 'judge-offset-ms'))
        self.assertEqual((b'1003', 'utf8'), self.setting('rm64.papa', 'entry-role'))

    def test_old_speed_rename(self):
        self.put('rm64.classic', 'legacy-scroll-speed', b'2')
        self.run_convert()
        self.assertEqual((b'2', 'utf8'), self.setting('rm64.classic', 'scroll-speed'))

    def test_v1_snapshot_offset_zero(self):
        self.put('game', 'snapshot', b'1,1002,0,0,0,0,1,1')
        self.run_convert()
        self.assertEqual((b'1002', 'utf8'), self.setting('rm64.classic', 'entry-role'))
        self.assertEqual((b'0', 'utf8'), self.setting('rm64.classic', 'judge-offset-ms'))

    def test_invalid_snapshot_rejected(self):
        self.put('game', 'snapshot', b'2,1002')
        self.assert_rejected('snapshot')

    def test_invalid_current_role_rejected(self):
        self.put('rm64.classic', 'entry-role', b'999')
        self.assert_rejected('entry-role')

    def test_invalid_utf8_rejected(self):
        self.put('rm64.classic', 'entry-role', b'\xff')
        self.assert_rejected('UTF-8')

    def test_existing_playlist_member_position_wins(self):
        self.edit("INSERT INTO playlist_members VALUES('p1','s1',42)")
        receipt = self.run_convert()
        with closing(sqlite3.connect(self.target / c.DATABASE)) as db:
            self.assertEqual([('p1', 's1', 42)], db.execute('SELECT * FROM playlist_members').fetchall())
        self.assertEqual(1, receipt['legacyMapping']['playlist_unmapped'])
        self.assertEqual(1, receipt['legacyMapping']['playlist_members_existing'])

    def test_new_display_attributes_win(self):
        self.source = create(self.root / 'v3', 3)
        self.edit("INSERT INTO song_attributes VALUES('s1','rm64.display.title','新题')")
        self.edit("INSERT INTO song_attributes VALUES('s1','artist','新作者')")
        self.run_convert()
        with closing(sqlite3.connect(self.target / c.DATABASE)) as db:
            self.assertEqual([('artist', '新作者'), ('rm64.display.title', '新题')], db.execute('SELECT key,value FROM song_attributes ORDER BY key').fetchall())

    def test_stale_overlay_not_mapped(self):
        self.source = create(self.root / 'v3', 3)
        self.edit("UPDATE song_display_titles SET audio_digest='different'")
        receipt = self.run_convert()
        self.assertEqual(1, receipt['legacyMapping']['display_overlay_digest_mismatch'])

    def test_missing_media_reported_not_synthesized(self):
        (self.source / 'res/song/a/cover.png').unlink()
        receipt = self.run_convert()
        self.assertEqual({'copied': 2, 'missing': 1}, receipt['mediaSummary'])
        self.assertFalse((self.target / 'res/song/a/cover.png').exists())

    def test_missing_required_audio_preserves_known_runtime_failure(self):
        (self.source / 'res/song/a/audio.mp3').unlink()
        receipt = self.run_convert()
        self.assertEqual(1, receipt['mediaSummary']['missing'])
        with closing(sqlite3.connect(self.target / c.DATABASE)) as db:
            self.assertEqual(('res/song/a/audio.mp3',), db.execute('SELECT audio FROM songs').fetchone())

    def test_complete_media_mode_rejects_missing(self):
        (self.source / 'res/song/a/audio.mp3').unlink()
        with self.assertRaisesRegex(c.ConversionError, 'Missing media'):
            self.run_convert(require_complete_media=True)
        self.assertFalse(self.target.exists())

    def test_digest_failure_not_published(self):
        (self.source / 'res/song/a/audio.mp3').write_bytes(b'changed')
        self.assert_rejected('digest mismatch')

    def test_conflicting_media_declarations_rejected(self):
        self.edit("UPDATE chart_revisions SET digest=?", ('0' * 64,))
        self.assert_rejected('Conflicting media')

    def test_declared_size_rejected(self):
        self.edit("INSERT INTO media_refs(media_id,relative_path,byte_length,kind) VALUES('m','res/song/a/audio.mp3',1,'audio')")
        self.assert_rejected('size mismatch')

    def test_traversal_rejected(self):
        self.edit("UPDATE songs SET background='res/../outside'")
        self.assert_rejected('under res/')

    def test_windows_device_filename_rejected(self):
        self.edit("UPDATE songs SET background='res/CON.png'")
        self.assert_rejected('under res/')

    def test_absolute_media_path_rejected(self):
        self.edit("UPDATE songs SET background='/outside.png'")
        self.assert_rejected('under res/')

    def test_readonly_source_does_not_need_write_access(self):
        database = self.source / c.DATABASE
        database.chmod(0o444)
        self.addCleanup(database.chmod, 0o666)
        before = database.stat().st_mtime_ns
        self.run_convert()
        self.assertEqual(before, database.stat().st_mtime_ns)

    def test_destination_cannot_be_nested_in_source(self):
        self.target = self.source / 'new'
        self.assert_rejected('separate trees')

    def test_nonready_source_rejected(self):
        self.edit("UPDATE metadata SET storage_state='MIGRATING'")
        self.assert_rejected('READY')

    def test_wrong_source_version_rejected(self):
        self.edit('PRAGMA user_version=5')
        self.assert_rejected('user_version')

    def test_broken_blob_and_null_tombstone_fields_are_not_normalized(self):
        self.edit("UPDATE deletions SET identity_hash='UnCaNoNiCaL',entity_id=NULL,original_payload=?", (b'\x00\xff\x80',))
        self.edit("UPDATE identity_aliases SET original_scope=' Raw\u00e9 ',resolved_scope='RESOLVED ',original_payload=?", (b'\x00\xfe',))
        self.run_convert()
        with closing(sqlite3.connect(self.source / c.DATABASE)) as old, closing(sqlite3.connect(self.target / c.DATABASE)) as new:
            for table in ('deletions', 'identity_aliases'):
                self.assertEqual(old.execute('SELECT * FROM ' + table).fetchall(), new.execute('SELECT * FROM ' + table).fetchall())

    def test_unreferenced_credentials_not_copied(self):
        (self.source / 'credentials.json').write_text('private-fixture', encoding='utf8')
        self.run_convert()
        self.assertFalse((self.target / 'credentials.json').exists())

    def test_unknown_source_table_rejected(self):
        self.edit('CREATE TABLE unexpected(value BLOB)')
        self.assert_rejected('Unknown source tables')

    def test_unknown_current_column_rejected(self):
        self.edit('ALTER TABLE songs ADD extra TEXT')
        self.assert_rejected('Unknown source columns')

    def test_foreign_key_corruption_rejected(self):
        self.edit("UPDATE charts SET song_id='missing'")
        self.assert_rejected('foreign_key_check')

    def test_live_wal_rejected_without_checkpoint(self):
        sidecar = Path(str(self.source / c.DATABASE) + '-wal')
        sidecar.write_bytes(b'live-fixture')
        self.assert_rejected('WAL/journal')
        self.assertEqual(b'live-fixture', sidecar.read_bytes())

    def test_existing_target_never_touched(self):
        self.target.mkdir()
        marker = self.target / 'keep'
        marker.write_bytes(b'keep')
        with self.assertRaisesRegex(c.ConversionError, 'must not exist'):
            self.run_convert()
        self.assertEqual(b'keep', marker.read_bytes())

    def test_target_created_during_publication_not_replaced(self):
        original = c.publish

        def race(stage, target):
            target.mkdir()
            original(stage, target)

        with patch.object(c, 'publish', race), self.assertRaises(OSError):
            self.run_convert()
        self.assertEqual([], list(self.target.iterdir()))

    def test_injected_write_failure_cleans_only_staging(self):
        with patch.object(c, 'copy_media', side_effect=OSError('disk full')):
            self.assert_rejected('disk full')

    def test_source_mutation_before_publish_rejected(self):
        original = c.copy_media

        def changed(*args):
            result = original(*args)
            self.edit("UPDATE songs SET title='concurrent edit'")
            return result

        with patch.object(c, 'copy_media', changed), self.assertRaisesRegex(c.ConversionError, 'changed during'):
            self.run_convert()
        self.assertFalse(self.target.exists())

    def test_derived_identity_columns_exact_utf8(self):
        # Simulate integration's announced addition without writing the runtime tree.
        sql = SCHEMA.read_text('utf8')
        if 'song_identity_hash' not in sql:
            sql += '\nALTER TABLE runs ADD COLUMN song_identity_hash TEXT NOT NULL DEFAULT "";'
            sql += '\nALTER TABLE runs ADD COLUMN chart_identity_hash TEXT NOT NULL DEFAULT "";'
        schema = self.root / 'with-hashes.sql'
        schema.write_text(sql, encoding='utf8')
        self.edit("UPDATE runs SET song_id='歌曲\u00e9',chart_id='Raw/Chart' WHERE run_id='orphan'")
        receipt = c.convert(self.source, self.target, schema)
        self.assertEqual(2, receipt['derivedRunHashes']['song_identity_hash'])
        with closing(sqlite3.connect(self.target / c.DATABASE)) as db:
            row = db.execute("SELECT song_identity_hash,chart_identity_hash FROM runs WHERE run_id='orphan'").fetchone()
            self.assertEqual((hashlib.sha256('歌曲\u00e9'.encode()).hexdigest(), hashlib.sha256(b'Raw/Chart').hexdigest()), row)

    def test_cli_receipt_and_failure_exit(self):
        command = [sys.executable, '-B', str(REPO / 'tools/convert_legacy_library.py'), '--source', str(self.source), '--target', str(self.target)]
        first = subprocess.run(command, capture_output=True, text=True, encoding='utf8')
        self.assertEqual(0, first.returncode, first.stderr)
        self.assertEqual('PASS', json.loads(first.stdout)['status'])
        second = subprocess.run(command, capture_output=True, text=True, encoding='utf8')
        self.assertEqual(1, second.returncode)
        self.assertIn('must not exist', second.stderr)
        report = json.loads((self.target / 'conversion-receipt.json').read_text('utf8'))
        self.assertEqual(c.sha_file(self.target / c.DATABASE), report['targetDatabaseSha256'])


if __name__ == '__main__':
    unittest.main()
