"""Run the Classic Android catalog query against the shared library schema."""

import json
from pathlib import Path
import re
import sqlite3
import unittest


ANDROID = Path(__file__).with_name("android")
JAVA = ANDROID / "src/com/cocos/game/Rm64ClassicLibrary.java"
DDL = ANDROID / "assets/library-v5.sql"
SETTINGS = ANDROID / "src/com/cocos/game/Rm64LibrarySettings.java"


def java_sql(source, name):
    expression = source.split(f"private static final String {name} =", 1)[1].split(";", 1)[0]
    tokens = re.findall(r'"(?:[^"\\]|\\.)*"|\b(?:SELECT|KEY_SLOTS)\b', expression)
    return "".join(json.loads(token) if token.startswith('"') else java_sql(source, token) for token in tokens)


class ClassicCatalogTests(unittest.TestCase):
    def setUp(self):
        source = JAVA.read_text(encoding="utf-8")
        self.select = java_sql(source, "SELECT")
        self.filters_query = java_sql(source, "FILTERS")
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.executescript(DDL.read_text(encoding="utf-8"))
        self.db.executescript("""
            INSERT INTO songs(song_id,storage_key,title,audio,audio_digest)
                VALUES('s','store','Faraway','res/current/audio.mp3','audio-digest');
            INSERT INTO charts(chart_id,song_id,file,digest,slot,format,rating)
                VALUES('c','s','res/current/play.imd','same-digest','4k/ez','imd',0);
            INSERT INTO default_charts(song_id,slot,chart_id) VALUES('s','4k/ez','c');
            INSERT INTO chart_revisions(chart_id,digest,file) VALUES('c','same-digest','res/historical/play.imd');
            INSERT INTO media_refs(media_id,song_id,chart_id,kind,relative_path,digest) VALUES
                ('m1','s','c','chart','res/historical/play.imd','same-digest'),
                ('m2','s','c','chart','res/current/play.imd','same-digest'),
                ('m3','s','','audio','res/current/audio.mp3','audio-digest');
        """)

    def catalog(self):
        return self.db.execute(self.select + " AND c.slot=?", ("4k/ez",)).fetchall()

    def test_relocated_default_uses_registered_current_file(self):
        (chart,) = self.catalog()
        self.assertEqual(chart[1:3], ("c", "same-digest"))
        self.assertEqual(chart[10], "res/current/play.imd")

    def test_current_file_must_have_matching_media_reference(self):
        self.db.execute("UPDATE media_refs SET digest='other' WHERE media_id='m2'")
        self.assertEqual(self.catalog(), [])

    def test_current_digest_must_have_matching_revision(self):
        self.db.execute("UPDATE chart_revisions SET digest='other' WHERE chart_id='c'")
        self.assertEqual(self.catalog(), [])

    def filters(self, keys):
        return self.db.execute(self.filters_query, tuple(f"{keys}k/{d}" for d in ("ez", "nm", "hd"))).fetchall()

    def test_system_filters_preserve_empty_favorites_and_filter_by_key_type(self):
        self.assertEqual(self.filters(4), [("all", "全部", "s"), ("favorites", "收藏", None)])
        for keys in (5, 6):
            self.assertEqual(self.filters(keys), [("all", "全部", None), ("favorites", "收藏", None)])

    def test_filters_use_visible_android_slots_and_real_song_ids_in_catalog_order(self):
        self.db.executescript("""
            INSERT INTO songs(song_id,storage_key,title,audio,audio_digest,position)
                VALUES('s2','store2','Alpha','res/two.mp3','d2',-1),
                      ('s3','store3','No eligible chart','res/three.mp3','d3',-2);
            INSERT INTO charts(chart_id,song_id,file,digest,slot,format,rating)
                VALUES('c2','s2','res/two.imd','dc2','4k/nm','imd',0),
                      ('c3','s','res/snd.imd','dc3','4k/hd','imd',0);
            INSERT INTO default_charts(song_id,slot,chart_id) VALUES('s2','4k/nm','c2'), ('s','4k/hd','c3');
            INSERT INTO chart_revisions(chart_id,digest) VALUES('c2','dc2'), ('c3','dc3');
            INSERT INTO media_refs(media_id,song_id,chart_id,kind,relative_path,digest) VALUES
                ('n1','s2','c2','chart','res/two.imd','dc2'),
                ('n2','s2','','audio','res/two.mp3','d2'),
                ('n3','s','c3','chart','res/snd.imd','dc3');
            INSERT INTO playlists(playlist_id,name,position,visible) VALUES
                ('favorites','收藏',-1,1), ('empty','空分类',5,1), ('custom','已编入',3,1),
                ('hidden','隐藏',0,0), ('off','未编入',1,1), ('ios','iOS 分类',2,1);
            INSERT INTO playlist_slots(platform,slot,playlist_id) VALUES
                ('android',0,'favorites'), ('android',1,'empty'), ('android',2,'custom'),
                ('android',3,'hidden'), ('ios',1,'ios');
            INSERT INTO playlist_members(playlist_id,song_id,position) VALUES
                ('favorites','s',0), ('favorites','s2',1), ('favorites','s3',2),
                ('custom','s',0), ('custom','s2',1);
        """)
        self.assertEqual(self.filters(4), [
            ("all", "全部", "s2"), ("all", "全部", "s"),
            ("favorites", "收藏", "s2"), ("favorites", "收藏", "s"),
            ("empty", "空分类", None), ("custom", "已编入", "s2"), ("custom", "已编入", "s"),
        ])
        self.db.execute("UPDATE songs SET trashed=1 WHERE song_id='s2'")
        self.assertNotIn("s2", [row[2] for row in self.filters(4)])

    def test_classic_speed_and_entry_role_writes_do_not_replace_other_preferences(self):
        source = SETTINGS.read_text(encoding="utf-8")
        insert = java_sql(source, "INSERT_SETTING")
        write = java_sql(source, "UPDATE_SETTING")
        scope = ("shared", "rm64.classic")
        speed_key = (*scope, "scroll-speed")
        role_key = (*scope, "entry-role")
        old = b"2,1003,0,1,0,1,1,4,-20"
        self.db.execute("INSERT INTO profiles(profile_id,profile_uuid) VALUES('shared','p')")
        self.db.execute("INSERT INTO settings(profile_id,scope,key,value,value_type) VALUES('shared','game','snapshot',?,'utf8')", (old,))

        self.db.execute(insert, (*speed_key, b"4"))
        self.db.execute(write, (b"2", *speed_key, b"2"))
        self.db.execute(insert, (*speed_key, b"4"))
        self.db.execute(write, (b"2", *speed_key, b"2"))
        self.db.execute(insert, (*role_key, b"1002"))
        self.db.execute(write, (b"1017", *role_key, b"1017"))
        self.db.execute(write, (b"1017", *role_key, b"1017"))
        self.assertEqual(self.db.execute(
            "SELECT key,value,revision FROM settings WHERE scope='rm64.classic' ORDER BY key"
        ).fetchall(), [("entry-role", b"1017", 1), ("scroll-speed", b"2", 1)])
        self.assertEqual(self.db.execute("SELECT value,revision FROM settings WHERE scope='game'").fetchone(), (old, 0))


if __name__ == "__main__":
    unittest.main()
