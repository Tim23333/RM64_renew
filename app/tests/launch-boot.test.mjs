import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { stripTypeScriptTypes } from 'node:module';
import { test } from 'node:test';
import { libraryPort, platformPort } from '../assets/scripts/pages/platform-port.ts';

const ownerSource = readFileSync(new URL('../assets/scripts/round-owner.ts', import.meta.url), 'utf8');
const RoundOwner = new Function(stripTypeScriptTypes(ownerSource.replace('export class RoundOwner', 'class RoundOwner'), { mode: 'transform' }) + '\nreturn RoundOwner;')();

const source = readFileSync(new URL('../assets/scripts/LaunchSmoke.ts', import.meta.url), 'utf8');
// Execute the product class with a deterministic after-draw queue. Cocos imports
// and the registration decorator are supplied by the test host.
const declaration = source.slice(source.indexOf('const { ccclass } = _decorator;'))
    .replace(/^@ccclass\('Rm64LaunchSmoke'\)\r?\n/m, '')
    .replace('export class LaunchSmoke', 'class LaunchSmoke');
const loadLaunch = new Function('libraryPort', 'platformPort', 'callAndroid', '_decorator', 'NATIVE', 'Component', 'director', 'Director', 'isValid',
    'ClassicPlayArt', 'ConfigurationArt', 'OnlineView', 'RoundOwner', 'ClassicPauseView', 'ConfigurationAvatar', 'papaPort', stripTypeScriptTypes(declaration, { mode: 'transform' }) + '\nreturn LaunchSmoke;');

function fixture(papaPort) {
    const frames = new Set();
    const director = {
        once: (_, callback, owner) => frames.add({ callback, owner }),
        off: (_, callback, owner) => {
            for (const token of frames) if (token.callback === callback && token.owner === owner) frames.delete(token);
        },
    };
    const load = {
        home: Promise.withResolvers(),
        selection: Promise.withResolvers(),
        configuration: Promise.withResolvers(),
        online: Promise.withResolvers(),
    };
    const released = [];
    const LoadedLaunch = loadLaunch(libraryPort, platformPort, () => assert.fail('web boot touched JSB'),
        {}, false, class {}, director, { EVENT_AFTER_DRAW: 'draw' },
        value => value.alive !== false,
        { load: async () => ({ dispose: () => released.push('play') }) },
        { load: () => load.configuration.promise },
        { create: () => load.online.promise }, RoundOwner, class {}, class {}, papaPort);
    const launch = new LoadedLaunch();
    const view = name => ({ load: async () => {}, dispose: () => released.push(name) });
    const pages = [];
    Object.assign(launch, {
        roundOwner: new RoundOwner(),
        alive: true, node: { alive: true }, viewport: {},
        home: { ...view('home'), ready: false, load: async () => { await load.home.promise; launch.home.ready = true; } },
        selection: { ...view('selection'), ready: false, load: () => load.selection.promise },
        classicDetail: view('detail'), classicEntry: view('entry'), roleView: view('role'),
        classicPause: view('pause'), classicResult: view('result'),
        show: state => { launch.state = state; pages.push(state); }, render: () => {},
    });
    return {
        launch, load, frames, pages, released,
        afterDraw() {
            const now = [...frames];
            frames.clear();
            for (const { callback, owner } of now) callback.call(owner);
        },
    };
}

test('窗口先就绪且 Home 先加载时，剩余资源完成前不可进入大厅', async () => {
    const fx = fixture();
    const preparing = fx.launch.open();
    fx.load.home.resolve();
    await Promise.resolve();
    await Promise.resolve();
    assert.equal(fx.launch.home.ready, true);
    fx.launch.scheduleBoot();
    assert.equal(fx.frames.size, 0);
    fx.afterDraw();
    assert.equal(fx.pages.at(-1).startup, 'preparing');
    fx.load.selection.resolve();
    fx.load.configuration.resolve({ dispose() {} });
    await preparing;
    fx.launch.scheduleBoot();
    assert.equal(fx.frames.size, 1);
    fx.afterDraw();
    assert.equal(fx.pages.at(-1).page, 'lobby');
});

