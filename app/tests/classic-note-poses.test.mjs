import assert from 'node:assert/strict';
import { test } from 'node:test';
import { classicNoteAlpha, projectClassicNotes } from '../assets/scripts/pages/classic-note-poses.ts';

const board = {
    keys: 4,
    lane(lane, y) {
        const depth = y / 558;
        const origin = [424, 453, 481, 510][lane];
        const left = origin + ([28, 260, 492, 723][lane] - origin) * depth;
        const width = 25 + (212 - 25) * depth;
        return { left, y, width, center: left + width / 2 };
    },
};
const sprite = (pose, id) => pose.sprites.find(sprite => sprite.id === id);
const center = ({ rect }) => [rect.x + rect.width / 2, rect.y + rect.height / 2];
const project = (notes, time) => projectClassicNotes(notes, time, 700_000, board);

test('新版调速沿用原版三次曲线，4/5/6K 都在原判定时刻到达判定线', () => {
    const stamp = 6_000_000;
    for (const keys of [4, 5, 6]) {
        const geometry = { keys, lane: board.lane };
        const tap = [1, stamp, 0, 0, 0, 0, -1, 2, 0, -1, -1];
        for (const period of [5_000_000, 1_250_000, 666_667, 250_000]) {
            const y = (time, custom = true) => center(sprite(projectClassicNotes([tap], time, period, geometry, custom), 'tap:1'))[1];
            assert.equal(y(stamp - period), 0);
            const u = (period - Math.floor(period / 2)) / period;
            assert.ok(Math.abs(y(stamp - Math.floor(period / 2)) - 558 * u * (3 + u * (3 + u)) / 7) < 1e-9);
            assert.equal(y(stamp), 558);
            assert.equal(y(stamp, false), 558);
            assert.ok(y(stamp + Math.floor(period / 32)) > 558);
            assert.equal(sprite(projectClassicNotes([tap], stamp - period - 1, period, geometry, true), 'tap:1'), undefined);
        }
    }
});

test('四档遮罩在设计坐标 Y 取样', () => {
    const ys = [0, 100, 213, 304, 427, 512, 558];
    assert.deepEqual(ys.map(y => classicNoteAlpha(0, y)), [255, 255, 255, 255, 255, 255, 255]);
    assert.deepEqual([100, 263, 427].map(y => classicNoteAlpha(1, y)), [0, 127, 255]);
    assert.deepEqual([213, 320, 427].map(y => classicNoteAlpha(2, y)), [255, 127, 0]);
    assert.deepEqual([96, 200, 304, 408, 512].map(y => classicNoteAlpha(3, y)), [0, 127, 255, 127, 0]);
});

test('跨越遮罩范围的折线依然使用统一色阶，横段、节点和长条身同步显隐', () => {
    const notes = [
        [1, 1_000_000, 160_000, 2, 1, 1, -1, 2, 0x62, -1, 2],
        [2, 1_160_000, 0, 1, 2, 1, 2, 2, 0x21, 1, 3],
        [3, 1_160_000, 100_000, 2, 3, 2, -1, 2, 0xa2, 2, -1],
        [4, 1_200_000, 0, 0, 0, 0, -1, 2, 0, -1, -1],
    ];
    const result = project(notes, 800_000);
    const tap = sprite(result, 'tap:4');
    assert.equal(tap.visibilityY, tap.rect.y + tap.rect.height);
    const leadY = center(sprite(result, 'hold-head:1'))[1];
    const bendY = center(sprite(result, 'joint:2'))[1];
    assert.ok(bendY < 213 && leadY > 213 && leadY < 304);
    assert.deepEqual(result.holds.map(hold => hold.noteId), [1, 2, 3]);
    const pieces = [...result.holds, ...result.sprites.filter(note => note.id !== 'tap:4')];
    for (const effect of [0, 1, 2, 3]) {
        const expected = classicNoteAlpha(effect, leadY);
        assert.ok(expected > 0 && (effect === 0 ? expected === 255 : expected < 255));
        assert.deepEqual(pieces.map(piece => classicNoteAlpha(effect, piece.visibilityY)), pieces.map(() => expected));
    }
    const after = project(notes.with(0, notes[0].with(7, 0)), 800_000);
    assert.deepEqual(after.holds.map(hold => hold.visibilityY), [558, 558, 558]);
});

