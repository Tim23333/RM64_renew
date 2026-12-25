import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { stripTypeScriptTypes } from 'node:module';
import { test } from 'node:test';

const read = file => readFileSync(new URL('../assets/' + file, import.meta.url), 'utf8');
const { frames } = JSON.parse(read('resources/papa-pages/layout.json'));
const code = read('scripts/pages/papa-play-view.ts').replace(/^import .*;$/gm, '');
const host = 'class UITransform {} class Color { constructor(r,g,b,a) { this.a=a; } }\n';
const { PapaPlayView } = await import('data:text/javascript;base64,' +
    Buffer.from(host + stripTypeScriptTypes(code, { mode: 'transform' })).toString('base64'));

function board() {
    const source = {
        sprite() {
            const node = {
                setPosition(x, y) { this.x = x + 480; this.y = 320 - y; },
                getComponent() { return this; },
                setContentSize(w, h) { this.w = w; this.h = h; },
                removeFromParent() {}, destroy() {},
            };
            return { node };
        },
        setPicture(sprite, key) {
            const [, , width, height] = frames[key];
            sprite.spriteFrame = { rect: { width, height } };
        },
    };
    return Object.assign(Object.create(PapaPlayView.prototype), {
        ui: { source }, feedbackSprites: new Map(), noteSprites: new Map(),
        hud: {}, lifeCells: [], starCells: [], middle: {}, port: { notes: () => [] },
        effects: { setStars() {}, hit() {}, paint() {} },
    });
}

function draw(view, time, offsetMs, feedback = []) {
    const f = { stage: time + offsetMs, offsetMs, updated: 1, hud: {}, feedback };
    view.accept(f);
    view.paint(f);
    const actor = view.feedbackSprites.get(11);
    if (!actor) return [];
    return [actor.label, ...actor.digits.filter(d => d.node.active)].map(({ node, color }) =>
        [node.x, node.y, node.w, node.h, color.a]);
}

test('PaPa delay edits preserve grade and combo spacing and animation age', () => {
    for (const grade of [0, 1, 2, 3]) for (const combo of [1, 12, 123, 4810]) {
        const view = board();
        const hit = { noteId: 11, grade, comboBefore: combo - 1, x: 353, y: 260 };
        draw(view, 1000, 30, [hit]);
        for (const age of [1, 16, 175, 349, 350, 480, 599]) {
            const expected = draw(view, 1000 + age, 30);
            const [label, ...digits] = expected;
            assert.equal(digits.length, grade === 3 ? 0 : String(combo).length);
            for (const digit of digits) {
                assert.ok(label[1] + label[3] / 2 < digit[1] - digit[3] / 2);
                assert.equal(label[4], digit[4]);
            }
            for (const offset of [40, 50, 60, 70, 200, -200, -10, 0, 30]) {
                assert.deepEqual(draw(view, 1000 + age, offset), expected);
            }
        }
        assert.deepEqual(draw(view, 1601, -200), []);
    }
});

test('PaPa hold rebind reuses digits and hides them on miss', () => {
    const view = board();
    const hit = { noteId: 11, grade: 2, comboBefore: 1233, x: 400, y: 92 };
    draw(view, 0, -70, [hit]);
    const [label, ...digits] = draw(view, 349, -70);
    assert.ok(label[1] - label[3] / 2 >= 0);
    assert.equal(digits.length, 4);
    assert.equal(draw(view, 400, 20, [{ ...hit, comboBefore: 0 }]).length, 2);
    assert.equal(draw(view, 500, 0, [{ ...hit, grade: 3 }]).length, 1);
});
