import assert from 'node:assert/strict';
import { registerHooks } from 'node:module';
import { test } from 'node:test';

const hooks = registerHooks({
    resolve(specifier, context, next) {
        return next(['./round-session', './online-port'].includes(specifier) ? specifier + '.ts' : specifier, context);
    },
});
const { ClassicRoute, FULL_COMBO_MS } = await import('../assets/scripts/pages/classic-route.ts');
const { classicRoundPort } = await import('../assets/scripts/pages/round-session.ts');
hooks.deregister();

const chart = { id: 'daff4b85-11eb-450a-9126-5090a7335d1f', song: 'target', title: 'target', artist: '',
    revision: 'host-fixture', keys: 4, difficulty: 0, rating: 2, available: true };
const pause = { left: .91, top: .018, right: .99, bottom: .126 };
const st = { left: -.2, top: .1, right: .1, bottom: .6 };
const board = { left: .1, top: .125, right: .9, bottom: 1, pause, st };
const boardCall = ['board', 1, .1, .125, .9, 1, pause.left, pause.top, pause.right, pause.bottom, st.left, st.top, st.right, st.bottom];
const basePanel = { widthPercent: 100, verticalOffsetPercent: 0, skin: 'classic' };
const baseOptions = { superTime: 1, gameEffect: 0, mirror: false, judgeOffsetMs: 0 };

test('原版 100 首分页、NFKC 搜索循环跨页，回详情保留滚动与选中', () => {
    const rows = Array.from({length: 106}, (_, index) => ({ ...chart,
        id: `chart-${index}`, song: `song-${index}`,
        title: index === 7 || index === 104 ? 'Ｓｅａｒｃｈ曲' : `曲 ${index}` }));
    const route = new ClassicRoute(4, {
        catalog: () => rows,
        detail: id => ({...rows.find(row => row.id === id), history: { runs: 0, best: null }}),
    });
    route.load();
    assert.equal(route.pageSongs.length, 100);
    assert.equal(route.listPages, 2);
    assert.equal(route.findNext('  search曲 '), 'found');
    assert.deepEqual([route.listPage, route.listScroll, route.selectedSongId], [0, 945, 'song-7']);
    assert.equal(route.findNext('Ｓｅａｒｃｈ曲'), 'found');
    assert.deepEqual([route.listPage, route.listScroll, route.selectedSongId], [1, 330, 'song-104']);
    assert.equal(route.findNext('search曲'), 'found');
    route.select(rows[7]);
    assert.equal(route.back(), false);
    assert.deepEqual([route.page, route.difficulty, route.listPage, route.listScroll, route.selectedSongId],
        ['catalog', 0, 0, 945, 'song-7']);
    assert.equal(route.findNext('不存在'), 'missing');
    assert.equal(route.findNext('　'), 'empty');
    assert.equal(route.listScroll, 945);
});

test('分类按歌曲 ID 过滤，翻页和换分类归首，查找仍限定当前难度', () => {
    const rows = Array.from({length: 105}, (_, i) => ({...chart, id: `id-${i}`, song: `song-${i}`}));
    rows.push({...chart, id: 'normal', song: 'song-3', difficulty: 1});
    const route = new ClassicRoute(4, { catalog: () => rows });
    route.load();
    route.setFilters({ filters: [
        {id: 'all', title: '全部', songIds: rows.map(row => row.song)},
        {id: 'favorites', title: '收藏', songIds: ['song-3', 'song-103']},
        {id: 'empty', title: '空类', songIds: []},
    ] });
    route.setListScroll(252);
    route.turnPage(1);
    assert.deepEqual([route.listPage, route.listScroll, route.pageSongs.length], [1, 0, 5]);
    route.setFilter('favorites');
    assert.deepEqual(route.pageSongs.map(row => row.display.song), ['song-3', 'song-103']);
    route.setDifficulty(1);
    assert.deepEqual(route.pageSongs.map(row => row.charts.get(1)?.id), ['normal', undefined]);
    assert.equal(route.findNext('target'), 'found');
    assert.equal(route.selectedSongId, 'song-3');
    route.setFilter('empty');
    assert.deepEqual([route.listPages, route.listScroll, route.findNext('target')], [0, 0, 'missing']);
});

