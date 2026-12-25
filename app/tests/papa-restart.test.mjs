import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { stripTypeScriptTypes } from 'node:module';
import { test } from 'node:test';
import { papaPort } from '../assets/scripts/pages/papa-port.ts';
import { papaRecordMessage, papaResultPresentation } from '../assets/scripts/PapaResultPresentation.ts';

// Execute the production scene and its page modules with an in-memory Cocos host.
function load(path, name, imports) {
    const declaration = readFileSync(new URL('../assets/scripts/' + path + '.ts', import.meta.url), 'utf8')
        .replace(/^import .*;\r?\n/gm, '').replace(/^@ccclass[^\n]*\n/m, '').replace('export class ', 'class ');
    return new Function(...Object.keys(imports),
        stripTypeScriptTypes(declaration, { mode: 'transform' }) + '\nreturn ' + name)(...Object.values(imports));
}
const host = { Color: class {}, Label: { HorizontalAlign: { LEFT: 0 } }, console: { info() {} } };
const PapaPause = load('pages/papa-pause', 'PapaPause', host);
const PapaPlayView = load('pages/papa-play-view', 'PapaPlayView', {
    ...host, PapaEffects: class { setStars() {} advance() {} paint() {} },
});
const PapaPlay = load('pages/papa-play', 'PapaPlay', { ...host, GOLD: {}, PapaPlayView, PapaPause, papaRecordMessage });
const PapaResultView = load('pages/papa-result', 'PapaResultView', {
    ...host, papaResultPresentation, papaResultStars: (_, page, stars) => ageUs => { page.starReveal = { stars, ageUs }; },
});
const Scene = load('PapaVerification', 'PapaVerification', {
    ...host, _decorator: {}, Component: class {}, PapaPlay, PapaResultView, papaPort, callAndroid() {},
});
const oldRound = '1796145080320';

function fixture() {
    const calls = [], buttons = new Map(), labels = {};
    let disposed = 0;
    const layer = {
        picture: () => ({ node: {} }), caption(_, name, __, string) { return labels[name] = { string }; },
        button(_, __, key, callback) { buttons.set(key, callback); }, rect: () => [0, 0, 1, 1],
        text() {}, box() {}, sprite() {}, setPicture() {},
        shade: () => ({ setScale() {}, removeFromParent() {}, destroy() { disposed++; } }),
    };
    const ui = {
        source: layer, layout: layer, page: {}, reset(_, back) { this.backAction = back; },
        back() { this.backAction?.(); return true; }, dispose() {},
        failure(error) { throw error; }, header() {}, coverRect() {}, child() {}, label: () => ({}), panel() {},
        entry: { mount(_, __, ___, handlers) { handlers.skip(); }, hide() {} },
        atlasButton(_, __, name, ___, ____, callback) { buttons.set(name, callback); },
        surfaceViewport: () => ({ canvas: { width: 960, height: 640 } }),
    };
    const frame = { round: oldRound, stage: 0, events: [], offsetMs: 0, hud: { stars: 1, starPoints: 0 } };
    const scene = new Scene();
    scene.ui = ui;
    scene.catalog = { detail() { ui.reset(); }, select() {} };
    scene.port = papaPort((_, name, signature, ...args) => {
        calls.push([name, ...args]);
        if (name === 'start' || name === 'startRestart') {
            return JSON.stringify({ value: { ...frame, round: '1796145080330', entry: { role: { id: 0 } } } });
        }
        if (name === 'adjustPausedOffset') return JSON.stringify({ value: { ...frame, phase: 3, offsetMs: args[0] } });
        if (name === 'control') return JSON.stringify({ ...frame, phase: args[0] === 2 ? 3 : 2 });
    });
    scene.play({ id: 'papa-chart', title: 'PaPa' }, false);
    const page = scene.active;
    page.pendingStart = undefined;
    page.running = true;
    page.restartRequested = true;
    return { page, scene, calls, buttons, labels, disposed: () => disposed };
}