test('独立 Hold 锁头、尾部推进和离屏沿用同一轨道投影', () => {
    const waiting = [1, 1_000_000, 400_000, 2, 0, 0, -1, 2, 0x02, -1, -1];
    const held = waiting.with(7, 0);
    const first = project([held], 1_000_000);
    const second = project([held], 1_200_000);
    const a = first.holds[0], b = second.holds[0];
    assert.deepEqual(a.head, { x: 134, y: 558, width: 60 });
    assert.deepEqual(a.head, b.head);
    assert.ok(a.tail.y < b.tail.y && b.tail.y < b.head.y);
    assert.deepEqual(center(sprite(first, 'hold-tail:1')), [a.tail.x, a.tail.y]);
    assert.equal(sprite(first, 'hold-tail:1').visibilityY, a.visibilityY);
    const passing = project([waiting], 1_100_000);
    assert.ok(passing.holds[0].head.y > 640);
    assert.equal(sprite(passing, 'hold-head:1'), undefined);
    assert.deepEqual(project([waiting.with(7, 1)], 1_700_000), { sprites: [], holds: [] });
});

test('已命中 Tap 当帧消隐，超时 Tap 继续下落至尾缘出屏', () => {
    const tap = [1, 1_000_000, 0, 0, 0, 0, -1, 2, 0, -1, -1, false, false];
    const hit = tap.with(7, 1).with(12, true);
    const miss = tap.with(7, 1);
    const pose = (note, time) => projectClassicNotes([note], time, 2_200_000, board);
    assert.ok(sprite(pose(tap, 1_000_000), 'tap:1'));
    assert.equal(sprite(pose(hit, 1_000_001), 'tap:1'), undefined);
    assert.equal(sprite(pose(hit, 1_201_000), 'tap:1'), undefined);
    const passed = sprite(pose(miss, 1_201_000), 'tap:1');
    assert.ok(center(passed)[1] > 640 && passed.rect.y < 640);
    assert.equal(sprite(pose(miss, 1_400_000), 'tap:1'), undefined);
});

test('普通长条和折线尾最后一判后同帧移除头、条身和尾帽', () => {
    const nextTap = [5, 1_550_000, 0, 0, 0, 3, -1, 2, 0, -1, -1, false, false, false];
    for (const note of [
        [4, 1_000_000, 450_000, 2, 0, 3, -1, 0, 0x02, -1, -1, false, false, false],
        [4, 1_000_000, 450_000, 2, 3, 3, -1, 0, 0xa2, 3, -1, false, false, false],
    ]) {
        const stamp = 1_385_000; // the last subdivision scored while the authored tail is still above the lock line
        const before = project([note, nextTap], stamp);
        assert.ok(sprite(before, note[4] ? 'joint:4' : 'hold-head:4'));
        assert.ok(sprite(before, 'hold-tail:4'));
        assert.deepEqual(before.holds.map(band => band.noteId), [4]);
        const completed = note.with(11, true); // the core can still be in held state on this snapshot
        for (const stage of [stamp, 1_460_000]) {
            const after = project([completed, nextTap], stage);
            assert.deepEqual(after.sprites.map(actor => actor.id), ['tap:5']);
            assert.deepEqual(after.holds, []);
        }
    }
});