test('经典 4/5/6K 按歌保持分页、滚动与选中，换档取对应谱面，冷启归首', () => {
    for (const keys of [4, 5, 6]) {
        const rows = Array.from({ length: 110 }, (_, i) => [0, 1, 2]
            .filter(difficulty => !(i === 105 && difficulty === 2))
            .map(difficulty => ({
                ...chart, keys, difficulty, id: `${keys}/${i}/${difficulty}`, song: `song-${i}`,
                title: i === 105 || i === 107 ? '目标' : `歌曲 ${i}`, rating: difficulty + 1,
            }))).flat();
        let reads = 0;
        const details = [];
        const port = {
            catalog: () => { reads++; return rows; },
            detail: id => {
                details.push(id);
                return { ...rows.find(row => row.id === id), history: { runs: 0, best: null } };
            },
            classicOptions: () => baseOptions,
        };
        const route = new ClassicRoute(keys, port);
        route.load();
        assert.equal(route.findNext('目标'), 'found');
        route.setListScroll(622);
        const initial = route.pageSongs;
        route.setDifficulty(1);
        assert.deepEqual(route.pageSongs, initial);
        assert.strictEqual(route.pageSongs[5], initial[5]);
        assert.deepEqual([route.listCount, route.listPage, route.listScroll, route.selectedSongId, reads],
            [110, 1, 622, 'song-105', 1]);
        route.select(route.pageSongs[5].charts.get(1));
        assert.deepEqual(details, [`${keys}/105/1`]);
        assert.equal(route.back(), false);
        route.setDifficulty(2);
        assert.equal(route.pageSongs[5].charts.get(2), undefined);
        assert.equal(route.back(), true);
        route.dispose();
        route.load();
        assert.deepEqual([route.difficulty, route.listPage, route.listScroll, route.selectedSongId],
            [2, 1, 622, 'song-105']);
        assert.equal(route.findNext('目标'), 'found');
        assert.equal(route.selectedSongId, 'song-107');
        const cold = new ClassicRoute(keys, port);
        cold.load();
        assert.deepEqual([cold.difficulty, cold.listPage, cold.listScroll, cold.selectedSongId], [0, 0, 0, undefined]);
    }
});

test('调速轮盘读写原生档位，循环与重新进入页面均保留真实设置', () => {
    const travel = {1: 2200000, 2: 1450000, 3: 900000, 4: 700000};
    const writes = [];
    let saved = 3;
    let failWrite = false;
    const port = classicRoundPort((owner, method, signature, ...args) => {
        assert.equal(owner, 'com/cocos/game/Rm64ClassicRound');
        if (method === 'setClassicSpeed') {
            assert.equal(signature, '(I)Ljava/lang/String;');
            writes.push(args[0]);
            if (failWrite) throw new Error('磁盘写入失败');
            saved = args[0];
        } else {
            assert.equal(method, 'classicSettings');
            assert.equal(signature, '()Ljava/lang/String;');
            assert.deepEqual(args, []);
        }
        return JSON.stringify({speed: saved, travelUs: travel[saved], judgement: 'full-screen'});
    });
    const route = new ClassicRoute(4, port);
    route.refreshSettings();
    assert.equal(route.settings.speed, 3);
    route.cycleSpeed();
    assert.equal(route.settings.travelUs, 700000);
    route.cycleSpeed();
    assert.equal(route.settings.speed, 1);
    failWrite = true;
    route.cycleSpeed();
    assert.equal(route.settings.speed, 1);
    assert.equal(route.settingsError, '磁盘写入失败');
    failWrite = false;
    route.cycleSpeed();
    const six = new ClassicRoute(6, port);
    six.refreshSettings();
    assert.deepEqual(six.settings, {speed: 2, travelUs: 1450000, judgement: 'full-screen'});
    assert.deepEqual(writes, [4, 1, 2, 2]);
});