test('暂停重开保留原局退出记录，到新局准备时交还原局 ID', () => {
    const { page, calls } = fixture();
    page.accept({ round: oldRound, result: { outcome: 2 } });
    assert.equal(page.running, false);
    assert.deepEqual(calls, []);
    page.update(1 / 60);
    assert.deepEqual(calls, []);
    page.update(1 / 60);
    assert.deepEqual(calls, [['startRestart', 'papa-chart', false, oldRound]]);
    assert.equal(page.running, true);
});

test('重开加载被返回或页面销毁时，释放待提交的原局', () => {
    for (const cancel of ['handleBack', 'onDestroy']) {
        const { page, calls, scene } = fixture();
        page.accept({ round: oldRound, result: { outcome: 2 } });
        assert.deepEqual(calls, []);
        scene[cancel]();
        assert.equal(page.pendingStart, undefined);
        assert.deepEqual(calls, [['close']]);
    }
});

test('从详情普通开始仍只调用普通 start', () => {
    const { page, calls } = fixture();
    page.running = false;
    page.prepare();
    page.update(1 / 60);
    page.update(1 / 60);
    assert.deepEqual(calls, [['start', 'papa-chart', false]]);
});

test('shell shutdown closes now; deferred onDestroy cannot close the next mode native round', () => {
    const { scene, calls } = fixture();
    scene.shutdown();
    assert.deepEqual(calls, [['close']]);
    scene.onDestroy();
    scene.update(1 / 60);
    assert.deepEqual(calls, [['close']]);
});

test('leaving ordinary prepare clears pending start even before any native round exists', () => {
    const { page, calls, scene } = fixture();
    page.running = false;
    page.prepare();
    scene.shutdown();
    assert.equal(page.pendingStart, undefined);
    page.update(1 / 60);
    page.update(1 / 60);
    assert.deepEqual(calls, []);
});

test('ordinary scene restores PaPa result layers and does not use friend rank as a score slot', () => {
    const page = fixture().scene.ui, labels = {}, buttons = new Map();
    const pictures = [], sprites = [];
    let retries = 0, selects = 0;
    page.selected = { title: '原曲', artist: '原作者', difficulty: 1 };
    page.layout = { text(_, __, key, value) { labels[key] = value; return {}; },
        picture(_, __, key) { pictures.push(key); }, rect() { return [0, 0, 1, 1]; },
        sprite(_, key, rect, image) { sprites.push({ key, image }); },
        button(_, __, key, callback) { buttons.set(key, callback); },
        caption() {} };
    page.coverRect = () => {};
    const result = new PapaResultView(page, { detail: () => ({ history: { best: 1850 } }) }, page.selected,
        () => { selects++; }, () => { retries++; });
    result.show({ outcome: 0, score: 1600, recordScore: 777, stars: 2, maxCombo: 4,
        amazing: 1, perfect: 2, great: 3, miss: 4, perfectAdded: 0, missReduced: 0, hitPercent: 80 });
    assert.equal(labels.Label10, undefined);
    assert.equal(labels.Label9, '1850');
    assert.equal(labels.Label14, '星动 · NORMAL');
    assert.deepEqual(pictures.slice(0, 8),
        ['Picture36', 'Picture28', 'Picture17', 'Picture18', 'Picture13', 'Picture14', 'Picture15', 'Picture16']);
    assert.ok(!pictures.includes('Picture2'));
    assert.deepEqual(page.page.starReveal, { stars: 2, ageUs: 0 });
    assert.deepEqual(sprites.map(({ key }) => key), ['PapaResultDigit:0',
        'PapaResultDigit:1', 'PapaResultDigit:2', 'PapaResultDigit:3']);
    assert.deepEqual(sprites.map(({ image }) => image),
        ['NewCommon_2:29', 'NewCommon_2:34', 'NewCommon_2:28', 'NewCommon_2:28']);
    buttons.get('btnOnceMore')();
    buttons.get('Button2')();
    assert.deepEqual([retries, selects], [1, 1]);
});

test('pause overlay is mounted once, applies the native offset and is released on resume', () => {
    const { page, calls, buttons, labels, disposed } = fixture();
    page.running = false;
    page.prepare();
    page.update(1 / 60);
    page.update(1 / 60);
    page.control('pause');
    buttons.get('PapaOffsetUp')();
    assert.equal(labels.PapaOffset.string, '+10ms');
    assert.equal(disposed(), 0);
    page.handleBack();
    assert.equal(disposed(), 1);
    assert.deepEqual(calls.slice(1), [['control', 2], ['adjustPausedOffset', 10], ['control', 3]]);
});

