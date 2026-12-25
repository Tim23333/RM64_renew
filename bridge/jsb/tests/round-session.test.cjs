const assert = require('node:assert/strict');
const test = require('node:test');
const { RoundSession, classicRoundPort } = require('../../../app/assets/scripts/pages/round-session.ts');

const entry = { chartId: 'target-4k-ez' };

function fixture() {
    const calls = [];
    let roundId = 0;
    let receipt = 0;
    let state = 'loading';
    const packet = state => ({ roundId, receipt: ++receipt, state, recordState: 'none', core: null });
    const port = {
        prepare() { ++roundId; receipt = 0; state = 'loading'; return packet(state); },
        poll() { return packet(state); },
        confirmEntry(id, entry) {
            assert.equal(id, roundId);
            calls.push(entry);
            state = 'confirming';
            return packet(state);
        },
        control(id, action) {
            assert.equal(id, roundId);
            calls.push(action);
            state = { start: 'playing', resume: 'playing', resumeCue: 'paused',
                quit: 'quit', close: 'closed' }[action];
            return packet(state);
        },
    };
    return { session: new RoundSession(port), calls, next: value => (state = value, packet(value)) };
}

test('only pause resume uses the countdown and old loading receipts are rejected', () => {
    const { session, calls, next } = fixture();
    const loading = session.prepare(entry);
    session.accept(next('ready'));
    assert.equal(session.accept(loading), false);
    assert.throws(() => session.beginResumeCountdown(2000));
    session.accept(next('paused'));
    session.beginResumeCountdown(2000);
    assert.equal(session.updateCountdown(1000).state, 'paused');
    assert.equal(session.updateCountdown(1000).state, 'playing');
    assert.equal(session.updateCountdown(1000).state, 'playing');
    assert.deepEqual(calls, ['resumeCue', 'resume']);
});

test('a prepared chart waits for a confirmed role and item selection', () => {
    const { session, calls, next } = fixture();
    const opening = session.prepare(entry);
    const selection = { itemIds: [] };
    assert.throws(() => session.confirmEntry(selection));
    const choosing = next('entry');
    session.accept(choosing);
    assert.equal(session.confirmEntry(selection).state, 'confirming');
    assert.throws(() => session.beginResumeCountdown(2000));
    assert.equal(session.accept(choosing), false);
    assert.equal(session.current.roundId, opening.roundId);
    session.accept({ ...next('ready'), selectedRole: { id: 1017, name: '梦游少女', level: 999 } });
    assert.equal(session.current.selectedRole.id, 1017);
    assert.deepEqual(calls, [selection]);
});

test('cancel and restart reject late readiness and a failed load never starts', () => {
    const { session, calls, next } = fixture();
    session.prepare(entry);
    const ready = next('ready');
    session.accept(ready);
    session.command('quit');
    assert.equal(session.remainingCountdownMs, undefined);
    session.close();
    session.prepare(entry);
    assert.equal(session.accept(ready), false);
    session.accept(next('failed'));
    assert.throws(() => session.beginResumeCountdown(2000));
    assert.deepEqual(calls, ['quit', 'close']);
});

test('same stage time cannot restore a stale pause or overwrite a saved result', () => {
    const { session, next } = fixture();
    const opening = session.prepare(entry);
    const core = { roundId: opening.roundId, generation: 2, hostUs: 1000000 };
    const pausing = { ...next('pausing'), core };
    const paused = { ...next('paused'), core };
    assert.equal(session.accept(pausing), true);
    assert.equal(session.accept(paused), true);
    assert.equal(session.accept(pausing), false);
    const staleGeneration = { ...next('playing'), core: { ...core, generation: 1 } };
    assert.equal(session.accept(staleGeneration), false);
    const saving = { ...next('result'), core, recordState: 'saving' };
    const saved = { ...next('result'), core, recordState: 'saved' };
    assert.equal(session.accept(saving), true);
    assert.equal(session.accept(saved), true);
    assert.equal(session.accept(saving), false);
    assert.equal(session.current, saved);
});

test('reflection preserves the long round identifier and the surface bounds', () => {
    const observed = [];
    const port = classicRoundPort((...args) => { observed.push(args); return '{}'; });
    port.prepare(entry);
    port.confirmEntry(1782445563017, { itemIds: [2] });
    port.roles();
    port.setRole(1017);
    port.board(1782445563017, { left: 0, top: 0.3, right: 1, bottom: 1,
        pause: { left: 0.9, top: 0.02, right: 1, bottom: 0.12 },
        st: { left: 0.1, top: 0.2, right: 0.3, bottom: 0.7 } });
    port.setJudgeOffset(1782445563017, -10);
    assert.deepEqual(observed, [
        ['com/cocos/game/Rm64ClassicRound', 'prepare', '(Ljava/lang/String;)Ljava/lang/String;', entry.chartId],
        ['com/cocos/game/Rm64ClassicRound', 'confirmEntry', '(JLjava/lang/String;Z)Ljava/lang/String;', 1782445563017, '[2]', true],
        ['com/cocos/game/Rm64ClassicRound', 'classicRoles', '()Ljava/lang/String;'],
        ['com/cocos/game/Rm64ClassicRound', 'setClassicRole', '(I)Ljava/lang/String;', 1017],
        ['com/cocos/game/Rm64ClassicRound', 'board', '(JFFFFFFFFFFFF)Ljava/lang/String;',
            1782445563017, 0, 0.3, 1, 1, 0.9, 0.02, 1, 0.12, 0.1, 0.2, 0.3, 0.7],
        ['com/cocos/game/Rm64ClassicRound', 'setJudgeOffset', '(JI)Ljava/lang/String;', 1782445563017, -10],
    ]);
});

test('reflection round options preserve the persisted enum and mirror values', () => {
    const observed = [];
    const effects = { superTime: 1, gameEffect: 3, mirror: true };
    const confirmed = { ...effects, judgeOffsetMs: 0 };
    const port = classicRoundPort((...args) => { observed.push(args); return JSON.stringify(confirmed); });
    assert.deepEqual(port.classicOptions(), confirmed);
    assert.deepEqual(port.setClassicOptions(effects), confirmed);
    assert.deepEqual(observed, [
        ['com/cocos/game/Rm64ClassicRound', 'classicOptions', '()Ljava/lang/String;'],
        ['com/cocos/game/Rm64ClassicRound', 'setClassicOptions', '(IIZ)Ljava/lang/String;', 1, 3, true],
    ]);
});