function fixture(waitForAudio = false, entryPurchases = false) {
    const calls = [];
    let receipt = 0;
    let state = 'closed';
    let roundId = 0;
    let recordState = 'none';
    let ending = 0;
    let finishGrades = [1, 0, 0, 0, 1, 0];
    let runs = 0;
    let pendingState;
    let failPoll = false;
    let lastBoard;
    let settings = { ...baseOptions };
    let frozenSettings = { ...settings };
    let failOptions = false;
    let failEntry = false;
    let asyncEntry = false;
    let selectedRole;
    let preferredRoleId = 0;
    let frozenRole;
    let entryError;
    let resumeCountdownUs;
    const roles = [{ id: 1002, name: '测试角色', level: 80, portrait: '/role.png', selectable: true },
        { id: 1017, name: '测试角色二', level: 999, selectable: true }];
    const items = [{ id: 2, name: '体力恢复', count: 1, enabled: true },
        { id: 8, name: '暂不可用道具', count: 4, enabled: false, reason: '未开放' }];
    const result = { outcome: 0, eligible: true, roleId: 0, roleLevel: 0, score: 500, maxCombo: 1,
        grades: [1, 0, 0, 0, 0, 2] };
    let purchased = false;
    const packet = () => ({
        entryPurchases, receipt: ++receipt, roundId, state, recordState, heldLanes: [], classicOptions: frozenSettings, panel: basePanel,
        loading: state === 'loading' ? { phase: 'chart', completed: 0, total: 2 } :
            state === 'entry' ? { phase: 'complete', completed: 2, total: 2 } : undefined,
        entry: state === 'entry' || state === 'confirming' ? { role: frozenRole, items: entryPurchases
            ? [{ id: 2, buyId: 7, name: '血量回复', count: purchased ? 1 : 0, enabled: !purchased }] : items } : undefined,
        entryError, selectedRole, resumeCountdownUs,
        core: ['loading', 'entry', 'confirming'].includes(state) ? null : { roundId, generation: 1, chartUs: 0, hostUs: receipt,
            ending, stats: { grades: finishGrades }, result: state === 'result' ? result : null },
    });
    const port = classicRoundPort((owner, name, signature, ...args) => {
        assert.equal(owner, 'com/cocos/game/Rm64ClassicRound');
        calls.push([name, ...args]);
        const reply = value => JSON.stringify(value);
        if (name === 'catalog') {
            assert.equal(signature, '(I)Ljava/lang/String;');
            assert.deepEqual(args, [4]);
            return reply([chart]);
        }
        if (name === 'detail') {
            assert.equal(signature, '(Ljava/lang/String;)Ljava/lang/String;');
            assert.deepEqual(args, [chart.id]);
            return reply({ ...chart, history: { runs, best: runs ? result.score : null } });
        }
        if (name === 'classicOptions') {
            assert.equal(signature, '()Ljava/lang/String;');
            return reply(settings);
        }
        if (name === 'setClassicOptions') {
            assert.equal(signature, '(IIZ)Ljava/lang/String;');
            if (failOptions) throw new Error('选项保存失败');
            const [superTime, gameEffect, mirror] = args;
            settings = { ...settings, superTime, gameEffect, mirror };
            return reply(settings);
        }
        if (name === 'classicRoles') {
            assert.equal(signature, '()Ljava/lang/String;');
            return reply({ roles, selectedRoleId: preferredRoleId });
        }
        if (name === 'setClassicRole') {
            assert.equal(signature, '(I)Ljava/lang/String;');
            assert.ok([0, 1002, 1017].includes(args[0]));
            preferredRoleId = args[0];
            return reply({ roles, selectedRoleId: preferredRoleId });
        }
        if (name === 'historyPage') {
            assert.equal(signature, '(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;I)Ljava/lang/String;');
            const [id, revision, sort, offset] = args;
            assert.equal(id, chart.id);
            assert.equal(revision, chart.revision);
            const items = runs ? [{ runId: 'frozen', score: result.score, playedAt: 1700000000000,
                roleId: 0, roleLevel: 0, roleName: '', outcome: 0, rank: 1 }] : [];
            return reply({ scope: { song: chart.song, chart: id, revision, mode: 0, keys: chart.keys,
                difficulty: chart.difficulty }, sort, offset, total: runs, best: runs ? result.score : null, items });
        }
        if (name === 'prepare') {
            assert.equal(signature, '(Ljava/lang/String;)Ljava/lang/String;');
            assert.deepEqual(args, [chart.id]);
            assert.equal(state, 'closed');
            ++roundId;
            ending = 0;
            lastBoard = undefined;
            recordState = 'none';
            selectedRole = entryError = undefined;
            frozenRole = roles.find(role => role.id === preferredRoleId);
            frozenSettings = { ...settings };
            state = 'loading';
            return reply(packet());
        }
        assert.equal(args[0], roundId);
        if (name === 'purchaseEntryItem') {
            assert.equal(signature, '(JI)Ljava/lang/String;');
            assert.deepEqual(args, [roundId, 7]);
            assert.equal(state, 'entry');
            purchased = true;
        } else if (name === 'confirmEntry') {
            assert.equal(signature, '(JLjava/lang/String;Z)Ljava/lang/String;');
            assert.equal(typeof args[2], 'boolean');
            assert.equal(state, 'entry');
            assert.ok(JSON.parse(args[1]).every(id => id === 2));
            entryError = failEntry ? '道具库存已变化' : undefined;
            if (!failEntry) {
                selectedRole = frozenRole;
                state = asyncEntry ? 'confirming' : 'ready';
            }
        } else if (name === 'poll') {
            assert.equal(signature, '(J)Ljava/lang/String;');
            if (failPoll) throw new Error('媒体回执不可读');
            if (pendingState !== undefined) {
                state = pendingState;
                pendingState = undefined;
            }
        } else if (name === 'board') {
            assert.equal(signature, '(JFFFFFFFFFFFF)Ljava/lang/String;');
            assert.ok(['ready', 'paused', 'pausing'].includes(state));
            lastBoard = args.slice(1);
        } else {
            assert.equal(name, 'control');
            assert.equal(signature, '(JLjava/lang/String;)Ljava/lang/String;');
            switch (args[1]) {
                case 'start':
                    assert.equal(state, 'ready');
                    assert.ok(lastBoard);
                    state = waitForAudio ? 'starting' : 'playing';
                    break;
                case 'pause':
                    assert.equal(state, 'playing');
                    state = 'pausing';
                    break;
                case 'resumeCue':
                case 'cancelResumeCue':
                    assert.ok(['paused', 'pausing'].includes(state));
                    break;
                case 'resume':
                    assert.equal(state, 'paused');
                    assert.ok(lastBoard);
                    state = waitForAudio ? 'starting' : 'playing';
                    break;
                case 'fullCombo':
                    assert.equal(ending, 1);
                    ending = 2;
                    break;
                case 'quit': state = 'quit'; break;
                case 'close': state = 'closed'; break;
                case 'retrySave': recordState = 'saving'; break;
                case 'resultTickCue':
                case 'resultRatingCue':
                case 'stopResultCues':
                    assert.equal(state, 'result');
                    break;
                default: assert.fail(args[1]);
            }
        }
        return reply(packet());
    });
    return {
        route: () => new ClassicRoute(4, port), calls, port,
        failOptions: value => { failOptions = value; },
        failEntry: value => { failEntry = value; },
        asyncEntry: value => { asyncEntry = value; },
        next: value => pendingState = value,
        resumeClock: value => { resumeCountdownUs = value; },
        end: (value, grades = finishGrades) => { ending = value; finishGrades = grades; },
        record: value => {
            if (value === 'saved') ++runs;
            recordState = value;
        },
        fail: () => failPoll = true,
    };
}