test('ordinary quit returns to the catalog and cannot close another mode on destruction', () => {
    const { scene, page, calls } = fixture();
    page.restartRequested = false;
    page.accept({ round: oldRound, result: { outcome: 2 } });
    assert.equal(scene.active, scene.catalog);
    scene.onDestroy();
    assert.deepEqual(calls, [['close']]);
});

test('shared mode catalog keeps the selected chart and scroll offset when leaving details', () => {
    const PapaCatalog = load('pages/papa-catalog', 'PapaCatalog', { ...host, GOLD: {}, DEBUG: true });
    const { scene, buttons } = fixture();
    const ui = scene.ui;
    let exits = 0, imports = 0;
    const plays = [];
    const chart = { id: 'local', available: true, difficulty: 1, rating: 6, title: '曲名', artist: '歌手' };
    Object.assign(ui, {
        menuExtra: 0, menuHeader: [0, 0, 960, 96], slice: sprite => sprite,
        effectArt: { clip: () => ({ paint() {} }) },
        textButton: () => assert.fail('shared modes must not expose standalone auto play'),
    });
    ui.source.control = () => ({ rect: [0, 0, 200, 80], image: 'frame', font: 20 });
    ui.source.text = () => ({});
    const catalog = new PapaCatalog(ui, {
        catalog: () => [], detail: id => {
            assert.equal(id, chart.id);
            return { history: { runs: 2, best: 100 }, seconds: 60, notes: 12 };
        },
    }, { status: () => imports++ }, true, () => exits++, (...args) => plays.push(args));
    catalog.loadCatalog();
    catalog.selected = chart;
    catalog.listOffset = 139;
    catalog.detail();
    buttons.get('PapaStart')();
    assert.deepEqual(plays, [[chart, false]]);
    catalog.handleBack();
    assert.equal(catalog.selected, chart);
    assert.equal(catalog.listOffset, 139);
    catalog.handleBack();
    assert.equal(exits, 1);
    assert.equal(imports, 0);
});

test('result preview closes before navigation, returning from history restores fully revealed stars', () => {
    const { scene, buttons, disposed } = fixture();
    const ui = scene.ui;
    let selections = 0;
    ui.layout.text = () => ({});
    ui.layout.hit = () => {};
    ui.recordPage = (_, __, back) => ui.reset('', back);
    const result = new PapaResultView(ui, { detail: () => ({ history: { best: null } }) },
        { title: '原曲', artist: '原作者', difficulty: 1 }, () => selections++, () => {});
    result.show({ outcome: 0, score: 100, recordScore: 100, stars: 1, maxCombo: 1,
        amazing: 1, perfect: 0, great: 0, miss: 0, perfectAdded: 0, missReduced: 0, hitPercent: 100 });
    buttons.get('Button3')();
    assert.equal(result.handleBack(), true);
    assert.equal(selections, 0);
    assert.equal(disposed(), 1);
    buttons.get('Button1')();
    result.handleBack();
    assert.deepEqual(ui.page.starReveal, { stars: 1, ageUs: 2340000 });
    result.handleBack();
    assert.equal(selections, 1);
});

test('星动入口、演奏和结算状态沿用原局号及本机保存回执', () => {
    const {page, scene} = fixture();
    page.opening = { kind: 'items' };
    page.frame = {phase:1,round:oldRound,score:0};
    assert.equal(scene.sceneState.phase,'items');
    page.opening = undefined;
    page.frame = {phase:2,round:oldRound,score:168};
    assert.equal(scene.sceneState.phase,'playing');
    page.accept({round:oldRound,recordState:'pending',result:{outcome:1,score:260,recordScore:255,stars:0}});
    assert.deepEqual(scene.sceneState, {phase:'result',chartId:'papa-chart',roundId:oldRound,recordState:'pending',score:260,outcome:1,automatic:false});
});