test('资源失败在同批加载收尾后才允许重试，旧回调不覆盖失败页', async () => {
    const fx = fixture();
    const preparing = fx.launch.open();
    fx.load.home.resolve();
    fx.load.selection.reject(new Error('missing selection'));
    await Promise.resolve();
    await Promise.resolve();
    assert.equal(fx.pages.at(-1).startup, 'preparing');
    await fx.launch.open();
    assert.equal(fx.pages.length, 1);
    fx.load.configuration.resolve({ dispose() {} });
    await preparing;
    assert.equal(fx.pages.at(-1).startup, 'failed');
    assert.match(fx.pages.at(-1).detail, /missing selection/);
    fx.launch.finishBoot();
    assert.equal(fx.pages.at(-1).startup, 'failed');
    fx.load.selection = Promise.withResolvers();
    const retry = fx.launch.open();
    fx.load.selection.resolve();
    await retry;
    fx.afterDraw();
    assert.equal(fx.pages.at(-1).page, 'lobby');
});

test('组件先销毁且慢资源随后失败时，迟到成功资源仍会释放', async () => {
    const fx = fixture();
    const preparing = fx.launch.open();
    fx.launch.alive = false;
    fx.launch.node.alive = false;
    fx.load.home.resolve();
    fx.load.selection.reject(new Error('missing selection'));
    fx.load.configuration.resolve({ dispose() { fx.released.push('configuration'); } });
    await preparing;
    assert.ok(fx.released.includes('configuration'));
    assert.ok(fx.released.includes('selection'));
    assert.equal(fx.frames.size, 0);
    assert.equal(fx.pages.at(-1).startup, 'preparing');
});

test('旧模式页的迟到在线资源可缓存，但只有新模式页显式点击才能打开目录', async () => {
    const fx = fixture();
    let opens = 0;
    const route = { page: 'closed', state: { enabled: true }, open: () => { opens++; } };
    fx.launch.onlineRoute = route;
    fx.launch.state = { page: 'modes' };
    const first = fx.launch.openOnline();
    fx.launch.show({ page: 'lobby' });
    fx.launch.show({ page: 'modes' });
    const view = { dispose: () => assert.fail('the app still owns the loaded view') };
    fx.load.online.resolve(view);
    await first;
    assert.equal(opens, 0);
    assert.equal(fx.launch.onlineView, view);
    await fx.launch.openOnline();
    assert.equal(opens, 1);
});

test('设置接管或场景销毁后，迟到的在线资源不会进入目录', async () => {
    for (const owner of ['configuration', 'destroyed']) {
        const fx = fixture();
        let disposals = 0;
        fx.launch.onlineRoute = { page: 'closed', state: { enabled: true }, open: () => assert.fail('old owner opened online') };
        fx.launch.state = { page: 'modes' };
        const first = fx.launch.openOnline();
        if (owner === 'configuration') fx.launch.configuration = { visible: true };
        else fx.launch.node.alive = false;
        fx.load.online.resolve({ dispose: () => { disposals++; } });
        await first;
        assert.equal(disposals, owner === 'destroyed' ? 1 : 0);
    }
});

test('shell returns from the online rank to the exact Classic result and releases it only on exit', () => {
    const fx = fixture();
    const frozen = { roundId: 77, state: 'result', core: { generation: 8 } };
    const entry = { epoch: 4 };
    let command = 'rank', opens = 0, released = 0, redraw = 0, paintedRank = 0;
    const route = { packet: frozen, page: 'round', takeOnlineReturn: () => {
        const prior = command; command = undefined; return prior;
    }, dispose: () => { released++; } };
    let rank = false;
    Object.assign(fx.launch, {
        state: { page: 'modes' },
        onlineRoute: {
            state: { auth: { epoch: 4 } },
            showClassicRank: value => { assert.equal(value, entry); opens++; rank = true;
                fx.launch.presentClassic(); return true; },
            ownsClassicRank: value => value === entry && rank,
            returnFromClassic: (value, page) => { assert.equal(value, entry); assert.equal(page, 'detail'); },
        },
        selection: { hide() {} }, onlineView: { hide() {}, present: () => { paintedRank++; } },
        classic: { dispose() {}, present: () => { redraw++; assert.equal(route.packet, frozen); } },
    });
    fx.launch.roundOwner.onlineClassic(route, entry);
    fx.launch.presentClassic();
    assert.equal(opens, 1);
    assert.equal(paintedRank, 1);
    assert.equal(released, 0);
    rank = false;
    fx.launch.presentClassic();
    assert.equal(redraw, 1);
    assert.equal(released, 0);
    command = 'detail';
    fx.launch.presentClassic();
    assert.equal(released, 1);
    assert.equal(fx.launch.onlineRound, undefined);
    fx.launch.presentClassic = () => assert.fail('released round still owns the screen');
    assert.equal(fx.launch.returnOnlineRound(), false);
});