test('详情设置仅采用权威回执，失败保留旧值，局前冻结并跨新路由读回', () => {
    const fx = fixture();
    const route = fx.route();
    route.select(chart);
    assert.deepEqual(route.options, baseOptions);
    const next = { superTime: 2, gameEffect: 3, mirror: true };
    fx.failOptions(true);
    route.setOptions(next);
    assert.deepEqual(route.options, baseOptions);
    assert.equal(route.optionsError, '选项保存失败');
    fx.failOptions(false);
    route.setOptions(next);
    assert.deepEqual(route.options, { ...baseOptions, ...next });
    assert.equal(route.optionsError, undefined);
    route.beginEntry();
    const second = fx.route();
    second.select(chart);
    assert.deepEqual(second.options, route.packet.classicOptions);
    second.setOptions({ superTime: 0, gameEffect: 0, mirror: false });
    assert.deepEqual(route.packet.classicOptions, { ...baseOptions, ...next });
});

function enter(fx) {
    const route = fx.route();
    route.load();
    route.select(route.pageSongs[0].charts.get(0));
    route.beginEntry();
    assert.equal(route.page, 'round');
    assert.equal(route.packet.state, 'loading');
    return route;
}

function showItems(fx, route) {
    route.loadingPresented(route.packet.roundId);
    fx.next('entry');
    route.update(0, board);
    assert.equal(route.entryPresentation.progress.completed, 2);
    route.loadingPresented(route.packet.roundId);
    assert.equal(route.entryPresentation.kind, 'items');
}

function confirmNeutral(fx, route) {
    showItems(fx, route);
    route.confirmEntry();
    route.update(0, board);
}

test('真实 Loading 必须已经出画，未确认道具不得越过 start 门', () => {
    const fx = fixture();
    const route = enter(fx);
    const id = route.packet.roundId;
    fx.next('entry');
    route.loadingPresented(id + 1);
    route.update(9000, board);
    assert.deepEqual(route.entryPresentation, { kind: 'loading', progress: { phase: 'chart', completed: 0, total: 2 } });
    assert.equal(fx.calls.some(([name]) => name === 'poll'), false);
    route.loadingPresented(id);
    route.update(0, board);
    assert.deepEqual(route.entryPresentation, { kind: 'loading', progress: { phase: 'complete', completed: 2, total: 2 } });
    route.confirmEntry();
    assert.equal(fx.calls.some(([name]) => name === 'confirmEntry'), false);
    route.loadingPresented(id);
    assert.equal(route.entryPresentation.kind, 'items');
    route.update(9000, board);
    assert.equal(route.session.remainingCountdownMs, undefined);
    assert.equal(fx.calls.some(([name]) => name === 'board' || name === 'control'), false);
    route.back();
    assert.equal(route.page, 'detail');
    assert.deepEqual(fx.calls.slice(-3), [['control', id, 'quit'], ['control', id, 'close'], ['detail', chart.id]]);
});

