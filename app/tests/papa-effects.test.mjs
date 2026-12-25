import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { stripTypeScriptTypes } from 'node:module';
import { test } from 'node:test';

const source = readFileSync(new URL('../assets/scripts/PapaEffects.ts', import.meta.url), 'utf8');
const model = JSON.parse(readFileSync(new URL('../assets/resources/papa-effects/layout.json', import.meta.url), 'utf8'));

class Node {
    children = [];
    constructor(name) { this.name = name; }
    setParent(parent) { parent.children.push(this); }
    setPosition(x, y) { this.center = [x, y]; }
    setScale() {}
    setSiblingIndex() {}
    destroy() { this.destroyed = true; }
}

const load = new Function('Node', stripTypeScriptTypes(source.slice(source.indexOf('type Art'))
    .replaceAll('export ', ''), { mode: 'transform' }) + '\nreturn { PapaEffects, papaResultStars };');
const { PapaEffects, papaResultStars } = load(Node);

function fixture() {
    const art = { clip(parent, name, point, options) {
        const root = new Node(name);
        root.setParent(parent);
        return { root, options, paint(age) { root.age = age; } };
    } };
    const feedback = new Node('feedback'), board = new Node('board');
    const effects = new PapaEffects(art, feedback, board, [[1, 2], [3, 4], [5, 6], [7, 8], [9, 10]]);
    return { art, board, feedback, effects };
}

test('星动命中光分配按音符 ID，长条在严格超过 150ms 时才重播', () => {
    const { effects, feedback } = fixture();
    const actor = { noteId: 10, x: 50, y: 60, hit: { uid: 60, scale: 1.25, rotation: 0, repeatAfterMs: 150 } };
    effects.hit(actor, 1000);
    effects.hit({ ...actor, noteId: 11, hit: null }, 1000);
    const [clip] = feedback.children[0].children;
    assert.equal(feedback.children[0].children.length, 1);
    assert.equal(clip.name, 'hit_60');
    effects.advance(150);
    effects.hit({ ...actor, x: 77 }, 1150);
    effects.paint(1150);
    assert.deepEqual(clip.center, [77, -60]);
    assert.equal(clip.age, 150000);
    effects.advance(1);
    effects.hit(actor, 1151);
    effects.paint(1151);
    assert.equal(clip.age, 0);
    effects.advance(480);
    effects.paint(1151);
    assert.equal(clip.age, 480000);
    assert.equal(clip.destroyed, undefined);
    effects.paint(1652);
    assert.equal(clip.destroyed, true);
});

test('初始星数直接显示，临界提醒跟随下一颗，升星后撤提醒', () => {
    const { effects, board } = fixture();
    const [ready, base, flare] = board.children[0].children;
    effects.setStars(3, 72, false);
    effects.paint(100);
    assert.equal(base.age, -1);
    effects.setStars(3, 105, true);
    effects.paint(200);
    assert.deepEqual(ready.center, [7, -8]);
    assert.equal(ready.age, 0);
    effects.advance(30);
    effects.setStars(3, 106, true);
    effects.paint(230);
    assert.equal(ready.age, 30000);
    effects.setStars(4, 108, true);
    effects.paint(240);
    assert.equal(ready.age, -1);
    assert.deepEqual(flare.center, [7, -8]);
    assert.equal(flare.age, 0);
});

test('全连用四片原版时长，结算只起播实际获得的星数', () => {
    const { art, effects, board } = fixture();
    const notice = board.children[1];
    effects.setNotice(true);
    effects.advance(2730);
    effects.setNotice(true);
    effects.paint(0);
    assert.deepEqual(notice.children.map(clip => clip.age), [2730000, 2730000, 2730000, 2730000]);
    assert.deepEqual(notice.children.map(clip => model.clips[clip.name].endTick), [91, 73, 91, 91]);
    effects.setNotice(false);
    effects.paint(0);
    assert.ok(notice.children.every(clip => clip.age < 0));
    papaResultStars(art, board, 2)(600000);
    assert.deepEqual(board.children[2].children.map(clip => clip.name),
        ['eff_finish_02', 'eff_finish_02_add', 'eff_finish_01', 'eff_finish_01_add']);
    assert.ok(board.children[2].children.every(clip => clip.age === 600000));
});