test('灰色原帧跟随失误标记，已走前缀与自然完成仍直接消隐', () => {
    const hold = [0, 1_000_000, 700_000, 2, 0, 1, -1, 1, 2, -1, -1, false, false, false, true];
    for (const [keys, headFrame] of [[4, 25], [5, 44], [6, 61]]) {
        const pose = projectClassicNotes([hold], 1_050_000, 2_200_000, { ...board, keys });
        assert.equal(sprite(pose, 'hold-head:0').frame, `NoteBoard1:${headFrame}`);
        assert.equal(sprite(pose, 'hold-tail:0').frame, 'NoteBoard1:5');
        assert.equal(pose.holds[0].gray, true);
    }
    const fold = [1, 1_300_000, 0, 1, 3, 1, 2, 1, 0xa1, 0, -1, false, false, false, true];
    const chain = projectClassicNotes([hold.with(13, true), fold], 1_150_000, 2_200_000, board);
    assert.deepEqual(chain.sprites.map(note => [note.id, note.frame]), [
        ['joint:1', 'NoteBoard1:7'], ['slide-arrow:1', 'NoteBoard1:3'],
    ]);
    assert.equal(chain.holds[0].horizontal, true);
    assert.equal(chain.holds[0].gray, true);
    assert.deepEqual(project([hold.with(11, true)], 1_150_000), { sprites: [], holds: [] });
});

test('独立 Slide 横带和方向箭头共用同一纵坐标', () => {
    for (const [lane, target, frame, x] of [[0, 2, 2, 598], [3, 1, 0, 366]]) {
        const note = [1, 1_000_000, 0, 1, 0, lane, target, 2, 0x01, -1, -1];
        const pose = project([note], 1_000_000);
        const band = pose.holds[0];
        assert.equal(band.horizontal, true);
        assert.equal(band.head.y, 558);
        assert.equal(band.tail.y, 558);
        assert.equal(band.head.width, 60);
        assert.equal(band.tail.width, 60);
        const arrow = sprite(pose, 'slide-arrow:1');
        assert.equal(arrow.frame, `NoteBoard1:${frame}`);
        assert.deepEqual(center(arrow), [x, 558]);
        assert.deepEqual(project([note.with(7, 3)], 1_000_000), { sprites: [], holds: [] });
    }
});

test('复合 Hold 以实际后继为端点，同帧换段相接且中间不出独立尾帽', () => {
    const head = [18, 1_000_000, 0, 1, 1, 2, 3, 0, 0x61, -1, 19];
    const hold = [19, 1_000_000, 420_000, 2, 2, 3, -1, 0, 0x22, 18, 20];
    const turn = [20, 1_420_000, 0, 1, 2, 3, 2, 2, 0x21, 19, 21];
    const tail = [21, 1_420_000, 450_000, 2, 3, 2, -1, 2, 0xa2, 20, -1];
    const approaching = project([head, hold, turn, tail], 1_100_000);
    const link = approaching.holds.find(hold => hold.noteId === 19);
    assert.equal(link.successorId, 20);
    assert.deepEqual([link.tail.x, link.tail.y], center(sprite(approaching, 'joint:20')));
    assert.equal(sprite(approaching, 'joint:20').frame, 'NoteBoard1:6');
    assert.equal(sprite(approaching, 'hold-tail:19'), undefined);
    assert.equal(sprite(approaching, 'slide-arrow:20'), undefined);
    const horizon = project([head, hold], 1_100_000);
    assert.equal(horizon.holds.find(hold => hold.noteId === 19).tail.y, 0);
    const before = project([hold, turn, tail], 1_420_000);
    const after = project([hold, turn.with(7, 0), tail.with(7, 0)], 1_420_000);
    assert.deepEqual(center(sprite(before, 'joint:20')), center(sprite(after, 'joint:20')));
    assert.deepEqual(before.holds.find(hold => hold.noteId === 20), after.holds.find(hold => hold.noteId === 20));
    assert.deepEqual(center(sprite(before, 'joint:21')), center(sprite(after, 'joint:21')));
});