test('大厅角色在准备时冻结，关闭道具只清道具，入场结束直接开始', () => {
    const fx = fixture();
    assert.equal(fx.port.setRole(1002).selectedRoleId, 1002);
    assert.equal(fx.port.roles().selectedRoleId, 1002);
    const route = enter(fx);
    assert.equal(fx.port.setRole(1017).selectedRoleId, 1017);
    showItems(fx, route);
    assert.equal(route.entryPresentation.role.id, 1002);
    route.toggleEntryItem(2);
    route.toggleEntryItem(8);
    route.toggleEntryItem(567);
    assert.deepEqual(route.entryPresentation.itemIds, [2]);
    fx.failEntry(true);
    route.confirmEntry();
    assert.equal(route.entryPresentation.error, '道具库存已变化');
    assert.deepEqual(route.entryPresentation.itemIds, [2]);
    fx.failEntry(false);
    route.confirmEntry(false);
    assert.deepEqual(fx.calls.filter(([name]) => name === 'confirmEntry'), [
        ['confirmEntry', 1, '[2]', true], ['confirmEntry', 1, '[]', false],
    ]);
    assert.equal(route.entryPresentation.role.id, 1002);
    route.update(100, board);
    assert.equal(route.entryPresentation.elapsedUs, 0);
    for (const [advance, total] of [[500, 500000], [3000, 3500000], [499, 3999000]]) {
        route.update(advance, board);
        assert.equal(route.entryPresentation.elapsedUs, total);
        assert.equal(route.session.remainingCountdownMs, undefined);
    }
    assert.equal(fx.calls.some(([name]) => name === 'board' || name === 'control'), false);
    route.update(1, board);
    assert.equal(route.entryPresentation, undefined);
    assert.equal(route.session.remainingCountdownMs, undefined);
    assert.equal(route.packet.state, 'playing');
    assert.equal(fx.calls.filter(([, , action]) => action === 'start').length, 1);
});

test('普通经典局可以购买同款道具，关闭道具页只跳过本局带入', () => {
    for (const useItems of [true, false]) {
        const fx = fixture(false, true);
        const route = enter(fx);
        showItems(fx, route);
        assert.equal(route.entryPresentation.paid, true);
        assert.equal(route.entryPresentation.closeCancelsRound, false);
        route.purchaseEntryItem(7);
        assert.deepEqual(fx.calls.at(-1), ['purchaseEntryItem', 1, 7]);
        assert.equal(route.entryPresentation.items[0].count, 1);
        route.confirmEntry(useItems);
        assert.deepEqual(fx.calls.at(-1), ['confirmEntry', 1, '[]', useItems]);
        assert.equal(route.packet.state, 'ready');
    }
});

test('异步确认可以取消，迟到的准备就绪与角色回包不能重新开局', () => {
    const fx = fixture();
    fx.port.setRole(1002);
    const route = enter(fx);
    showItems(fx, route);
    fx.asyncEntry(true);
    route.confirmEntry();
    assert.equal(route.entryPresentation.kind, 'items');
    assert.equal(route.entryPresentation.busy, true);
    const prior = route.packet;
    route.confirmEntry();
    route.update(10000, board);
    assert.equal(route.packet.state, 'confirming');
    assert.equal(fx.calls.filter(([name]) => name === 'confirmEntry').length, 1);
    route.back();
    assert.equal(route.page, 'detail');
    assert.equal(route.session.accept({ ...prior, receipt: prior.receipt + 1000, state: 'ready' }), false);
    assert.equal(fx.calls.some(([, , action]) => action === 'start'), false);
    assert.deepEqual(route.detail.history, { runs: 0, best: null });
});

function start(fx, route) {
    confirmNeutral(fx, route);
    assert.equal(route.session.remainingCountdownMs, undefined);
    assert.equal(route.entryPresentation, undefined);
    route.update(999, board);
    assert.equal(route.packet.state, 'ready');
    route.update(1, board);
    assert.equal(route.packet.state, 'playing');
}

test('无角色开场门后等待音轨锚，仅请求一次开局，等待继续时可退局', () => {
    const fx = fixture(true);
    const route = enter(fx);
    confirmNeutral(fx, route);
    route.update(1000, board);
    route.update(120, board);
    assert.equal(route.packet.state, 'starting');
    assert.equal(fx.calls.filter(([, , action]) => action === 'start').length, 1);
    assert.equal(route.session.remainingCountdownMs, undefined);
    fx.next('playing');
    route.update(0, board);
    route.pause();
    fx.next('paused');
    route.update(0, board);
    route.resume(board);
    assert.equal(route.packet.state, 'paused');
    route.update(3000, board);
    assert.equal(route.packet.state, 'starting');
    route.back();
    assert.equal(route.page, 'detail');
    assert.equal(route.detail.history.runs, 0);
});

