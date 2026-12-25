import assert from 'node:assert/strict';
import { test } from 'node:test';
import { libraryPort, platformPort } from '../assets/scripts/pages/platform-port.ts';
import { papaPort } from '../assets/scripts/pages/papa-port.ts';

test('launch services preserve Android owners, JNI signatures and arguments', () => {
    const calls = [];
    const filters = { filters: [{ id: 'recent', title: '最近', songIds: ['a'] }] };
    const port = platformPort((...args) => {
        calls.push(args);
        return { targetFps: 120, abiVersion: 3, catalogFilters: JSON.stringify(filters) }[args[1]];
    });
    assert.equal(port.targetFps(), 120);
    assert.equal(port.abiVersion(), 3);
    assert.deepEqual(port.catalogFilters(6), filters);
    const share = port.shareResult;
    share('成绩');
    port.cue(2);
    assert.deepEqual(calls, [
        ['com/cocos/game/Rm64DisplayRate', 'targetFps', '()I'],
        ['com/cocos/game/Rm64ClassicProbe', 'abiVersion', '()I'],
        ['com/cocos/game/Rm64ClassicRound', 'catalogFilters', '(I)Ljava/lang/String;', 6],
        ['com/cocos/game/Rm64ClassicRound', 'shareResult', '(Ljava/lang/String;)V', '成绩'],
        ['com/cocos/game/Rm64MenuAudio', 'cue', '(I)Ljava/lang/String;', 2],
    ]);
    for (const abi of [null, '3', 0, -1, 2.5]) {
        assert.throws(() => platformPort(() => abi).abiVersion(), /经典接口版本无效/);
    }
});

test('web library and failed Android picker cannot trigger an import poll', () => {
    let started = 0;
    const unavailable = libraryPort(undefined, () => started++);
    assert.throws(unavailable.pick, /文件选择器/);
    assert.throws(unavailable.pickDirectory, /文件夹选择器/);
    assert.throws(unavailable.summary, /曲库概要/);
    assert.throws(unavailable.authorizeStorage, /存储授权/);
    const failed = libraryPort(() => { throw new Error('picker failed'); }, () => started++);
    assert.throws(failed.pick, /picker failed/);
    assert.equal(started, 0);
});

test('PaPa catalog and settings decode Android envelopes, preserving the old round as a string', () => {
    const calls = [];
    const round = '9007199254740993';
    const port = papaPort((owner, ...args) => {
        assert.equal(owner, 'com/cocos/game/Rm64Papa');
        calls.push(args);
        return JSON.stringify({ value: args[0] });
    });
    assert.equal(port.catalog(), 'catalog');
    assert.equal(port.detail('chart'), 'detail');
    assert.equal(port.start('chart', false), 'start');
    assert.equal(port.start('chart', true, round), 'startRestart');
    assert.equal(port.adjustOffset(-10), 'adjustPausedOffset');
    port.close();
    assert.deepEqual(calls, [
        ['catalog', '()Ljava/lang/String;'],
        ['detail', '(Ljava/lang/String;)Ljava/lang/String;', 'chart'],
        ['start', '(Ljava/lang/String;Z)Ljava/lang/String;', 'chart', false],
        ['startRestart', '(Ljava/lang/String;ZLjava/lang/String;)Ljava/lang/String;', 'chart', true, round],
        ['adjustPausedOffset', '(I)Ljava/lang/String;', -10],
        ['close', '()V'],
    ]);
    assert.throws(() => papaPort(() => '{"error":"未找到谱面"}').detail('missing'), /未找到谱面/);
    assert.throws(() => papaPort(() => undefined).catalog(), /catalog/);
});

test('PaPa maps UI controls to the C ABI and only accepts notes from the matching frame', () => {
    const frame = { round: '1', stage: 120 };
    let presentation = { ...frame, notes: [{ id: 9 }] };
    const calls = [];
    const port = papaPort((owner, ...args) => {
        assert.equal(owner, 'com/cocos/game/Rm64Papa');
        calls.push(args);
        return JSON.stringify(args[0] === 'presentation' ? presentation : frame);
    });
    for (const gate of [undefined, 'items', 'role']) assert.deepEqual(port.tick(8, gate), frame);
    for (const action of ['pause', 'resume', 'quit', 'forcePause', 'roleIntroArrived']) {
        assert.deepEqual(port.control(action), frame);
    }
    assert.deepEqual(port.restart(), frame);
    assert.deepEqual(port.notes(frame), presentation.notes);
    assert.deepEqual(calls, [
        ...[0, 4, 8].map(gate => ['tickWithPresentation', '(II)Ljava/lang/String;', 8, gate]),
        ...[2, 3, 4, 7, 9].map(action => ['control', '(I)Ljava/lang/String;', action]),
        ['restart', '()Ljava/lang/String;'],
        ['presentation', '()Ljava/lang/String;'],
    ]);
    for (const mismatch of [{ round: '2' }, { stage: 121 }]) {
        presentation = { ...frame, ...mismatch, notes: [] };
        assert.throws(() => port.notes(frame), /快照与当前局不一致/);
    }
});
