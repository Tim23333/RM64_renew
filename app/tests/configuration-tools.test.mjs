import assert from 'node:assert/strict';
import { setImmediate } from 'node:timers/promises';
import test from 'node:test';
import { ConfigurationTools, NativeConfigurationToolPort, CONFIGURATION_REPLY, CONFIGURATION_CHANGED }
    from '../assets/scripts/pages/configuration-tools.ts';

const pause = async t => {
    for (let i = 0; i < 20 && t.busy; i++) await setImmediate();
    assert.equal(t.busy, false);
};
const page = (entries = [], offset = 0, total = entries.length) => ({ entries, offset, total });

test('leaving a detail rejects its late reply and reloads the list at the previous offset', async () => {
    let complete;
    const calls = [];
    const tools = new ConfigurationTools({ request: async (op, req) => {
        calls.push([op, req]);
        if (op === 'song.detail') return await new Promise(resolve => { complete = resolve; });
        return page([], req.offset, 38);
    } }, () => {}, () => {});
    tools.select('songs');
    await pause(tools);
    tools.showSongs(false, 20);
    await pause(tools);
    const listScope = tools.scrollScope();
    tools.openSong('chosen');
    assert.notEqual(tools.scrollScope(), listScope);
    assert.equal(tools.leaveDetail(), true);
    complete({ songId: 'chosen', title: 'stale', charts: [], offset: 0 });
    await pause(tools);
    assert.equal(tools.song, undefined);
    assert.equal(tools.scrollScope(), listScope);
    assert.deepEqual(calls.at(-1), ['song.list', { q: '', trash: false, offset: 20 }]);
});

test('a failed classification transaction keeps the draft; a real saved reply refreshes membership', async () => {
    let rejected = true, catalogChanges = 0;
    const classes = [{ playlistId: 'g', name: 'group', system: false, count: 0, inGame: true }];
    const tools = new ConfigurationTools({ request: async (op, req) => {
        if (op === 'class.list') return { entries: classes };
        if (op === 'class.members') return page([{ songId: 's', title: 'song', member: !rejected }]);
        assert.deepEqual(req, { playlistId: 'g', add: ['s'], remove: [] });
        if (rejected) throw new Error('db write interrupted');
        return {};
    } }, () => {}, () => catalogChanges++);
    tools.select('classes');
    await pause(tools);
    tools.openClass('g');
    await pause(tools);
    const update = { playlistId: 'g', add: ['s'], remove: [] };
    tools.memberEdits.set('s', true);
    await tools.write('class.saveMembers', update, true);
    assert.equal(tools.error, 'db write interrupted');
    assert.equal(tools.memberEdits.get('s'), true);
    assert.equal(catalogChanges, 0);
    rejected = false;
    await tools.write('class.saveMembers', update, true);
    assert.equal(tools.memberEdits.size, 0);
    assert.equal(tools.members.entries[0].member, true);
    assert.equal(catalogChanges, 1);
});

test('scope confirmation can be canceled and restart is requested only after successful writes', async () => {
    const calls = [];
    const tools = new ConfigurationTools({ request: async (action, args) => {
        calls.push([action, args]);
        if (action === 'apply.get') return { preference: 120 };
        if (action === 'apply.save') return { preference: args.rate };
        if (action === 'apply.restart') throw new Error('restart blocked');
    } }, () => {}, () => {});
    tools.select('apply');
    await pause(tools);
    tools.rateDraft = 165;
    const accept = () => tools.applyRate(true, () => undefined);
    tools.ask('restart', 'saved', accept);
    assert.equal(tools.leaveDetail(), true);
    assert.equal(calls.length, 1);
    tools.ask('restart', 'saved', accept);
    tools.confirm();
    await pause(tools);
    assert.deepEqual(calls.slice(1).map(entry => entry[0]), ['apply.save', 'apply.restart']);
    assert.equal(tools.apply.preference, 165);
    assert.equal(tools.error, 'restart blocked');
    tools.applyRate(true, () => 'invalid speed');
    await pause(tools);
    assert.equal(calls.length, 3);
    assert.equal(tools.error, 'invalid speed');
});

test('reflection correlates concurrent requests and ignores disposed or obsolete replies', async () => {
    const handlers = new Map();
    const args = [];
    let notify;
    const bridge = new NativeConfigurationToolPort((...a) => args.push(a), {
        addNativeEventListener: (e, fn) => handlers.set(e, fn),
        removeNativeEventListener: e => handlers.delete(e),
    }, event => { notify = event; });
    const a = bridge.request('profile.get');
    const b = bridge.request('class.list');
    const [id1, id2] = args.map(a => a[3]);
    assert.notEqual(id1, id2);
    const reply = (id, response) => handlers.get(CONFIGURATION_REPLY)(JSON.stringify({ id, ...response }));
    reply(id2, { data: { entries: [] } });
    reply(id1, { error: 'missing library' });
    assert.deepEqual(await b, { entries: [] });
    await assert.rejects(a, /missing library/);
    handlers.get(CONFIGURATION_CHANGED)('songs-updated');
    assert.equal(notify, 'songs-updated');
    const late = bridge.request('system.get');
    bridge.dispose();
    await assert.rejects(late, /已关闭/);
    assert.equal(handlers.size, 0);
});
