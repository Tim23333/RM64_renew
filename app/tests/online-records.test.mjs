import assert from 'node:assert/strict';
import { registerHooks } from 'node:module';
import { test } from 'node:test';

const hooks = registerHooks({
    resolve: (specifier, context, next) => next(specifier === './online-port' ? './online-port.ts' : specifier, context),
});
const { NativeOnlinePort } = await import('../assets/scripts/pages/online-port.ts');
const { OnlineRoute } = await import('../assets/scripts/pages/online-route.ts');
hooks.deregister();

const flush = () => new Promise(resolve => setImmediate(resolve));
const auth = (epoch, phase = 'authenticated') => ({
    enabled: true, auth: { phase, epoch, username: 'user-' + epoch },
    authenticatedCaps: { catalog: true, rank: true, history: phase === 'authenticated' },
});
const run = (id, state = 'unknown', revision = 3) => ({
    runId: 'run-' + id, songId: 'song-' + id, revision, state, canRetry: ['pending', 'unknown'].includes(state),
    attempts: 1, errorCode: '', keys: 4, difficulty: 'ez', score: 200, outcome: 'completed', playedAt: '2026-12-02T00:00:00Z',
});
const history = (offset, total, title) => ({
    offset, limit: 25, total, items: Array.from({ length: Math.min(25, total - offset) }, (_, i) =>
        ({ ...run(offset + i), title, resultId: 'result-' + (offset + i) })),
});
const outbox = (items, after = '', hasMore = false) => ({ items, after, hasMore, limit: 25 });

function fixture() {
    const listeners = new Map(), requests = [], cancelled = [];
    let state = auth(1), route;
    const port = new NativeOnlinePort((_owner, method, _signature, op, body) => {
        if (method === 'state') return JSON.stringify(state);
        if (method === 'cancel') cancelled.push(op);
        if (method === 'request') requests.push({ op, ...JSON.parse(body) });
    }, {
        addNativeEventListener: (name, listener) => listeners.set(name, listener),
        removeNativeEventListener: name => listeners.delete(name),
    }, next => route.applyState(next));
    route = new OnlineRoute(port, () => {});
    route.page = 'catalog';
    const push = next => {
        state = next;
        listeners.get('RM64_ONLINE_STATE')(JSON.stringify(next));
    };
    const reply = (ticket, data, overrides = {}) => listeners.get('RM64_ONLINE_REPLY')(
        JSON.stringify({ ...ticket, ok: true, data, ...overrides }));
    return { route, requests, cancelled, push, reply, port };
}

test('history reads server pages and Back restores the catalog selection, filter and scroll', async t => {
    const { route, requests, reply, port } = fixture();
    t.after(() => port.dispose());
    route.query = { ...route.query, q: 'Angel' };
    route.selectedSongId = 'song-X';
    route.listScroll = 315;
    route.showRecords('history');
    assert.equal(requests[0].op, 'history');
    assert.equal(requests[0].limit, 25);
    reply(requests[0], history(0, 26, 'page one'));
    await flush();
    route.historyPage(25);
    assert.equal(requests[1].offset, 25);
    reply(requests[1], history(25, 26, 'page two'));
    await flush();
    assert.equal(route.history.items[0].title, 'page two');
    route.back();
    assert.equal(route.page, 'catalog');
    assert.equal(route.history, undefined);
    assert.equal(route.query.q, 'Angel');
    assert.equal(route.selectedSongId, 'song-X');
    assert.equal(route.listScroll, 315);
});

test('tab changes cancel old page tickets and outbox paging carries the last run cursor', async t => {
    const { route, requests, reply, cancelled, port } = fixture();
    t.after(() => port.dispose());
    route.showRecords('history');
    route.showRecords('outbox');
    assert.ok(cancelled.includes(requests[0].requestId));
    reply(requests[0], history(0, 1, 'late'));
    const first = Array.from({ length: 25 }, (_, i) => run(i));
    reply(requests[1], outbox(first, '', true));
    await flush();
    assert.equal(route.history, undefined);
    route.stepOutbox(true);
    assert.equal(requests[2].after, 'run-24');
    reply(requests[2], outbox([run(25)], 'run-24'));
    await flush();
    assert.equal(route.outboxPageNumber, 2);
    route.stepOutbox(false);
    reply(requests[3], outbox(first, '', true));
    await flush();
    assert.equal(route.outboxPageNumber, 1);
    assert.equal(route.outbox.items[0].runId, 'run-0');
});

test('retry forwards the row revision once and confirmed or deleted rows leave the outbox', async t => {
    const { route, requests, reply, port } = fixture();
    t.after(() => port.dispose());
    route.showRecords('outbox');
    reply(requests[0], outbox([run(1), run(2, 'blocked')]));
    await flush();
    const [unknown, blocked] = route.outbox.items;
    route.retryQueued(blocked);
    route.retryQueued(unknown);
    route.retryQueued(unknown);
    assert.deepEqual(requests.map(request => request.op), ['outbox', 'retryResult']);
    assert.equal(requests[1].runId, unknown.runId);
    assert.equal(requests[1].revision, unknown.revision);
    reply(requests[1], run(1, 'confirmed', 5));
    await flush();
    assert.equal(route.recordsNotice, '服务器已确认该局');
    assert.equal(route.outbox.items.some(row => row.runId === unknown.runId), false);
    assert.equal(requests[2].op, 'outbox');
    reply(requests[2], outbox([run(3)]));
    await flush();
    route.retryQueued(route.outbox.items[0]);
    reply(requests[3], run(3, 'deleted', 5));
    await flush();
    assert.equal(route.recordsNotice, '该局已被服务端删除');
    assert.equal(route.outbox.items.length, 0);
    reply(requests[4], outbox([]));
    await flush();
    assert.equal(route.busy, false);
});

test('switching account discards an in-flight retry, its late acknowledgement and old authority', async t => {
    const { route, requests, reply, push, cancelled, port } = fixture();
    t.after(() => port.dispose());
    route.showRecords('outbox');
    reply(requests[0], outbox([run(1)]));
    await flush();
    route.retryQueued(route.outbox.items[0]);
    push(auth(2));
    assert.ok(cancelled.includes(requests[1].requestId));
    assert.equal(route.page, 'catalog');
    assert.equal(route.outbox, undefined);
    assert.equal(requests[2].op, 'catalog');
    reply(requests[1], run(1, 'confirmed'));
    reply(requests[2], { query: route.query, offset: 0, limit: 100, total: 0, items: [] });
    await flush();
    route.showRecords('outbox');
    assert.equal(requests[3].epoch, 2);
    reply(requests[3], outbox([run(2, 'pending')]));
    await flush();
    assert.deepEqual(route.outbox.items.map(row => row.runId), ['run-2']);
    assert.equal(route.recordsNotice, '');
    push(auth(3, 'guest'));
    assert.equal(route.page, 'signin');
    assert.equal(route.outbox, undefined);
});

test('history failures stay distinct from empty and retry the same page', async t => {
    const { route, requests, reply, port } = fixture();
    t.after(() => port.dispose());
    route.showRecords('history');
    reply(requests[0], undefined, { ok: false, error: { origin: 'transport', code: 'network_error', message: '网络错误' } });
    await flush();
    assert.equal(route.error.code, 'network_error');
    assert.equal(route.history, undefined);
    route.retry();
    assert.equal(requests[1].offset, 0);
    reply(requests[1], history(0, 0, ''));
    await flush();
    assert.equal(route.history.total, 0);
    assert.equal(route.error, undefined);
});
