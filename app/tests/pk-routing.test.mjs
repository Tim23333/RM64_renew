import assert from 'node:assert/strict';
import { registerHooks } from 'node:module';
import { test } from 'node:test';

const hooks = registerHooks({
    resolve: (specifier, context, next) =>
        next(specifier === './online-port' ? specifier + '.ts' : specifier, context),
});
const { PkRoute } = await import('../assets/scripts/pages/pk-route.ts');
hooks.deregister();

const auth = epoch => ({ enabled: true, auth: { phase: 'authenticated', epoch },
    authenticatedCaps: { pk: true } });
const room = { id: 6, matching: true, roles: false, items: false, superTime: false };
const closedRoom = { ...room, id: 7, matching: false };
const match = { id: 'fixture-match', state: 'awaiting_ready', players: [{ you: true }, { you: false }] };
const tick = async () => { await Promise.resolve(); await Promise.resolve(); };

function harness(start, deferRooms = false) {
    const calls = [], pending = [];
    let state = auth(1);
    const request = (name, ticket) => {
        calls.push(name);
        return new Promise(resolve => pending.push(data => resolve({ ...ticket, ...data })));
    };
    const route = new PkRoute({
        state: () => state, cancel: id => calls.push(['cancel', id]),
        pkRooms: ticket => deferRooms ? request('rooms', ticket) : Promise.resolve({ ...ticket, rooms: [room, closedRoom] }),
        pkEnter: ticket => request(`enter:${ticket.roomId}`, ticket),
        pkPoll: ticket => request('poll', ticket),
        pkActive: ticket => request('recover', ticket),
        pkCancel: ticket => request('cancel', ticket),
        pkMatch: ticket => request('match', ticket),
    }, () => {}, start);
    return { calls, pending, route, switchAccount: epoch => route.applyState(state = auth(epoch)) };
}

test('room wallet presentation follows its accepted account and reply', async () => {
    const { pending, route, switchAccount } = harness(() => {}, true);
    route.showRooms();
    const oldReply = pending.shift();
    switchAccount(2);
    assert.equal(route.profile, undefined);
    const profile = { name: '本机玩家', pkPoints: 17, coin: 210 };
    pending.shift()({ rooms: [room], profile });
    await tick();
    oldReply({ rooms: [room], profile: { name: '旧请求', pkPoints: 33 } });
    await tick();
    assert.deepEqual(route.profile, profile);
    route.dispose();
    assert.equal(route.profile, undefined);
});

test('PK enters a published open room immediately and launches the matched arena once', async ({ mock }) => {
    mock.timers.enable({ apis: ['setTimeout'] });
    const started = [];
    const { calls, pending, route } = harness(value => started.push(value));
    route.open(); await tick();
    assert.equal(route.canEnter({ ...room, id: 1, items: true }), false);
    assert.equal(route.canEnter({ ...room, id: 1, items: true, roles: true, superTime: true }), true);
    route.enter(closedRoom.id);
    route.enter(1);
    assert.equal(route.page, 'rooms');
    assert.deepEqual(calls, []);
    route.enter(room.id);
    assert.equal(route.page, 'waiting');
    assert.equal(route.admissionRoom, room);
    route.enter(room.id);
    assert.deepEqual(calls, ['enter:6']);
    pending.shift()({ state: 'queued', owned: true });
    await tick();
    mock.timers.tick(1000);
    assert.deepEqual(calls, ['enter:6', 'poll']);
    pending.shift()({ state: 'matched', owned: true, launchable: true, match });
    await tick();
    mock.timers.tick(2999);
    assert.equal(started.length, 0);
    mock.timers.tick(1);
    assert.deepEqual(started, [match]);
    route.dispose();
});

test('system Back during a pending queue poll cancels once before a matched handoff', async ({ mock }) => {
    mock.timers.enable({ apis: ['setTimeout'] });
    const started = [];
    const { calls, pending, route } = harness(value => started.push(value));
    route.open(); await tick();
    route.enter(room.id);
    pending.shift()({ state: 'queued', owned: true, roomId: 6 });
    await tick();
    mock.timers.tick(1000);
    route.back(); route.back();
    assert.deepEqual(calls, ['enter:6', 'poll']);
    pending.shift()({ state: 'matched', owned: true, launchable: true, match, roomId: 6 });
    await tick();
    assert.deepEqual(calls, ['enter:6', 'poll', 'cancel']);
    route.back();
    mock.timers.tick(3000);
    assert.deepEqual(started, []);
    pending.shift()({ state: 'released', owned: true });
    await tick();
    assert.equal(route.page, 'rooms');
    assert.deepEqual(calls, ['enter:6', 'poll', 'cancel']);
    route.dispose();
});

test('leaving or changing accounts invalidates launch, queue and settlement replies', async ({ mock }) => {
    mock.timers.enable({ apis: ['setTimeout'] });
    const started = [];
    const { calls, pending, route, switchAccount } = harness(value => started.push(value));
    route.open(); await tick();
    route.enter(room.id);
    pending.shift()({ state: 'matched', launchable: true, match, owned: true });
    await tick();
    route.back();
    assert.equal(calls.at(-1), 'cancel');
    switchAccount(2);
    pending.shift()({ state: 'released', owned: true });
    await tick();
    mock.timers.tick(3000);
    assert.equal(started.length, 0);
    assert.equal(route.page, 'rooms');

    route.finished(match);
    assert.equal(route.hasSettlement, false);
    const late = pending.shift();
    route.back();
    late({ match: { ...match, state: 'completed', players: [{ you: true, submitted: true }] } });
    await tick();
    assert.equal(route.page, 'rooms');
    route.dispose();
});

test('an unlaunchable match and a failed handoff report a reason to the waiting page', async ({ mock }) => {
    mock.timers.enable({ apis: ['setTimeout'] });
    const { pending, route } = harness(() => { throw new Error('匹配结果缺少可游玩的谱面'); });
    route.open(); await tick();
    route.enter(room.id);
    pending.shift()({ state: 'matched', match, launchable: false, owned: true });
    await tick();
    assert.equal(route.error, '本局当前无法进入，请返回房间');
    route.showRooms(); await tick();
    route.enter(room.id);
    pending.shift()({ state: 'matched', match, launchable: true, owned: true });
    await tick();
    mock.timers.tick(3000);
    assert.equal(route.error, '匹配结果缺少可游玩的谱面');
    route.dispose();
});

test('an interrupted owned admission resumes from the explicit room action', async ({ mock }) => {
    mock.timers.enable({ apis: ['setTimeout'] });
    const { calls, pending, route } = harness(() => {});
    route.open(); await tick();
    assert.deepEqual(calls, []);
    route.readActive();
    assert.deepEqual(calls, ['recover']);
    pending.shift()({ state: 'queued', owned: true });
    await tick();
    assert.equal(route.page, 'waiting');
    mock.timers.tick(1000);
    assert.deepEqual(calls, ['recover', 'poll']);
    route.dispose();
});
