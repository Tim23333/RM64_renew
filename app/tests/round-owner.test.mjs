import assert from 'node:assert/strict';
import { test } from 'node:test';
import { RoundOwner } from '../assets/scripts/round-owner.ts';

function round(id = 17, generation = 2) {
    return { packet: { roundId: id, state: 'result', core: { generation } },
        closes: 0, dispose() { this.closes++; } };
}

test('Classic / PaPa / Online switch only after the previous owner releases', () => {
    const owner = new RoundOwner(), classic = round(), online = round(18);
    let closes = 0;
    const papa = { shutdown() { closes++; } };
    owner.classic(classic);
    assert.throws(() => owner.openPapa(papa), /already owned/);
    assert.equal(owner.route, classic);
    owner.release();
    owner.openPapa(papa);
    assert.equal(owner.route, undefined);
    assert.equal(owner.papa, papa);
    assert.throws(() => owner.onlineClassic(online, { epoch: 4 }), /already owned/);
    owner.release();
    owner.onlineClassic(online, { epoch: 4 });
    assert.equal(owner.online.route, online);
    assert.equal(owner.papa, undefined);
    owner.release(); owner.release();
    assert.deepEqual([classic.closes, closes, online.closes], [1, 1, 1]);
});

test('rank pin accepts ACK replacement but rejects another round, core generation or account', () => {
    const owner = new RoundOwner(), route = round();
    owner.onlineClassic(route, { epoch: 4 });
    assert.equal(owner.pinRank(5), false);
    assert.equal(owner.pinRank(4), true);
    route.packet = { ...route.packet, recordState: 'saved' };
    assert.equal(owner.rankMatches(4), true);
    assert.equal(owner.rankMatches(5), false);
    route.packet = { ...route.packet, roundId: 18 };
    assert.equal(owner.rankMatches(4), false);
    route.packet = { roundId: 17, state: 'result', core: { generation: 3 } };
    assert.equal(owner.rankMatches(4), false);
    route.packet = { roundId: 17, state: 'loading', core: null };
    assert.equal(owner.pinRank(4), false);
});

test('release failure keeps ownership, and reentrant close cannot start another engine', () => {
    const owner = new RoundOwner();
    let fail = true, closes = 0;
    const route = round();
    route.dispose = () => {
        closes++;
        owner.release();
        assert.throws(() => owner.openPapa({ shutdown() {} }), /already owned/);
        if (fail) throw new Error('native close failed');
    };
    owner.classic(route);
    assert.throws(() => owner.release(), /native close failed/);
    assert.equal(owner.route, route);
    fail = false;
    owner.release();
    assert.equal(owner.current, undefined);
    assert.equal(closes, 2);
});
