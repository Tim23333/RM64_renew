import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { stripTypeScriptTypes } from 'node:module';
import { test } from 'node:test';
import { papaRecordMessage, papaResultPresentation } from '../assets/scripts/PapaResultPresentation.ts';

const source = readFileSync(new URL('../assets/scripts/PapaVerification.ts', import.meta.url), 'utf8');
const declaration = source.slice(source.indexOf('const { ccclass } = _decorator;'))
    .replace(/^@ccclass[^\n]*\n/m, '')
    .replace('export class PapaVerification', 'class PapaVerification');
const loadPage = new Function('_decorator', 'Component', 'Color', 'Label', 'console', 'papaRecordMessage', 'papaResultPresentation',
    'PapaEffects', 'papaResultStars',
    stripTypeScriptTypes(declaration, { mode: 'transform' }) + '\nreturn PapaVerification;');
const Page = loadPage({}, class {}, class {}, { HorizontalAlign: { LEFT: 0 } },
    { info() {} }, papaRecordMessage, papaResultPresentation, class { setStars() {} },
    (_, page, stars) => ageUs => { page.starReveal = { stars, ageUs }; });
const oldRound = '1796145080320';

function fixture() {
    const calls = [];
    const layer = { picture() {}, caption: () => ({}), button() {}, rect: () => [0, 0, 1, 1] };
    const page = Object.assign(Object.create(Page.prototype), {
        running: true, automatic: false, restartRequested: true,
        selected: { id: 'papa-chart', title: 'PaPa' }, source: layer, layout: layer,
        page: {},
        noteSprites: new Map(), feedbackSprites: new Map(),
        reset(_, back) { this.pendingStart = undefined; this.backAction = back; },
        header() {}, coverRect() {}, child() {}, label() {}, items() {},
        surfaceViewport: () => ({ canvas: { width: 960, height: 640 } }),
        detail() { this.reset(); },
        call(_, name, signature, ...args) {
            calls.push([name, ...args]);
            if (name === 'start' || name === 'startRestart') {
                return JSON.stringify({ value: { round: '1796145080330', entry: { role: { id: 0 } },
                    hud: { stars: 1, starPoints: 0 } } });
            }
        },
    });
    return { page, calls };
}

test('暂停重开保留原局退出记录，到新局准备时交还原局 ID', () => {
    const { page, calls } = fixture();
    page.accept(JSON.stringify({ round: oldRound, result: { outcome: 2 } }));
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
        const { page, calls } = fixture();
        page.accept(JSON.stringify({ round: oldRound, result: { outcome: 2 } }));
        if (cancel === 'onDestroy') page.layout = page.source = undefined;
        assert.deepEqual(calls, []);
        page[cancel]();
        assert.equal(page.pendingStart, undefined);
        assert.deepEqual(calls, [['close']]);
    }
});

test('从详情普通开始仍只调用普通 start', () => {
    const { page, calls } = fixture();
    page.running = false;
    page.prepare(false);
    page.update(1 / 60);
    page.update(1 / 60);
    assert.deepEqual(calls, [['start', 'papa-chart', false]]);
});

test('shell shutdown closes now; deferred onDestroy cannot close the next mode native round', () => {
    const { page, calls } = fixture();
    page.shutdown();
    assert.deepEqual(calls, [['close']]);
    page.layout = page.source = undefined;
    page.onDestroy();
    page.update(1 / 60);
    assert.deepEqual(calls, [['close']]);
});

test('leaving ordinary prepare clears pending start even before any native round exists', () => {
    const { page, calls } = fixture();
    page.running = false;
    page.prepare(false);
    page.shutdown();
    assert.equal(page.pendingStart, undefined);
    page.update(1 / 60);
    page.update(1 / 60);
    assert.deepEqual(calls, []);
});

test('ordinary scene restores PaPa result layers and does not use friend rank as a score slot', () => {
    const { page } = fixture(), labels = {}, buttons = new Map();
    const pictures = [], sprites = [];
    let retries = 0, selects = 0;
    page.selected = { title: '原曲', artist: '原作者', difficulty: 1 };
    page.layout = { text(_, __, key, value) { labels[key] = value; return {}; },
        picture(_, __, key) { pictures.push(key); }, rect() { return [0, 0, 1, 1]; },
        sprite(_, key, rect, image) { sprites.push({ key, image }); },
        button(_, __, key, callback) { buttons.set(key, callback); },
        caption() {} };
    page.coverRect = () => {};
    page.select = () => { selects++; };
    page.prepare = () => { retries++; };
    page.readDetail = () => ({ history: { best: 1850 } });
    page.result({ outcome: 0, score: 1600, recordScore: 777, stars: 2, maxCombo: 4,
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
