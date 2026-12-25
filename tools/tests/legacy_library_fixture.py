"""Synthetic legacy public libraries; never reads a user's payloads."""
import hashlib
import json
from pathlib import Path
import sqlite3

def create(root, version=2):
    root = Path(root)
    root.mkdir(parents=True)
    schema = json.loads((Path(__file__).with_name('fixtures') / 'p466-schema.json').read_text('utf-8'))
    db = sqlite3.connect(root / 'RM-library.sqlite')
    for sql in schema['DDL']:
        db.execute(sql)
    for v in range(3, version + 1):
        for sql in schema[f'UPGRADE_V{v}']:
            db.execute(sql)
    db.execute(f'PRAGMA user_version={version}')
    db.execute("INSERT INTO metadata VALUES(1,2,'fixture-library','android',17,'READY',100,200)")
    db.execute("INSERT INTO profiles(profile_id,profile_uuid) VALUES('shared','fixture-profile')")
    for rel, payload in [('res/song/a/audio.mp3', b'audio-fixture'),
                         ('res/song/a/chart.imd', b'chart-fixture'),
                         ('res/song/a/cover.png', b'cover-fixture')]:
        p = root / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_bytes(payload)
    audio = hashlib.sha256(b'audio-fixture').hexdigest()
    chart = hashlib.sha256(b'chart-fixture').hexdigest()
    db.execute("INSERT INTO songs(song_id,storage_key,title,audio,audio_digest,title_image,revision) VALUES('s1','old-key','原题','res/song/a/audio.mp3',?,'res/song/a/cover.png',3)", (audio,))
    db.execute("INSERT INTO charts(chart_id,song_id,file,digest,slot,format,rating,revision) VALUES('c1','s1','res/song/a/chart.imd',?,'4k_hd','imd',9,4)", (chart,))
    db.execute("INSERT INTO chart_revisions VALUES('c1',?,'res/song/a/chart.imd',4,?)", (chart, b'\x00revision\xff'))
    db.execute("INSERT INTO default_charts VALUES('s1','4k_hd','c1')")
    db.execute("INSERT INTO retained_ratings VALUES('s1','4k_hd',9)")
    db.execute("INSERT INTO media_refs VALUES('m1','s1','c1','res/song/a/chart.imd','original.imd',?,13,'chart',?)", (chart, b'\x00media\xff'))
    db.execute("INSERT INTO platform_bindings VALUES('android','song','old-native','s1',NULL,17,'generation')")
    db.execute("INSERT INTO settings(profile_id,scope,key,value,value_type) VALUES('shared','game','snapshot',?,'utf8')", (b'2,1012,0,0,0,0,0,3,20',))
    for rid, sid, cid in [('run1', 's1', 'c1'), ('orphan', 'lost-song', 'lost-chart')]:
        db.execute("INSERT INTO runs VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                   (rid, 'shared', sid, cid, chart, '旧成绩', 'legacy', 0, 'native-default', 4, 2, 1, 1012, 120, '角色', 10, 20, 123, 0, 'payload-hash', b'\x00raw\xff'))
    db.execute("INSERT INTO deletions VALUES('hash-only','shared','chart',NULL,'aBcD','old-revision',1,1,'op',?)", (b'\x00tombstone\xff',))
    db.execute("INSERT INTO identity_aliases VALUES('orphan','Raw Scope','Resolved Scope','old-source',?)", (b'\x00alias\xff',))
    db.execute("INSERT INTO wallets VALUES('shared',10,20,30,40,2)")
    db.execute("INSERT INTO wallet_initializations VALUES('shared','wallet-init',10,'legacy')")
    db.execute("INSERT INTO wallet_ledger VALUES('ledger','shared','reward',0,20,10,10,0,20,30,30,40,40,20,'ledger-hash')")
    db.execute("INSERT INTO tx_receipts VALUES('tx','tx-hash','library',?,17,20)", (b'\x00receipt\xff',))
    db.execute("INSERT INTO playlists VALUES('p1','歌单',0,1,1,NULL)")
    db.execute("INSERT INTO playlist_slots VALUES('android',3,'p1')")
    db.execute("INSERT INTO playlist_quick_slots VALUES(3,'old-category')")
    db.execute("INSERT INTO playlist_engine_bindings VALUES('classic','p1')")
    db.execute("INSERT INTO playlist_legacy_members VALUES('p1',7,'old-key')")
    db.execute("INSERT INTO playlist_legacy_members VALUES('p1',8,'missing-key')")
    if version >= 3:
        db.execute("INSERT INTO song_display_titles VALUES('s1','显示题','作者',?,'fixture')", (audio,))
        db.execute("INSERT INTO run_intents(run_id,body,body_sha256,created_at) VALUES('old-queue','secret-body','sha',1)")
        db.execute("INSERT INTO result_outbox(run_id,body,body_sha256,created_at) VALUES('old-queue','secret-body','sha',1)")
    if version >= 4:
        db.execute("INSERT INTO online_installation VALUES(1,'private-installation')")
        db.execute("INSERT INTO online_session VALUES(1,'fixture-server','private-user','private-session','owner',?,?,?,0)",
                   (b'private-iv', b'private-ciphertext', b'private-wrapped-key'))
    db.commit()
    db.close()
    return root