test('普通 4K 入口在三拍内并行对齐音轨，保存后刷新与冷读同谱', () => {
    const fx = fixture();
    const route = enter(fx);
    start(fx, route);
    route.pause();
    assert.equal(route.packet.state, 'pausing');
    route.resume(board);
    assert.equal(route.packet.state, 'pausing');
    assert.equal(route.session.remainingCountdownMs, 3000);
    route.update(16, board);
    assert.equal(route.session.remainingCountdownMs, 2984);
    fx.next('paused');
    route.update(2983, board);
    assert.equal(route.packet.state, 'paused');
    assert.equal(route.session.remainingCountdownMs, 1);
    route.update(1, board);
    assert.equal(route.packet.state, 'playing');
    fx.next('result');
    fx.record('saving');
    route.update(16, board);
    route.leaveRound();
    assert.equal(route.page, 'round');
    assert.equal(route.packet.core.result.score, 500);
    fx.record('saved');
    route.update(16, board);
    assert.equal(route.packet.recordState, 'saved');
    route.leaveRound();
    assert.equal(route.page, 'detail');
    assert.deepEqual(route.detail.history, { runs: 1, best: 500 });
    const coldRoute = fx.route();
    coldRoute.load();
    coldRoute.select(coldRoute.pageSongs[0].charts.get(0));
    assert.deepEqual(coldRoute.detail.history, { runs: 1, best: 500 });
    assert.deepEqual(fx.calls.filter(([name]) => name === 'control' || name === 'board'), [
        boardCall, ['control', 1, 'start'], ['control', 1, 'pause'],
        boardCall, ['control', 1, 'resumeCue'],
        ['control', 1, 'resume'], ['control', 1, 'stopResultCues'], ['control', 1, 'close'],
    ]);
});

test('继续倒数到零仍未对齐时留在同一舞台，等真实回执再恢复一次', () => {
    const fx = fixture();
    const route = enter(fx);
    start(fx, route);
    route.pause();
    route.resume(board);
    route.update(3000, board);
    assert.equal(route.packet.state, 'pausing');
    assert.equal(route.session.remainingCountdownMs, 0);
    assert.equal(fx.calls.some(([, , action]) => action === 'resume'), false);
    fx.next('paused');
    route.update(16, board);
    assert.equal(route.packet.state, 'playing');
    assert.equal(route.session.remainingCountdownMs, undefined);
    assert.equal(fx.calls.filter(([, , action]) => action === 'resume').length, 1);
});

test('继续三拍保持 paused，被中断后只回暂停菜单，重新确认才发一次 resume', () => {
    const fx = fixture();
    const route = enter(fx);
    start(fx, route);
    route.pause();
    fx.next('paused');
    route.update(0, board);
    const roundId = route.packet.roundId;
    const resumeCommands = () => fx.calls.filter(([, , action]) => action === 'resume').length;
    const cueActions = () => fx.calls
        .filter(([name, , action]) => name === 'control' &&
            (action === 'resumeCue' || action === 'cancelResumeCue' || action === 'resume'))
        .map(([, , action]) => action);

    route.resume(board);
    route.resume(board);
    assert.equal(route.session.countdownAction, 'resume');
    assert.equal(route.session.remainingCountdownMs, 3000);
    route.update(1000, board);
    assert.equal(route.session.remainingCountdownMs, 2000);
    route.update(1000, board);
    assert.equal(route.session.remainingCountdownMs, 1000);
    assert.equal(route.packet.state, 'paused');
    assert.equal(resumeCommands(), 0);
    assert.deepEqual(cueActions(), ['resumeCue']);

    route.cancelResumeCountdown();
    route.cancelResumeCountdown();
    route.update(5000, board);
    assert.equal(route.packet.state, 'paused');
    assert.equal(route.session.remainingCountdownMs, undefined);
    assert.equal(resumeCommands(), 0);
    assert.deepEqual(cueActions(), ['resumeCue', 'cancelResumeCue']);

    route.resume(board);
    route.update(2999, board);
    assert.equal(route.packet.state, 'paused');
    assert.equal(resumeCommands(), 0);
    route.update(1, board);
    route.update(16, board);
    assert.equal(route.packet.state, 'playing');
    assert.equal(route.packet.roundId, roundId);
    assert.equal(resumeCommands(), 1);
    assert.deepEqual(cueActions(), ['resumeCue', 'cancelResumeCue', 'resumeCue', 'resume']);
});

test('继续倒数和触点收集共用 Android 截止时间，不随宿主跳帧提前结束', () => {
    const fx = fixture();
    const route = enter(fx);
    start(fx, route);
    route.pause();
    fx.next('paused');
    route.update(0, board);
    fx.resumeClock(2_990_000);
    route.resume(board);
    assert.equal(route.session.remainingCountdownMs, 2990);
    fx.resumeClock(1);
    route.update(3000, board);
    assert.equal(route.session.remainingCountdownMs, 0.001);
    assert.equal(route.packet.state, 'paused');
    fx.resumeClock(0);
    route.update(0, board);
    assert.equal(route.packet.state, 'playing');
    assert.equal(fx.calls.filter(([, , action]) => action === 'resume').length, 1);
});

