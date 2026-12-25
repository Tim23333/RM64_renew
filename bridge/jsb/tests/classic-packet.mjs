import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { projectClassicNotes } from '../../../app/assets/scripts/pages/classic-note-poses.ts';

const [initial, played, firstReceipt, nextReceipt] = JSON.parse(readFileSync(process.argv[2], 'utf8'));
for (const [native, receipt] of [[initial, firstReceipt], [played, nextReceipt]]) {
    assert.equal(receipt.error, 'test \n"notes":[');
    assert.equal(receipt.roundId, Number(native.roundId));
    assert.deepEqual(receipt.core, { ...native, roundId: receipt.roundId, songProgress: { visible: true } });
}
assert.equal(initial.roundId, '9007199254740993');
assert.equal(played.roundId, initial.roundId);
assert.deepEqual(initial.notes, [
    [0, 1000000, 250000, 2, 1, 0, -1, 2, 0x62, -1, 2, false, false, false, false],
    [1, 1100000, 0, 0, 0, 3, -1, 2, 0, -1, -1, false, false, false, false],
    [2, 1250000, 0, 1, 3, 0, 1, 2, 0xa1, 0, -1, false, false, false, false],
]);
const board = { keys: 4, lane: lane => ({ center: 120 + lane * 240, width: 200 }) };
const { holds, sprites } = projectClassicNotes(initial.notes, 900000, 700000, board);
assert.ok(holds.some(hold => hold.noteId === 0 && hold.successorId === 2));
assert.ok(sprites.some(sprite => sprite.id === 'tap:1'));
assert.equal(played.notes[1][12], true);
const tap = played.events.find(event => event[2] === 1);
assert.equal(tap.length, 17);
assert.deepEqual([tap[8], tap[9], tap[13], tap[15], tap[16]], [3, 17, 1100000, 0, 3]);
console.log('PASS JNI note layout, linked projection and tap event');
