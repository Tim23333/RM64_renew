import hashlib, sqlite3, unittest
from pathlib import Path
ROOT = Path(__file__).resolve().parents[4]
ASSET = ROOT / 'bridge/jsb/android/assets/library-v5.sql'
RETAINED = {'metadata','profiles','settings','songs','song_attributes','retained_ratings','charts','chart_revisions','default_charts','media_refs','playlists','playlist_members','playlist_slots','platform_bindings','runs','deletions','identity_aliases','wallets','wallet_initializations','wallet_ledger','tx_receipts'}
class CanonicalV5(unittest.TestCase):
    def setUp(self):
        self.db=sqlite3.connect(':memory:');self.db.executescript(ASSET.read_text(encoding='utf8'))
    def tearDown(self): self.db.close()
    def test_identity_and_exact_tables(self):
        self.assertEqual(self.db.execute('PRAGMA application_id').fetchone(),(1380791860,))
        self.assertEqual(self.db.execute('PRAGMA user_version').fetchone(),(5,))
        self.assertEqual({r[0] for r in self.db.execute("SELECT name FROM sqlite_master WHERE type='table'")},RETAINED)
    def test_preserved_columns(self):
        old=sqlite3.connect(':memory:');old.executescript((ROOT/'tools/tests/fixtures/library-v2.sql').read_text(encoding='utf8'))
        for table in RETAINED:
            original={r[1] for r in old.execute('PRAGMA table_info('+table+')')}
            current={r[1] for r in self.db.execute('PRAGMA table_info('+table+')')}
            self.assertTrue(original<=current,table)
        old.close()
    def test_original_history_bytes_and_alias_markers(self):
        d=self.db;d.execute("INSERT INTO profiles(profile_id,profile_uuid) VALUES('shared','profile')")
        payload=b'\x00original\xffRPR1'
        hashes = tuple(hashlib.sha256(item).hexdigest() for item in (b'r', b'orphan-s', b'orphan-c'))
        d.execute("INSERT INTO runs(run_id,profile_id,song_id,chart_id,chart_revision,title,legacy_path,play_mode,keys,difficulty,engine_id,role_id,role_level,role_name,started_at,played_at,score,outcome,payload_hash,original_payload,run_identity_hash,song_identity_hash,chart_identity_hash) VALUES('r','shared','orphan-s','orphan-c','rev','title','old/path',0,4,0,1,1002,80,'role',1,2,0,0,?,?,?,?,?)",(hashlib.sha256(payload).hexdigest(),payload,*hashes))
        scope='s\nc\nrev\n0/4/0'
        d.execute("INSERT INTO identity_aliases(run_id,original_scope,resolved_scope,original_payload) VALUES('r','old',?,?)",(scope,payload))
        digest=hashlib.sha256(b'orphan-c').hexdigest()
        d.execute("INSERT INTO deletions(deletion_id,entity_kind,identity_hash,permanent,deleted_at,original_payload) VALUES('d','chart',?,1,3,?)",(digest,payload))
        self.assertEqual(d.execute('SELECT original_payload FROM runs').fetchone(),(payload,))
        self.assertEqual(d.execute('SELECT resolved_scope,original_payload FROM identity_aliases').fetchone(),(scope,payload))
        self.assertEqual(d.execute('SELECT entity_id,identity_hash,original_payload FROM deletions').fetchone(),(None,digest,payload))
        self.assertEqual(d.execute('PRAGMA foreign_key_check').fetchall(),[])
    def test_metadata_rejects_old_schema_value(self):
        with self.assertRaises(sqlite3.IntegrityError):
            self.db.execute("INSERT INTO metadata VALUES(1,2,'old','android',0,'READY',1,1)")
if __name__=='__main__': unittest.main(verbosity=2)