test('原版教学 1450ms 档的双折横段几何及隐藏后继的连接坐标', () => {
    const notes = [
        [18, 42_000_000, 0, 1, 1, 2, 3, 0, 0x61, -1, 19],
        [19, 42_000_000, 2_000_000, 2, 2, 3, -1, 0, 0x22, 18, 20],
        [20, 44_000_000, 0, 1, 2, 3, 2, 0, 0x21, 19, 21],
        [21, 44_000_000, 2_000_000, 2, 3, 2, -1, 0, 0xa2, 20, -1],
    ];
    // ARM32 sample used secondaryClock=45500ms, so chartUs is 44050000 at this travel setting.
    const pose = projectClassicNotes(notes, 44_050_000, 1_450_000, board);
    for (const id of [18, 20]) {
        const band = pose.holds.find(hold => hold.noteId === id);
        assert.equal(band.horizontal, true);
        assert.deepEqual(band.head, { x: 598, y: 558, width: 60 });
        assert.deepEqual(band.tail, { x: 829, y: 558, width: 60 });
    }

    const hold = [5, 42_000_000, 2_000_000, 2, 1, 3, -1, 1, 0x62, -1, 6];
    const hidden = [6, 44_000_000, 0, 1, 3, 3, 2, 3, 0xa1, 5, -1];
    const linked = projectClassicNotes([hold, hidden], 44_000_000, 1_450_000, board);
    assert.equal(sprite(linked, 'joint:6'), undefined);
    assert.deepEqual([linked.holds[0].tail.x, linked.holds[0].tail.y], [829, 558]);
});

test('同帧切换 4→3→4 后只绘制剩余折线，保留目的轨和未来终点', () => {
    const notes = [
        [0, 1_000_000, 250_000, 2, 1, 3, -1, 0, 0x62, -1, 1, false, false, false],
        [1, 1_250_000, 0, 1, 2, 3, 2, 2, 0x21, 0, 2, false, false, false],
        [2, 1_250_000, 250_000, 2, 2, 2, -1, 2, 0x22, 1, 3, false, false, false],
        [3, 1_500_000, 0, 1, 2, 2, 3, 2, 0x21, 2, 4, false, false, false],
        [4, 1_500_000, 375_000, 2, 3, 3, -1, 2, 0xa2, 3, -1, false, false, false],
    ];
    const consumed = (through, successor) => notes.map(note => note[0] <= through
        ? note.with(7, 0).with(13, true) : note[0] === successor ? note.with(7, 0) : note);
    const before = project(notes, 1_250_000);
    assert.ok(sprite(before, 'hold-head:0'));
    assert.ok(before.holds.some(band => band.noteId === 1 && band.horizontal));

    const onThree = project(consumed(1, 2), 1_250_000);
    assert.deepEqual(onThree.holds.map(band => band.noteId), [2, 3, 4]);
    assert.equal(sprite(onThree, 'hold-head:0'), undefined);
    assert.equal(sprite(onThree, 'joint:1'), undefined);
    assert.deepEqual(center(sprite(onThree, 'joint:2')), [598, 558]);
    const forward = onThree.holds.find(band => band.noteId === 2);
    assert.deepEqual([forward.tail.x, forward.tail.y], center(sprite(onThree, 'joint:3')));

    const onFour = project(consumed(3, 4), 1_500_000);
    assert.deepEqual(onFour.holds.map(band => band.noteId), [4]);
    assert.deepEqual(onFour.sprites.map(actor => actor.id), ['joint:4', 'hold-tail:4']);
    assert.deepEqual(center(sprite(onFour, 'joint:4')), [829, 558]);
});

test('同刻滑键写在长条尾段之后时，尾段仍跟随滑键位置，原始顺序不变', () => {
    const tail = [7, 1_000_000, 400_000, 2, 3, 2, -1, 2, 0xa2, 8, -1];
    const head = [8, 1_000_000, 0, 1, 1, 1, 2, 0, 0x61, -1, 7];
    const notes = Object.freeze([tail, head]);
    const pose = project(notes, 960_000);
    assert.equal(center(sprite(pose, 'joint:7'))[1], 558);
    assert.equal(pose.holds.find(hold => hold.noteId === 7).head.y, 558);
    assert.equal(notes[0].at(0), 7);
    assert.ok(sprite(project([tail], 960_000), 'joint:7'));
});
