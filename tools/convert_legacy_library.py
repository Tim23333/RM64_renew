#!/usr/bin/env python3
"""Explicit, offline, non-merging public v2/v3/v4 library conversion."""
import argparse
from collections import Counter
from contextlib import closing
import ctypes
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import sqlite3
import struct
import sys
import tempfile

DATABASE = 'RM-library.sqlite'
APP_ID = 1380791860
DEFAULT_SCHEMA = Path(__file__).resolve().parents[1] / 'bridge/jsb/android/assets/library-v5.sql'
HISTORICAL = {
    'legacy_sources', 'migration_items', 'projection_jobs', 'playlist_quick_slots',
    'playlist_engine_bindings', 'playlist_legacy_members', 'migration_receipts',
    'migration_log', 'cache_state', 'run_intents', 'result_outbox',
    'song_display_titles', 'online_installation', 'online_session', 'android_metadata',
}
DERIVED = {'run_identity_hash': 'run_id', 'song_identity_hash': 'song_id', 'chart_identity_hash': 'chart_id'}


class ConversionError(Exception):
    pass


def require(condition, message):
    if not condition:
        raise ConversionError(message)


def sha_file(path):
    with open(path, 'rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def quote(name):
    return '"' + name.replace('"', '""') + '"'


def tables(db):
    return [r[0] for r in db.execute("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY rowid")]


def columns(db, table):
    return [r[1] for r in db.execute('PRAGMA table_info(' + quote(table) + ')')]


def rows_hash(db, table, cols=None):
    """Order-independent typed row hash; includes raw BLOB bytes without reporting them."""
    cols = columns(db, table) if cols is None else cols
    hashes = []
    for row in db.execute('SELECT ' + ','.join(map(quote, cols)) + ' FROM ' + quote(table)):
        encoded = [('blob', value.hex()) if isinstance(value, bytes)
                   else (type(value).__name__, value) for value in row]
        hashes.append(hashlib.sha256(json.dumps(encoded, ensure_ascii=True, separators=(',', ':')).encode()).digest())
    digest = hashlib.sha256()
    for row_hash in sorted(hashes):
        digest.update(row_hash)
    return digest.hexdigest()


def integrity(db):
    require(db.execute('PRAGMA integrity_check').fetchall() == [('ok',)], 'SQLite integrity_check failed')
    require(not db.execute('PRAGMA foreign_key_check').fetchall(), 'SQLite foreign_key_check failed')


def no_links(path):
    for part in (path, *path.parents):
        require(not part.is_symlink() and not part.is_junction(), 'Symlink/junction is not allowed: ' + str(part))


def offline(database):
    for suffix in ('-wal', '-journal'):
        sidecar = Path(str(database) + suffix)
        require(not sidecar.exists() or sidecar.stat().st_size == 0,
                'Source has a live WAL/journal; provide a closed, consistent copy')


def decode_setting(row):
    require(row['value_type'] == 'utf8' and isinstance(row['value'], bytes), 'Expected UTF-8 setting BLOB')
    try:
        return row['value'].decode('utf-8', errors='strict')
    except UnicodeError as error:
        raise ConversionError('Invalid UTF-8 setting BLOB') from error


def numeric(value, low, high, label):
    require(bool(re.fullmatch(r'-?[0-9]+', value)), 'Invalid ' + label)
    number = int(value)
    require(low <= number <= high, 'Invalid ' + label)
    return number


def role(value):
    result = numeric(value, 0, 1017, 'entry-role')
    require(result == 0 or result >= 1001, 'Invalid entry-role')
    return result


def convert_settings(db):
    changes = Counter()
    db.row_factory = sqlite3.Row
    try:
        for (profile,) in db.execute('SELECT profile_id FROM profiles').fetchall():
            saved = {(r['scope'], r['key']): dict(r) for r in db.execute(
                'SELECT * FROM settings WHERE profile_id=?', (profile,))}

            def get(scope, key):
                return saved.get((scope, key))

            def put(scope, key, value, source):
                record = dict(source)
                record.update(scope=scope, key=key, value=str(value).encode('utf-8'), value_type='utf8')
                names = list(record)
                db.execute('INSERT OR REPLACE INTO settings(' + ','.join(map(quote, names)) + ') VALUES('
                           + ','.join('?' for _ in names) + ')', [record[n] for n in names])
                saved[(scope, key)] = record
                changes[scope + '/' + key] += 1

            speed = get('rm64.classic', 'scroll-speed')
            old_speed = get('rm64.classic', 'legacy-scroll-speed')
            if speed is None and old_speed is not None:
                speed = old_speed
                put('rm64.classic', 'scroll-speed', decode_setting(old_speed), old_speed)
            if old_speed is not None:
                db.execute("DELETE FROM settings WHERE profile_id=? AND scope='rm64.classic' AND key='legacy-scroll-speed'", (profile,))
                changes['removed_legacy_scroll_speed'] += 1
            papa_offset = get('rm64.papa', 'judge-offset-ms')
            old_papa_offset = get('native', 'papa-delay.bin')
            if old_papa_offset is not None:
                if papa_offset is None:
                    blob = old_papa_offset['value']
                    require(old_papa_offset['value_type'] == 'blob' and isinstance(blob, bytes) and len(blob) == 16,
                            'Invalid legacy PaPa judge offset')
                    magic, version, milliseconds, check = struct.unpack('<4i', blob)
                    require(magic == 0x31445050 and version == 1 and check == (magic ^ version ^ milliseconds ^ 0x7E2A51C3),
                            'Invalid legacy PaPa judge offset')
                    numeric(str(milliseconds), -3600000, 3600000, 'PaPa judge-offset-ms')
                    put('rm64.papa', 'judge-offset-ms', milliseconds, old_papa_offset)
                    papa_offset = get('rm64.papa', 'judge-offset-ms')
                db.execute("DELETE FROM settings WHERE profile_id=? AND scope='native' AND key='papa-delay.bin'", (profile,))
                changes['removed_legacy_papa_offset'] += 1
            if papa_offset is not None:
                numeric(decode_setting(papa_offset), -3600000, 3600000, 'PaPa judge-offset-ms')
            classic = get('rm64.classic', 'entry-role')
            papa = get('rm64.papa', 'entry-role')
            offset = get('rm64.classic', 'judge-offset-ms')
            snapshot = get('game', 'snapshot')
            if snapshot is not None and (classic is None or speed is None or offset is None):
                fields = decode_setting(snapshot).split(',')
                require((len(fields) == 8 and fields[0] == '1') or (len(fields) == 9 and fields[0] == '2'),
                        'Invalid legacy snapshot version/field count')
                if classic is None:
                    selected = role(fields[1])
                    put('rm64.classic', 'entry-role', selected if fields[6] == '1' else 0, snapshot)
                    if papa is None:
                        put('rm64.papa', 'entry-role', selected, snapshot)
                if speed is None:
                    put('rm64.classic', 'scroll-speed', numeric(fields[7], 1, 4, 'scroll-speed'), snapshot)
                if offset is None:
                    put('rm64.classic', 'judge-offset-ms', numeric(fields[8], -200, 200, 'judge-offset-ms') if len(fields) == 9 else 0, snapshot)
            if classic is not None:
                role(decode_setting(classic))
                # Explicit selection is authoritative for both modes, preserving its bytes/provenance.
                target = dict(classic, scope='rm64.papa')
                names = list(target)
                db.execute('INSERT OR REPLACE INTO settings(' + ','.join(map(quote, names)) + ') VALUES('
                           + ','.join('?' for _ in names) + ')', [target[n] for n in names])
                saved[('rm64.papa', 'entry-role')] = target
                changes['explicit_classic_role_synchronized'] += 1
            for scope in ('rm64.classic', 'rm64.papa'):
                current = get(scope, 'entry-role')
                if current is not None:
                    role(decode_setting(current))
            current = get('rm64.classic', 'scroll-speed')
            if current is not None:
                require(decode_setting(current) in ('1', '2', '3', '4'), 'Invalid scroll-speed')
            current = get('rm64.classic', 'judge-offset-ms')
            if current is not None:
                numeric(decode_setting(current), -200, 200, 'judge-offset-ms')
            for scope, key in (('game', 'snapshot'), ('native', 'custom-speed.bin'), ('native', 'touch-mode.bin')):
                if get(scope, key) is not None:
                    db.execute("DELETE FROM settings WHERE profile_id=? AND scope=? AND key=?", (profile, scope, key))
                    changes['archived/' + scope + '/' + key] += 1
    finally:
        db.row_factory = None
    return dict(changes)


def map_legacy(source, target, source_tables):
    result = Counter()
    if 'song_display_titles' in source_tables:
        for sid, title, artist, digest in source.execute('SELECT song_id,title,artist,audio_digest FROM song_display_titles'):
            match = target.execute('SELECT audio_digest FROM songs WHERE song_id=?', (sid,)).fetchone()
            if match is None or match[0] != digest:
                result['display_overlay_digest_mismatch'] += 1
                continue
            for key, value in (('rm64.display.title', title), ('artist', artist)):
                # Empty values remain empty; they are still the overlay's actual value.
                changed = target.execute('INSERT OR IGNORE INTO song_attributes VALUES(?,?,?)', (sid, key, value)).rowcount
                result['display_attributes_added' if changed else 'display_attributes_existing'] += 1
    if 'playlist_legacy_members' in source_tables:
        for pid, position, storage in source.execute('SELECT playlist_id,position,value FROM playlist_legacy_members ORDER BY playlist_id,position'):
            found = target.execute('SELECT song_id FROM songs WHERE storage_key=?', (storage,)).fetchone()
            if found is None:
                result['playlist_unmapped'] += 1
                continue
            changed = target.execute('INSERT OR IGNORE INTO playlist_members VALUES(?,?,?)', (pid, found[0], position)).rowcount
            result['playlist_members_added' if changed else 'playlist_members_existing'] += 1
    return dict(result)


def media_inventory(db):
    inventory = {}

    def add(path, digest='', length=None):
        if not path:
            return
        require(isinstance(path, str) and '\\' not in path and '\x00' not in path, 'Invalid media path')
        parts = PurePosixPath(path).parts
        require(len(parts) >= 2 and parts[0] == 'res' and '/'.join(parts) == path
                and all(p not in ('.', '..') and not any(c in p for c in ':*?"<>|')
                        and not p.endswith((' ', '.'))
                        and not re.fullmatch(r'(?i:CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])', p.split('.')[0])
                        for p in parts), 'Media path must stay under res/: ' + path)
        item = inventory.setdefault(path, {'digests': set(), 'lengths': set()})
        if digest:
            require(bool(re.fullmatch('[0-9a-fA-F]{64}', digest)), 'Invalid declared SHA-256 for ' + path)
            item['digests'].add(digest.lower())
        if length is not None:
            require(isinstance(length, int) and length >= 0, 'Invalid declared byte length for ' + path)
            item['lengths'].add(length)

    for audio, digest, background, title in db.execute('SELECT audio,audio_digest,background,title_image FROM songs'):
        add(audio, digest)
        add(background)
        add(title)
    for table in ('charts', 'chart_revisions'):
        for path, digest in db.execute('SELECT file,digest FROM ' + table):
            add(path, digest)
    for path, digest, size in db.execute('SELECT relative_path,digest,byte_length FROM media_refs'):
        add(path, digest, size)
    for path, item in inventory.items():
        require(len(item['digests']) <= 1 and len(item['lengths']) <= 1, 'Conflicting media declarations: ' + path)
    return inventory


def copy_media(db, source, stage, complete):
    result = []
    seen = set()
    for relative, expected in sorted(media_inventory(db).items()):
        # Windows path aliases must not silently merge two distinct references.
        folded = relative.casefold()
        require(folded not in seen, 'Case-colliding media paths: ' + relative)
        seen.add(folded)
        src = source / relative
        no_links(src)
        if not src.exists():
            require(not complete, 'Missing media: ' + relative)
            result.append({'path': relative, 'status': 'missing'})
            continue
        require(src.is_file(), 'Media is not a regular file: ' + relative)
        before = src.stat()
        dst = stage / relative
        dst.parent.mkdir(parents=True, exist_ok=True)
        digest = hashlib.sha256()
        size = 0
        with src.open('rb') as inp, dst.open('xb') as out:
            while block := inp.read(1024 * 1024):
                out.write(block)
                digest.update(block)
                size += len(block)
            out.flush()
            os.fsync(out.fileno())
        after = src.stat()
        require((before.st_size, before.st_mtime_ns, before.st_ino) == (after.st_size, after.st_mtime_ns, after.st_ino),
                'Source media changed while copying: ' + relative)
        sha = digest.hexdigest()
        require(not expected['digests'] or sha in expected['digests'], 'Media digest mismatch: ' + relative)
        require(not expected['lengths'] or size in expected['lengths'], 'Media size mismatch: ' + relative)
        require(sha_file(dst) == sha, 'Copied media verification failed: ' + relative)
        result.append({'path': relative, 'status': 'copied', 'bytes': size, 'sha256': sha})
    return result


def publish(stage, target):
    """Atomic no-replace rename, including a destination created after preflight."""
    if os.name == 'nt':
        os.rename(stage, target)  # Windows refuses even an existing empty destination.
    elif sys.platform.startswith('linux'):
        libc = ctypes.CDLL(None, use_errno=True)
        rename = libc.renameat2
        rename.argtypes = [ctypes.c_int, ctypes.c_char_p, ctypes.c_int, ctypes.c_char_p, ctypes.c_uint]
        rename.restype = ctypes.c_int
        if rename(-100, os.fsencode(stage), -100, os.fsencode(target), 1):
            code = ctypes.get_errno()
            raise OSError(code, os.strerror(code))
    else:
        raise ConversionError('Atomic no-replace publication is supported on Windows/Linux only')


def convert(source, target, schema=DEFAULT_SCHEMA, require_complete_media=False):
    source, target, schema = Path(source).absolute(), Path(target).absolute(), Path(schema).absolute()
    no_links(source)
    no_links(target)
    require(source.is_dir(), 'Source directory does not exist')
    source = source.resolve()
    require(not target.exists(), 'Target must not exist')
    require(target.parent.is_dir(), 'Target parent directory must exist')
    target = target.parent.resolve() / target.name
    require(not target.is_relative_to(source) and not source.is_relative_to(target), 'Source and target must be separate trees')
    database = source / DATABASE
    no_links(database)
    require(database.is_file(), 'Source RM-library.sqlite is missing')
    offline(database)
    source_sha = sha_file(database)
    sql = schema.read_bytes()
    receipt = {'format': 'rm64-external-conversion-v1', 'sourceDatabaseSha256': source_sha,
               'canonicalSqlSha256': hashlib.sha256(sql).hexdigest()}
    stage = Path(tempfile.mkdtemp(prefix='.' + target.name + '.converting-', dir=target.parent))
    try:
        with closing(sqlite3.connect(database.as_uri() + '?mode=ro&immutable=1', uri=True)) as old, \
                closing(sqlite3.connect(stage / DATABASE)) as new:
            old.execute('PRAGMA query_only=ON')
            version = old.execute('PRAGMA user_version').fetchone()[0]
            require(version in (2, 3, 4), 'Source user_version must be 2, 3 or 4')
            require(old.execute('PRAGMA application_id').fetchone()[0] in (0, APP_ID), 'Unexpected source application_id')
            integrity(old)
            require(not old.execute("SELECT 1 FROM sqlite_master WHERE type IN ('view','trigger')").fetchone(), 'Unknown source view/trigger')
            new.executescript(sql.decode('utf-8-sig'))
            require(new.execute('PRAGMA user_version').fetchone()[0] == 5
                    and new.execute('PRAGMA application_id').fetchone()[0] == APP_ID, 'Not canonical v5 SQL')
            new.execute('PRAGMA foreign_keys=ON')
            old_tables, new_tables = tables(old), tables(new)
            require(not set(new_tables) & HISTORICAL, 'Canonical schema contains historical tables')
            require(not set(old_tables) - set(new_tables) - HISTORICAL, 'Unknown source tables')
            require(set(new_tables) <= set(old_tables), 'Source is missing current tables')
            metadata = old.execute('SELECT schema_version,origin_platform,storage_state,library_id FROM metadata').fetchall()
            require(len(metadata) == 1 and metadata[0][:3] == (2, 'android', 'READY'), 'Source metadata must be Android v2 READY')
            receipt.update(sourceVersion=version, libraryId=metadata[0][3])
            receipt['sourceRows'] = {t: old.execute('SELECT count(*) FROM ' + quote(t)).fetchone()[0] for t in old_tables}
            receipt['excludedTables'] = {t: receipt['sourceRows'][t] for t in old_tables if t not in new_tables}
            receipt['unmappedClassifications'] = {t: receipt['sourceRows'][t] for t in
                ('playlist_quick_slots', 'playlist_engine_bindings') if t in old_tables}
            receipt['oldQueue'] = {}
            for t in ('run_intents', 'result_outbox', 'projection_jobs'):
                if t in old_tables:
                    receipt['oldQueue'][t] = {'rows': receipt['sourceRows'][t]}
                    if 'state' in columns(old, t):
                        receipt['oldQueue'][t]['states'] = {str(k): n for k, n in old.execute('SELECT state,count(*) FROM ' + t + ' GROUP BY state')}
            proofs = {}
            for table in new_tables:
                src_cols, dst_cols = columns(old, table), columns(new, table)
                require(set(src_cols) <= set(dst_cols), 'Unknown source columns in ' + table)
                extras = set(dst_cols) - set(src_cols)
                permitted = {'updated_at'} if table == 'settings' else set(DERIVED) if table == 'runs' else set()
                require(extras <= permitted, 'Unsupported new columns in ' + table)
                select = 'SELECT ' + ','.join(map(quote, src_cols)) + ' FROM ' + quote(table)
                for original in old.execute(select):
                    row = dict(zip(src_cols, original))
                    if table == 'metadata':
                        row['schema_version'] = 5
                    for name in extras:
                        row[name] = hashlib.sha256(row[DERIVED[name]].encode('utf-8')).hexdigest() if table == 'runs' else 0
                    names = list(row)
                    new.execute('INSERT INTO ' + quote(table) + '(' + ','.join(map(quote, names)) + ') VALUES('
                                + ','.join('?' for _ in names) + ')', [row[n] for n in names])
                comparable = [c for c in src_cols if not (table == 'metadata' and c == 'schema_version')]
                before, after = rows_hash(old, table, comparable), rows_hash(new, table, comparable)
                require(before == after, 'Preservation mismatch: ' + table)
                proofs[table] = {'phase': 'beforeExplicitMappings', 'columns': comparable, 'sha256': before}
            receipt['preservation'] = proofs
            receipt['settingsChanges'] = convert_settings(new)
            receipt['legacyMapping'] = map_legacy(old, new, old_tables)
            receipt['orphans'] = {
                'runsWithoutSong': new.execute('SELECT count(*) FROM runs r LEFT JOIN songs s ON r.song_id=s.song_id WHERE s.song_id IS NULL').fetchone()[0],
                'runsWithoutChart': new.execute('SELECT count(*) FROM runs r LEFT JOIN charts c ON r.chart_id=c.chart_id WHERE c.chart_id IS NULL').fetchone()[0],
                'runsWithoutRevision': new.execute('SELECT count(*) FROM runs r LEFT JOIN chart_revisions c ON r.chart_id=c.chart_id AND r.chart_revision=c.digest WHERE c.chart_id IS NULL').fetchone()[0],
                'aliasesWithoutRun': new.execute('SELECT count(*) FROM identity_aliases a LEFT JOIN runs r ON a.run_id=r.run_id WHERE r.run_id IS NULL').fetchone()[0],
                'hashOnlyTombstones': new.execute('SELECT count(*) FROM deletions WHERE entity_id IS NULL').fetchone()[0],
            }
            receipt['derivedRunHashes'] = {}
            for name, origin in DERIVED.items():
                if name in columns(new, 'runs'):
                    checked = 0
                    for value, identity in new.execute('SELECT ' + name + ',' + origin + ' FROM runs'):
                        require(value == hashlib.sha256(identity.encode('utf-8')).hexdigest(), 'Derived identity mismatch')
                        checked += 1
                    receipt['derivedRunHashes'][name] = checked
            integrity(new)
            new.commit()
            receipt['targetRows'] = {t: new.execute('SELECT count(*) FROM ' + quote(t)).fetchone()[0] for t in new_tables}
            receipt['targetTableSha256'] = {t: rows_hash(new, t) for t in new_tables}
            receipt['media'] = copy_media(new, source, stage, require_complete_media)
            receipt['mediaSummary'] = dict(Counter(x['status'] for x in receipt['media']))
        receipt['targetDatabaseSha256'] = sha_file(stage / DATABASE)
        offline(database)
        require(sha_file(database) == source_sha, 'Source database changed during conversion')
        report = stage / 'conversion-receipt.json'
        with report.open('x', encoding='utf-8', newline='\n') as out:
            json.dump(receipt, out, ensure_ascii=False, indent=2)
            out.write('\n')
            out.flush()
            os.fsync(out.fileno())
        with (stage / DATABASE).open('r+b') as dbfile:
            os.fsync(dbfile.fileno())
        publish(stage, target)
        return receipt
    finally:
        # Only the mkdtemp-owned staging tree is disposable. Never remove target/source.
        if stage.exists():
            shutil.rmtree(stage)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--source', required=True, type=Path)
    parser.add_argument('--target', required=True, type=Path)
    parser.add_argument('--require-complete-media', action='store_true')
    args = parser.parse_args(argv)
    try:
        receipt = convert(args.source, args.target, require_complete_media=args.require_complete_media)
    except (ConversionError, OSError, sqlite3.Error, UnicodeError) as error:
        print('Conversion failed: ' + str(error), file=sys.stderr)
        return 1
    print(json.dumps({'status': 'PASS', 'target': str(args.target), 'rows': receipt['targetRows'],
                      'media': receipt['mediaSummary'], 'sha256': receipt['targetDatabaseSha256']}, ensure_ascii=False))
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
