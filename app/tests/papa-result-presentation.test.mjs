import assert from 'node:assert/strict';
import { test } from 'node:test';
import { papaRecordMessage, papaResultPresentation } from '../assets/scripts/PapaResultPresentation.ts';

const result = Object.freeze({ outcome: 0, recordScore: 777, score: 1600, amazing: 3, perfect: 4,
    great: 5, miss: 6, maxCombo: 8, stars: 3, hitPercent: 87.5, perfectAdded: 2, missReduced: 1 });

test('result display uses the native display score, exact labels and selected difficulty without changing the packet', () => {
    const chart = Object.freeze({ title: '同一首歌', difficulty: 2 });
    const snapshot = papaResultPresentation(chart, result);
    assert.equal(snapshot.score, '1600');
    assert.deepEqual(snapshot.labels, { PaPaComboTxt: '8', Label6: '3',
        Label3: '4', Label4: '5', Label5: '6' });
    assert.equal(snapshot.mode, '星动 · HARD');
    assert.equal(snapshot.preview, '同一首歌\n星动 · HARD · 1600 分');
    assert.equal(snapshot.roleEffects, 'Perfect +2    Miss -1');
    assert.equal(snapshot.hitPercent, '音符击中 87.5%');
    assert.equal(result.recordScore, 777);
    assert.deepEqual(snapshot.stars, [true, true, true, false, false]);
});

test('zero result and all five stars preserve existing presentation boundaries', () => {
    for (const difficulty of [0, 1, 2]) {
        const snapshot = papaResultPresentation({ title: '', difficulty },
            { ...result, score: 0, stars: 0, perfectAdded: 0, missReduced: 0 });
        assert.equal(snapshot.difficulty, ['EASY', 'NORMAL', 'HARD'][difficulty]);
        assert.equal(snapshot.score, '0');
        assert.equal(snapshot.roleEffects, undefined);
        assert.deepEqual(snapshot.stars, [false, false, false, false, false]);
    }
    assert.deepEqual(papaResultPresentation({ title: '', difficulty: 0 }, { ...result, stars: 5 }).stars,
        [true, true, true, true, true]);
});

test('the result badge follows PaPa natural score summary', () => {
    const badge = (great, miss) => papaResultPresentation({ title: '', difficulty: 0 },
        { ...result, great, miss }).badge;
    assert.equal(badge(0, 0), 'Picture81');
    assert.equal(badge(2, 0), 'Picture82');
    assert.equal(badge(0, 1), undefined);
});

test('save status is presentation only: only pending, failed and deleted produce their existing warning', () => {
    assert.equal(papaRecordMessage('pending'), '成绩已保留，曲库可写后恢复');
    assert.equal(papaRecordMessage('failed'), '本局成绩写入失败');
    assert.equal(papaRecordMessage('deleted'), '曲库已有删除标记');
    for (const state of [undefined, 'saved', 'restart', 'verification']) assert.equal(papaRecordMessage(state), undefined);
});
