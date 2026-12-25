"""Compare the on-device conversion engine with the existing desktop converter."""
from contextlib import closing
import hashlib
import os
from pathlib import Path
import shutil
import sqlite3
import struct
import sys

ROOT = Path(__file__).resolve().parents[4]
sys.path.insert(0, str(ROOT / 'tools/tests'))
sys.path.insert(0, str(ROOT / 'tools'))
from convert_legacy_library import convert, rows_hash, tables
from legacy_library_fixture import create


def changed_setting(folder):
    blob = struct.pack('<4i', 0x31445050, 1, -37, 0x31445050 ^ 1 ^ -37 ^ 0x7e2a51c3)
    with closing(sqlite3.connect(folder / 'RM-library.sqlite')) as db, db:
        db.execute("INSERT INTO settings(profile_id,scope,key,value,value_type) VALUES('shared','native','papa-delay.bin',?,'blob')", (blob,))
        db.execute("INSERT INTO settings(profile_id,scope,key,value,value_type) VALUES('shared','rm64.classic','legacy-scroll-speed',?,'utf8')", (b'2',))


def hashes(folder):
    return {p.relative_to(folder).as_posix(): hashlib.sha256(p.read_bytes()).hexdigest()
            for p in folder.rglob('*') if p.is_file()}


def verify(run, java, classpath, work):
    assets = ROOT / 'bridge/jsb/android/assets'
    cache = work / 'cache'
    cache.mkdir()
    parent = work / 'publication'
    parent.mkdir()

    def host(source, target, mode, label):
        result = run([java, '-cp', classpath, 'com.cocos.game.LegacyDirectoryHost', assets, source, cache, target, mode], label)
        assert not list(cache.iterdir()), 'staged snapshot leaked'
        assert not list(target.parent.glob('.local-v5-import-*')), 'staged library leaked'
        return result.stdout

    host(work, parent / 'not-selected', 'picker', 'directory-pickers')
    for version in (2, 3, 4):
        tree = work / f'old-{version}' / 'BlueCat3'
        source = create(tree if version != 4 else tree / 'RM64/local', version)
        changed_setting(source)
        if version == 3:
            (source / 'res/song/a/cover.png').unlink()
        before = hashes(tree)
        desktop, mobile = parent / f'desktop-{version}', parent / f'mobile-{version}'
        convert(source, desktop)
        reply = host(tree, mobile, 'success', f'directory-v{version}')
        assert 'PASS_DIRECTORY' in reply
        if version == 3:
            assert '1 个可选' in reply
        with closing(sqlite3.connect(mobile / 'RM-library.sqlite')) as actual, \
                closing(sqlite3.connect(desktop / 'RM-library.sqlite')) as expected:
            assert actual.execute('PRAGMA user_version').fetchone() == (5,)
            assert tables(actual) == tables(expected)
            for table in tables(expected):
                assert rows_hash(actual, table) == rows_hash(expected, table), table
        assert (mobile / '.nomedia').read_bytes() == b''
        assert hashes(mobile / 'res') == hashes(desktop / 'res')
        assert hashes(tree) == before, 'source was modified'
        published = hashes(mobile)
        reply = host(tree, mobile, 'failure', f'directory-existing-v{version}')
        assert '已有 v5' in reply and hashes(mobile) == published

    errors = {
        'missing-audio': ('res/song/a/audio.mp3', None, '缺少旧曲库的音轨'),
        'bad-audio': ('res/song/a/audio.mp3', b'wrong-audio', 'SHA-256'),
        'bad-chart': ('res/song/a/chart.imd', b'wrong-length', '长度校验失败'),
        'active-wal': ('RM-library.sqlite-wal', b'live database', '活动日志'),
    }
    for case, (name, content, message) in errors.items():
        source = create(work / case)
        path = source / name
        if content is None:
            path.unlink()
        else:
            path.write_bytes(content)
        before = hashes(source)
        target = parent / case
        reply = host(source, target, 'failure', 'directory-' + case)
        assert message in reply and not target.exists() and hashes(source) == before

    for mode, label in [('db-full', '旧库快照'), ('media-full', '曲库媒体')]:
        source = create(work / mode)
        before = hashes(source)
        target = parent / mode
        reply = host(source, target, mode, mode)
        assert label + '空间不足' in reply and 'MiB' in reply
        assert hashes(source) == before and not target.exists()

    source = create(work / 'unknown-size')
    before = hashes(source)
    assert 'PASS_DIRECTORY' in host(source, parent / 'unknown-size', 'unknown', 'directory-stream')
    assert hashes(source) == before

    racing = create(work / 'changed')
    target = parent / 'changed'
    reply = host(racing, target, 'change', 'directory-changing-source')
    assert '在导入期间发生变化' in reply and not target.exists()

    unrelated = work / 'unrelated'
    unrelated.mkdir()
    target = parent / 'no-database'
    reply = host(unrelated, target, 'failure', 'directory-no-database')
    assert 'RM-library.sqlite' in reply and not target.exists()
    print('PASS_BLUECAT_DIRECTORY_PARITY: v2/v3/v4 rows+media, both pickers, six rejection cases')

    for case in ('owned', 'unexpected', 'symlink'):
        folder = work / ('interrupted-' + case)
        source = create(folder / 'BlueCat3')
        before = hashes(source)
        private = folder / 'cache'
        private.mkdir()
        target = folder / 'RM64/local-v5'
        cmd = [java, '-Djava.io.tmpdir=' + str(folder), '-cp', classpath,
               'com.cocos.game.LegacyDirectoryHost', assets, source, private, target]
        run([*cmd, 'halt'], 'directory-interrupt-' + case)
        stage, = target.parent.glob('.local-v5-import-*')
        assert not target.exists() and hashes(source) == before
        # Even a matching directory name and marker cannot replace the app-private receipt.
        fake = target.parent / '.local-v5-import-00000000-0000-0000-0000-000000000000'
        fake.mkdir()
        (fake / 'pending-00000000-0000-0000-0000-000000000000').touch()
        foreign = hashes(fake)
        if case == 'unexpected':
            (stage / 'library' / 'keep.txt').write_bytes(b'unrelated')
        if case == 'symlink':
            chart = stage / 'library/res/song/a/chart.imd'
            chart.unlink()
            try:
                chart.symlink_to(source / 'res/song/a/chart.imd')
            except OSError as error:
                if os.name != 'nt':
                    raise
                # A normal Windows account may create junctions without symlink privileges.
                import _winapi
                destination = folder / 'outside'
                destination.mkdir()
                _winapi.CreateJunction(str(destination), str(chart))
                print('Using a Windows junction instead of a file symlink', error.errno)
        prior = hashes(stage)
        reply = run([*cmd, 'success'], 'directory-recover-' + case)
        assert 'PASS_DIRECTORY' in reply.stdout and target.is_dir()
        assert hashes(fake) == foreign and hashes(source) == before
        if case == 'owned':
            assert not stage.exists() and not list(private.iterdir())
        else:
            assert stage.is_dir() and hashes(stage) == prior
            if case == 'symlink':
                assert chart.is_symlink() or chart.is_junction()
                if not chart.is_symlink():
                    chart.rmdir()
                    assert destination.is_dir()
    print('PASS_BLUECAT_IMPORT_STORAGE: capacity, unknown-length input, interrupted recovery and unknown contents')
