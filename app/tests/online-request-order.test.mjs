import assert from 'node:assert/strict';
import { registerHooks } from 'node:module';
import { test } from 'node:test';

const hooks = registerHooks({
    resolve(specifier, context, next) {
        return next(specifier === './online-port' ? './online-port.ts' : specifier, context);
    },
});
const { NativeOnlinePort } = await import('../assets/scripts/pages/online-port.ts');
const { OnlineRoute } = await import('../assets/scripts/pages/online-route.ts');
hooks.deregister();

test('a rank ticket reaches the Android bridge before its first paint requests the cover', async () => {
    const events = new Map();
    const requests = [];
    const state = { enabled: true, auth: { phase: 'authenticated', epoch: 4 }, authenticatedCaps: { rank: true } };
    let lastTicket = 0n;
    const port = new NativeOnlinePort((_owner, action, _signature, op, payload) => {
        if (action === 'state') return JSON.stringify(state);
        if (action !== 'request') return;
        const ticket = JSON.parse(payload);
        const serial = BigInt(ticket.requestId);
        assert.ok(serial > lastTicket, 'Android rejects reused or out-of-order tickets');
        lastTicket = serial;
        requests.push({ op, ...ticket });
    }, {
        addNativeEventListener: (name, listener) => events.set(name, listener),
        removeNativeEventListener: name => events.delete(name),
    }, () => {});
    let rankCoverRequested = false;
    const route = new OnlineRoute(port, () => {
        if (route.page !== 'rank' || rankCoverRequested) return;
        rankCoverRequested = true;
        route.requestCover('rank-cover', () => {});
    });
    const partition = {
        chartId: 'chart', chartRevision: 'revision', scoringProfile: 'classic', judgementMode: 'native-default',
    };
    route.page = 'detail';
    route.detail = { selection: partition };
    route.showRank();
    assert.deepEqual(requests.map(ticket => ticket.op), ['rank', 'cover']);
    const reply = events.get('RM64_ONLINE_REPLY');
    reply(JSON.stringify({ ...requests[0], ok: true, data: { partition, offset: 0, limit: 25, total: 0, items: [] } }));
    reply(JSON.stringify({ ...requests[1], ok: true, data: { coverKey: 'rank-cover' } }));
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(route.error, undefined);
    assert.equal(route.rank.total, 0);
    port.dispose();
});

function rankFixture() {
    const rank = [], covers = [], cancelled = [], catalogs = [];
    const current = epoch => ({ enabled: true, auth: { phase: 'authenticated', epoch },
        authenticatedCaps: { rank: true, catalog: true } });
    const request = list => input => {
        const result = Promise.withResolvers();
        list.push({ input, ...result });
        return result.promise;
    };
    const route = new OnlineRoute({ state: () => current(4), cancel: id => cancelled.push(id),
        rank: request(rank), cover: request(covers), catalog: request(catalogs) }, () => {});
    const partition = { chartId: 'chart', chartRevision: 'revision',
        scoringProfile: 'classic', judgementMode: 'native-default' };
    const chart = { ...partition, songId: 'song', songVersionId: 'version', mode: 'classic', format: 'imd', keys: 4, difficulty: 'ez' };
    const detail = { song: { songId: 'song', songVersionId: 'version' }, selection: chart, charts: [chart] };
    route.page = 'detail';
    route.detail = detail;
    const respond = (job, data) => job.resolve({ requestId: job.input.requestId, epoch: job.input.epoch, ...data });
    const results = marker => ({ partition, offset: 0, limit: 25, total: 1, items: [{ marker }] });
    return { route, rank, covers, cancelled, catalogs, current, detail, chart, respond, results };
}

test('detail rank and frozen Classic rank have distinct owners across failure, retry and Back', async () => {
    const { route, rank, detail, respond, results } = rankFixture();
    const entry = route.freezeClassicEntry();
    route.showRank();
    assert.equal(route.ownsClassicRank(entry), false);
    route.back();
    assert.equal(route.detail, detail);
    assert.equal(route.showClassicRank(entry), true);
    assert.equal(route.ownsClassicRank(entry), true);
    respond(rank[0], results('detail late'));
    respond(rank[1], { error: { origin: 'server', code: 'unavailable', message: '请重试' } });
    await Promise.resolve();
    assert.equal(route.error.code, 'unavailable');
    route.retry();
    assert.equal(route.ownsClassicRank(entry), true);
    respond(rank[2], results('result'));
    await Promise.resolve();
    assert.equal(route.rank.items[0].marker, 'result');
    route.back();
    assert.equal(route.ownsClassicRank(entry), false);
    assert.equal(route.detail, detail);
});

test('rank switches reject old rank and cover responses even for the same selected chart', async () => {
    const { route, rank, covers, chart, cancelled, respond, results } = rankFixture();
    const entry = route.freezeClassicEntry();
    const painted = [];
    route.showClassicRank(entry);
    route.requestCover('cover', reply => painted.push(reply));
    route.back();
    assert.ok(cancelled.includes(rank[0].input.requestId));
    route.showClassicRank(entry);
    route.requestCover('cover', reply => painted.push(reply));
    respond(rank[0], results('stale'));
    respond(covers[0], { coverKey: 'cover', path: 'old' });
    respond(rank[1], results('current'));
    respond(covers[1], { coverKey: 'cover', path: 'current' });
    await Promise.resolve();
    assert.equal(route.rank.items[0].marker, 'current');
    assert.deepEqual(painted.map(reply => reply.path), ['current']);
    route.back();
    route.detail.selection = { ...chart, scoringProfile: 'different' };
    route.detail.charts = [route.detail.selection];
    assert.equal(route.showClassicRank(entry), false);
});

test('returning from a previous account keeps the new account catalog request and scope', async () => {
    const { route, rank, current, respond, catalogs, results } = rankFixture();
    const entry = route.freezeClassicEntry();
    route.showClassicRank(entry);
    route.applyState(current(5));
    assert.equal(route.ownsClassicRank(entry), false);
    assert.equal(route.page, 'catalog');
    assert.equal(catalogs.length, 1);
    route.returnFromClassic(entry, 'catalog');
    assert.equal(catalogs.length, 1);
    respond(rank[0], results('old account'));
    respond(catalogs[0], { query: route.query, offset: 0, limit: 100, items: [], total: 0 });
    await Promise.resolve();
    assert.equal(route.rank, undefined);
    assert.equal(route.catalog.total, 0);
});
