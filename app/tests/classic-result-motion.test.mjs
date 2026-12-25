import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';

const model = JSON.parse(readFileSync(new URL('../assets/resources/classic-result-motion/layout.json', import.meta.url), 'utf8'));

// Fixed Android 1.8.4 Summarize: final authored Trans and zero-based NewCommon_2 frames.
const grades = [
    ['D', 40, 202, 238], ['C', 39, 202, 238], ['B', 38, 202, 238], ['A', 37, 202, 238],
    ['S', 41, 220, 231], ['SS', 42, 185, 228], ['SSS', 43, 185, 227],
];

test('every settled result grade keeps the authored top-left after pivot-origin conversion', () => {
    for (const [grade, frameNumber, x, y] of grades) {
        const clip = model.clips[grade];
        const key = clip.layers.find(layer => layer.name === grade).keys.at(-1);
        assert.equal(key.tick, 9, grade);
        assert.equal(key.frame, `NewCommon_2:${frameNumber}`, grade);
        assert.deepEqual(key.scale, [1, 1], grade);
        assert.equal(key.angle, 0, grade);
        const { offset } = model.frames[key.frame];
        assert.deepEqual(key.trans.map((v, axis) => v + offset[axis] - key.pivot[axis]), [x, y], grade);
    }
});

test('continuous result lights and one-shot result flashes retain their distinct cadence', () => {
    for (const [name, ticks] of [['ResultBackgroundFlow', 72], ['ResultFrameLights', 15], ['ResultHeaderLight', 23],
        ['ResultLowerLight', 41], ['ResultSharePulse', 56]]) {
        const clip = model.clips[name];
        assert.equal(clip.loop, true, name);
        assert.equal(clip.loopStartTick, 0, name);
        assert.equal(clip.endTick, ticks, name);
        for (const layer of clip.layers) {
            assert.ok(layer.keys.every(key => key.tick < ticks && model.frames[key.frame]), layer.name);
            assert.ok(new Set(layer.keys.map(key => key.alpha)).size > 1, layer.name);
        }
    }
    for (const name of ['particle', 'light for A', 'light for S', 'light for SSS', 'ResultNewRecord']) {
        assert.equal(model.clips[name].loop, false, name);
    }
});
