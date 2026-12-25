# External public-library v2/v3/v4 → v5 converter

This is the desktop entry point for converting an offline legacy Android SQLite
library. The resulting directory is ready for the current runtime schema.
RM64 also offers a user-initiated BlueCat3 folder picker in Configuration Center.

## Conversion specification

The only input is an explicit directory containing `RM-library.sqlite` and its
referenced `res/` files. Accept SQLite user versions 2/3/4, Android metadata v2,
and READY storage. The source is opened read-only and immutable. Nonempty WAL or
rollback journals are rejected: close/checkpoint the application before making a
consistent offline copy. Never checkpoint the source with this tool.

Execute the canonical `bridge/jsb/android/assets/library-v5.sql` verbatim in a
new sibling staging directory. The target must not exist, and is published by a
no-replace directory rename only after validation. The tool never overwrites or
merges a target. The canonical SQL SHA-256 is included in the receipt.

Preserve every current column in retained tables, library ID, revisions, wallets,
runs and their original payloads, tombstones (including NULL entity/hash-only
entries) and identity aliases byte-for-byte. Orphan history is intentional and
reported without guessing identities. Populate `runs.run_identity_hash`,
`song_identity_hash` and `chart_identity_hash` with SHA-256 of the corresponding
IDs' UTF-8 bytes. Preserve the original deletion and alias rows.

The target table set comes exclusively from canonical SQL. Historical migration,
projection, classification, display-overlay and online/session/queue tables are
not copied. Report their row counts and old queue state counts, never credentials
or queued request bodies. Unknown source tables/columns are rejected so new data
cannot disappear silently. `android_metadata` is a known Android-only table.

Settings retain their original BLOB encoding and provenance. Rename classic
`legacy-scroll-speed` to `scroll-speed`; an existing new key wins. For each profile,
an explicit classic `entry-role` wins and is copied to both modes. Otherwise a
valid `game/snapshot` supplies classic role (flags[6] off → 0), PaPa role (ignores
that flag), speed and judge offset where the corresponding current key is absent.
Existing PaPa role and current judge offset are retained without re-encoding.
Convert the old PaPa binary offset to UTF-8 `rm64.papa/judge-offset-ms`.
Snapshot v1 has 8 comma-separated fields, v2 has 9; field 1 is role, 7 speed,
8 judge offset (v1 offset 0). The source library retains the raw snapshot
and old custom-speed and touch-mode blobs. The output receipt counts those
keys, and the v5 database omits them. RM64 keeps its current custom-speed
preference in the app's settings.

For v3 overlays, only audio-digest-matching rows become attributes
`rm64.display.title` and `artist`. Existing attributes win. Legacy playlist values
map exact `storage_key` to song ID; keep original positions and existing member
positions, count unmapped/duplicate values. Position ties are retained rather than
renumbering user data. Other legacy classifications remain in the old source and
are counted, without fabricated categories.

Only referenced media is copied, never the entire old directory or credential
files. Relative paths must remain under `res/`, with no traversal, symlinks or
junctions. Existing files are streamed, SHA-256/declared size verified and copied
without rewriting. Missing files are reported and remain absent: optional artwork
still resolves as absent; missing audio/chart still fails the runtime preparation
path. This converter preserves a damaged library without pretending it is
playable. `--require-complete-media` rejects any missing reference before publish.
Digest/size mismatches always reject publication. Source DB SHA is checked again
before publishing. Per-table content hashes verify preserved columns, including
raw BLOBs and hash-only tombstones. SQLite integrity and FK checks must pass.

## Host use

Requires Python 3.12+ (standard library only). Atomic no-replace publication is
implemented for Windows and Linux; Linux requires libc `renameat2` support.

```powershell
python -B tools/convert_legacy_library.py --source E:/offline/library-v2 `
  --target E:/offline/converted/local-v5 --require-complete-media
python -B -m unittest discover -s tools/tests -v
```

Tests use the synthetic pinned v2/v3/v4 schemas in `tests/fixtures/p466-schema.json`
and the repository's v5 SQL.
Output contains `RM-library.sqlite`, referenced `res/` and
`conversion-receipt.json` with source/output/schema SHA, counts, preservation
proofs, media inventory and unmapped/orphan/old queue counts. Receipts contain
identifiers and media paths; keep them local with the library. Failure returns
nonzero, a concise error, and leaves source and destination unchanged.

## Device procedure (instructions only; not performed by this task)

1. Stop the old application; obtain a consistent read-only copy of its public
   library directory, including DB and `res/`. Do not move/delete the old tree.
   Keep KPad and Note samples separate. Confirm DB SHA against the sampled source.
2. Run conversion on the host with an absent target. Review receipt, orphan and
   missing media counts; use `--require-complete-media` for a fully populated copy.
3. The integration owner deploys the complete converted directory to the absent
   public `/storage/emulated/0/RM64/local-v5` path using its authorized device procedure.
   Never overwrite an existing v5 library. Keep the old v2/v3/v4 tree unchanged.
4. Runtime uses only `RM64/local-v5/RM-library.sqlite` (application ID
   1380791860, user/schema version 5). Device acceptance, cold-read and playback
   are separate from these host conversion tests. If publication or acceptance
   fails, retain both originals and receipt; do not write conversion into old DB.
