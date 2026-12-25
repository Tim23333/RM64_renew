package com.cocos.game;

/** One deletion policy for both modes, using the v5 hashes stored with each run. */
final class Rm64RunHistory {
    static final String NOT_DELETED =
        " AND NOT EXISTS(SELECT 1 FROM deletions d WHERE (d.profile_id IS NULL OR d.profile_id=r.profile_id)" +
        " AND ((d.entity_kind='run' AND (d.entity_id=r.run_id OR d.identity_hash=r.run_identity_hash))" +
        " OR (d.entity_kind='song' AND (d.entity_id=? OR d.identity_hash=?" +
        " OR (a.run_id IS NOT NULL AND (d.entity_id=r.song_id OR d.identity_hash=r.song_identity_hash))))" +
        " OR (d.entity_kind='chart' AND (d.entity_id=? OR d.identity_hash=?" +
        " OR (a.run_id IS NOT NULL AND (d.entity_id=r.chart_id OR d.identity_hash=r.chart_identity_hash))))))";

    private Rm64RunHistory() {}
}