test('rank account changes release the frozen owner before another account can render it', () => {
    const fx = fixture();
    let closes = 0, hides = 0;
    const route = { packet: { roundId: 77, state: 'result', core: { generation: 8 } },
        dispose() { closes++; } };
    fx.launch.roundOwner.onlineClassic(route, { epoch: 4 });
    fx.launch.roundOwner.pinRank(4);
    fx.launch.classic = { dispose() { hides++; } };
    fx.launch.onlineRoute = { state: { auth: { epoch: 5 } } };
    fx.launch.reconcileOnlineOwner();
    fx.launch.reconcileOnlineOwner();
    assert.equal(closes, 1);
    assert.equal(hides, 1);
    assert.equal(fx.launch.route, undefined);
    assert.equal(fx.launch.onlineRound, undefined);
});

test('PaPa owner receives no stale Classic updates or focus callbacks and closes before node destruction', () => {
    const fx = fixture(), order = [];
    const classic = { cancelResumeCountdown() { order.push('cancel'); },
        silenceResult() { order.push('silence'); }, pause() { order.push('pause'); }, dispose() { order.push('close-classic'); } };
    fx.launch.roundOwner.classic(classic);
    fx.launch.onGameHide();
    assert.deepEqual(order, ['cancel', 'silence', 'pause']);
    fx.launch.releaseRound();
    fx.launch.roundOwner.openPapa({ shutdown() { order.push('close-papa'); },
        node: { removeFromParent() { order.push('remove'); }, destroy() { order.push('destroy'); } } });
    fx.launch.onGameShow();
    fx.launch.updateImport = () => {};
    fx.launch.onPlatformFocusLost();
    fx.launch.update(1 / 60);
    assert.deepEqual(order, ['cancel', 'silence', 'pause', 'close-classic']);
    fx.launch.releaseRound();
    assert.deepEqual(order.slice(-3), ['close-papa', 'remove', 'destroy']);
});

test('ready Home assets cannot cover a startup bridge failure, and retry preparing removes the error page', () => {
    const fx = fixture(), shown = [];
    const hidden = { hide() {} };
    Object.assign(fx.launch, {
        state: { page: 'startup', startup: 'failed', detail: 'ABI unavailable' },
        home: { ready: true, hide() {}, present() { assert.fail('Home hid startup error'); } },
        shell: { present(_, state) { shown.push(state.detail); }, dispose() { shown.push('clear'); } },
        selection: hidden, panelView: hidden, roleView: hidden, configurationView: hidden,
    });
    const render = Object.getPrototypeOf(fx.launch).render;
    render.call(fx.launch);
    assert.deepEqual(shown, ['ABI unavailable']);
    fx.launch.state = { page: 'startup', startup: 'preparing' };
    render.call(fx.launch);
    assert.deepEqual(shown, ['ABI unavailable', 'clear']);
});

test('ordinary Classic then PaPa BACK releases each current mode and exposes the shared picker', () => {
    const fx = fixture(), events = [];
    Object.assign(fx.launch, {
        state: { page: 'modes' }, selection: { dismissOverlay: () => false }, menuCue() {},
        modes() { assert.equal(this.roundOwner.current, undefined); events.push('modes'); },
        resize() { events.push('resize'); },
    });
    fx.launch.roundOwner.classic({ session: {}, back: () => true,
        dispose() { events.push('classic-close'); } });
    fx.launch.classic = { dispose() { events.push('classic-hide'); } };
    fx.launch.back();
    assert.deepEqual(events, ['classic-close', 'classic-hide', 'modes']);
    assert.equal(fx.launch.modePickerVisible, true);
    fx.launch.roundOwner.openPapa({ handleBack: () => false, shutdown() { events.push('papa-close'); },
        node: { removeFromParent() {}, destroy() { events.push('papa-destroy'); } } });
    assert.equal(fx.launch.modePickerVisible, false);
    fx.launch.back();
    assert.deepEqual(events.slice(-4), ['papa-close', 'papa-destroy', 'resize', 'modes']);
    assert.equal(fx.launch.modePickerVisible, true);
});