test('取消准备、开场取消和暂停退局关闭旧局并回源，历史保持空', () => {
    const fx = fixture();
    const route = enter(fx);
    route.back();
    assert.equal(route.page, 'detail');
    route.beginEntry();
    confirmNeutral(fx, route);
    route.back();
    assert.equal(route.page, 'detail');
    route.beginEntry();
    start(fx, route);
    route.pause();
    fx.next('paused');
    route.update(16, board);
    route.leaveRound();
    assert.deepEqual(route.detail.history, { runs: 0, best: null });
    assert.deepEqual(fx.calls.filter(([name,, action]) => name === 'control' && action === 'quit')
        .map(([, id]) => id), [1, 2, 3]);
});

test('全连反馈播放完确认一次，窗口变化先暂停再更新触控板', () => {
    const fx = fixture();
    const route = enter(fx);
    start(fx, route);
    const smaller = { ...board, right: .83 };
    route.update(16, smaller);
    assert.equal(route.packet.state, 'pausing');
    fx.next('paused');
    route.update(16, smaller);
    route.resume(smaller);
    route.update(3000, smaller);
    fx.end(1);
    route.update(250, smaller);
    assert.equal(route.finishPresentation.kind, 'all-combo');
    assert.equal(route.finishPresentation.elapsedMs, 0);
    route.update(FULL_COMBO_MS - 1, smaller);
    assert.equal(route.packet.core.ending, 1);
    route.update(1, smaller);
    assert.equal(route.packet.core.ending, 2);
    route.update(16, smaller);
    assert.equal(fx.calls.filter(([, , action]) => action === 'fullCombo').length, 1);
});

test('全部最终判定为 Perfect 时使用彩色终局，暂停冻结动效且不重复确认', () => {
    const fx = fixture();
    const route = enter(fx);
    start(fx, route);
    fx.end(1, [2, 1, 1, 1, 0, 0]);
    route.update(0, board);
    route.update(540, board);
    assert.equal(route.finishPresentation.kind, 'all-perfect');
    assert.equal(route.finishPresentation.elapsedMs, 540);
    route.pause();
    fx.next('paused');
    route.update(500, board);
    route.resume(board);
    route.update(3000, board);
    assert.equal(route.finishPresentation.elapsedMs, 540);
    route.update(FULL_COMBO_MS - 540, board);
    assert.equal(route.finishPresentation, undefined);
    assert.equal(fx.calls.filter(([, , action]) => action === 'fullCombo').length, 1);
});

test('角色展示返回原谱详情并关闭未开局的会话', () => {
    const fx = fixture();
    fx.port.setRole(1002);
    const route = enter(fx);
    showItems(fx, route);
    route.confirmEntry();
    assert.equal(route.entryPresentation.kind, 'role');
    route.back();
    assert.equal(route.page, 'detail');
    assert.equal(route.detail.id, chart.id);
    assert.deepEqual(fx.calls.filter(([name]) => name === 'control'), [['control', 1, 'quit'], ['control', 1, 'close']]);
    assert.equal(route.detail.history.runs, 0);
});

test('同谱重开先退局并关闭旧 ID，旧回执无效，新局从加载开始', () => {
    const fx = fixture();
    const route = enter(fx);
    start(fx, route);
    route.pause();
    route.restart();
    assert.equal(route.packet.roundId, 1);
    fx.next('paused');
    route.update(16, board);
    const old = route.packet;
    route.restart();
    assert.equal(route.packet.roundId, 2);
    assert.equal(route.packet.state, 'loading');
    assert.equal(route.session.accept({ ...old, receipt: old.receipt + 100 }), false);
    assert.deepEqual(fx.calls.slice(-3), [
        ['control', 1, 'quit'], ['control', 1, 'close'], ['prepare', chart.id],
    ]);
    assert.deepEqual(route.detail.history, { runs: 0, best: null });
    start(fx, route);
});

test('原生读取失败显式回详情，存档失败保留结算供手动重试', () => {
    const fx = fixture();
    const failed = enter(fx);
    fx.fail();
    failed.loadingPresented(failed.packet.roundId);
    failed.update(16, board);
    assert.equal(failed.error, '媒体回执不可读');
    failed.back();
    assert.equal(failed.page, 'detail');
    assert.deepEqual(failed.detail.history, { runs: 0, best: null });
    const second = fixture();
    const route = enter(second);
    start(second, route);
    second.next('result');
    second.record('save-failed');
    route.update(16, board);
    assert.equal(route.packet.core.result.score, 500);
    route.retrySave();
    assert.equal(route.packet.recordState, 'saving');
});