test('本地选谱复用大厅和模式路由，选歌时允许切换键数和星动，不打断当前对局', () => {
    const { launch } = fixture(() => ({ catalog: () => [{id:'papa-chart'}] }));
    const trace = [];
    launch.state = {page:'lobby'};
    launch.port = {catalog: keys => [{id:'chart-' + keys,keys}]};
    launch.menuCue = () => {};
    launch.presentClassic = () => {};
    launch.back = () => {
        trace.push('back');
        launch.roundOwner.release();
    };
    launch.navigate = action => {
        trace.push(action);
        if (action === 'modes') launch.state = {page:'modes'};
        else if (action === 'papa') launch.roundOwner.openPapa({
            selectChart(id) { this.sceneState = { phase:'loading', chartId:id }; return true; },
            shutdown() {},
        });
        else launch.roundOwner.classic({
            keys: Number(action.at(-1)), page:'catalog', session:{}, dispose() {},
            selectById(id) { this.detail = {id}; this.page = 'detail'; return true; },
        });
    };
    assert.equal(launch.selectChart({mode:'classic',keys:4,id:'chart-6'}),'chart_not_found');
    assert.deepEqual(trace,[]);
    assert.equal(launch.selectChart({mode:'classic',id:'chart-6'}),undefined);
    assert.deepEqual(trace,['modes','classic-6']);
    assert.equal(launch.sceneState().chartId,'chart-6');
    assert.equal(launch.selectChart({mode:'papa',id:'papa-chart'}),'return_to_catalog');
    launch.route.page = 'catalog';
    assert.equal(launch.selectChart({mode:'classic',keys:4,id:'chart-4'}),undefined);
    assert.equal(launch.sceneState().keys,4);
    launch.route.page = 'round';
    launch.route.packet = {state:'result',roundId:1945,recordState:'saved',
        core:{result:{outcome:0,score:123},stats:{score:66}}};
    assert.deepEqual(launch.sceneState(),{page:'round',mode:'classic',phase:'result',keys:4,chartId:'chart-4',
        roundId:1945,score:123,outcome:0,recordState:'saved'});
    assert.equal(launch.selectChart({mode:'papa',id:'papa-chart'}),'return_to_catalog');
    launch.route.page = 'catalog';
    assert.equal(launch.selectChart({mode:'papa',id:'papa-chart'}),undefined);
    assert.deepEqual(launch.sceneState(),{page:'papa',mode:'papa',phase:'loading',chartId:'papa-chart'});
    launch.papa.sceneState = {phase:'catalog'};
    assert.equal(launch.selectChart({mode:'classic',id:'chart-5'}),undefined);
    assert.deepEqual(trace,['modes','classic-6','back','classic-4','back','papa','back','classic-5']);
});

test('在线和 PK 页面、配置弹窗和未结束的异步操作均拒绝本地选谱', () => {
    const {launch} = fixture();
    launch.port = {catalog: () => assert.fail('blocked routes must not read local library')};
    const blocked = () => assert.equal(launch.selectChart({mode:'classic',id:'local'}),'return_to_catalog');
    launch.state = {page:'lobby'};
    launch.pkRoute = { page:'rooms' };
    blocked();
    launch.pkRoute = undefined;
    launch.configuration = {visible:true,page:'library'};
    blocked();
    launch.configuration = undefined;
    launch.state = {page:'modes'};
    launch.onlineRoute = {page:'catalog'};
    blocked();
    launch.onlineRoute = undefined;
    launch.loadingOnline = true;
    blocked();
    launch.loadingOnline = false;
    launch.selection.overlayVisible = true;
    blocked();
});