test('正式结算子页返回同一回执，同谱重开与重选均不重新提交旧局', () => {
    const fx = fixture();
    const route = enter(fx);
    start(fx, route);
    fx.next('result');
    fx.record('saving');
    route.update(16, board);
    route.showHistory();
    route.restart();
    route.reselectResult();
    assert.equal(route.packet.roundId, 1);
    assert.equal(route.history, undefined);
    fx.record('saved');
    route.update(16, board);
    const frozen = route.packet;
    route.showHistory();
    assert.equal(route.history.data.total, 1);
    assert.equal(route.history.data.items[0].score, 500);
    assert.equal(route.packet, frozen);
    route.back();
    assert.equal(route.history, undefined);
    assert.equal(route.packet, frozen);
    route.restart();
    assert.deepEqual(fx.calls.slice(-2), [
        ['control', 1, 'close'], ['prepare', chart.id],
    ]);
    assert.equal(route.packet.roundId, 2);
    assert.equal(route.packet.state, 'loading');
    assert.equal(route.session.accept({ ...frozen, receipt: route.packet.receipt + 1 }), false);
    start(fx, route);
    fx.next('result');
    fx.record('saved');
    route.update(16, board);
    route.reselectResult();
    assert.equal(route.page, 'catalog');
    assert.equal(route.selectedSongId, chart.song);
    assert.deepEqual(fx.calls.at(-1), ['control', 2, 'close']);
});

test('结算音效严格过 40ms，掉帧只发一次，定分与离页后不重播', () => {
    const fx = fixture();
    const route = enter(fx);
    start(fx, route);
    fx.next('result');
    fx.record('saving');
    route.update(16, board);
    const actions = () => fx.calls.filter(call => call[0] === 'control' && /result.*Cue|stopResultCues/.test(call[2]));
    route.updateResultCues(40);
    assert.deepEqual(actions(), []);
    route.updateResultCues(41);
    route.updateResultCues(81);
    assert.deepEqual(actions(), [['control', 1, 'resultTickCue']]);
    route.updateResultCues(800);
    route.updateResultCues(1799);
    fx.record('saved');
    route.update(16, board);
    const frozen = route.packet;
    route.updateResultCues(1800);
    route.updateResultCues(1900);
    assert.deepEqual(actions().map(call => call[2]),
        ['resultTickCue', 'resultTickCue', 'resultTickCue', 'resultRatingCue']);
    route.showHistory();
    route.back();
    route.updateResultCues(2200);
    route.silenceResult();
    assert.equal(route.packet, frozen);
    assert.deepEqual(actions().map(call => call[2]),
        ['resultTickCue', 'resultTickCue', 'resultTickCue', 'resultRatingCue', 'stopResultCues']);
});

test('详情读取真实历史，错误留在历史页，返回保留曲谱与目录位置', () => {
    const fx = fixture();
    const route = enter(fx);
    route.back();
    const detail = route.detail;
    route.showHistory();
    assert.equal(route.history.data.total, 0);
    assert.equal(route.nextHistoryPage(), false);
    route.sortHistory('time');
    assert.equal(route.history.sort, 'time');
    route.back();
    assert.equal(route.page, 'detail');
    assert.equal(route.detail, detail);
    const bad = new ClassicRoute(4, {
        catalog: () => [chart],
        detail: () => ({ ...chart, history: { runs: 9, best: 900 } }),
        historyPage: () => { throw new Error('谱面已更新'); },
    });
    bad.select(chart);
    bad.showHistory();
    assert.equal(bad.history.error, '谱面已更新');
    assert.equal(bad.history.data, undefined);
    assert.equal(bad.error, undefined);
    bad.back();
    assert.equal(bad.page, 'detail');
    assert.equal(bad.selectedSongId, chart.song);
});

test('按本地谱面 ID 定位选曲页和难度，保留详情与返回路径', () => {
    const rows = Array.from({length: 106}, (_, i) => ({...chart, id: 'id-' + i, song: 'song-' + i, difficulty: 3}));
    const route = new ClassicRoute(4, {
        catalog: () => rows, detail: id => rows.find(row => row.id === id), classicOptions: () => baseOptions,
    });
    route.load();
    route.setFilters({filters:[{id:'first', title:'first', songIds:['song-0']}]});
    route.setFilter('first');
    assert.equal(route.selectById('missing'),false);
    assert.equal(route.filterId,'first');
    assert.equal(route.selectById('id-104'),true);
    assert.deepEqual([route.page,route.detail.id,route.difficulty,route.filterId], ['detail','id-104',3,'all']);
    assert.equal(route.selectById('id-4'),false);
    route.back();
    assert.deepEqual([route.page,route.listPage,route.listScroll],['catalog',1,330]);
    assert.equal(route.selectById('id-4'),true);
    assert.equal(route.detail.id,'id-4');
});
