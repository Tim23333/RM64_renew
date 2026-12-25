import assert from 'node:assert/strict';
import { test } from 'node:test';
import { createViewport, NO_INSETS } from '../assets/shell/ShellLayout.ts';
import { classicBoard, classicBoardBounds, classicFeedbackRects, classicGameplayPortrait, classicPauseRect, classicSuperTimeRect, DEFAULT_CLASSIC_PANEL, DEFAULT_STAGE_LAYERS } from
    '../assets/scripts/pages/classic-panel-layout.ts';
import { classicRoundPort } from '../assets/scripts/pages/round-session.ts';

const close = (a, b) => assert.ok(Math.abs(a - b) <= 1e-10, `${a} != ${b}`);

test('Classic feedback projects the Android best Perfect entry samples with an unscaled digit rise', () => {
    for (const [width, height, insets] of [
        [960, 640, NO_INSETS], [3008, 1880, NO_INSETS],
        [2608, 1200, { left: 180, top: 75, right: 74, bottom: 28 }],
    ]) {
        const viewport = createViewport(width, height, insets);
        const { x, y, width: w, height: h } = viewport.safe;
        for (const [age, left, top, comboY] of [[0, 391, 153, 262], [75, 347, 145, 234], [149, 303, 137, 205]]) {
            const best = classicFeedbackRects(viewport, DEFAULT_CLASSIC_PANEL, age, 295, 55, 2, true);
            close((best.judgement.x - x) * 960 / w, left);
            close((best.judgement.y - y) * 640 / h, top);
            close((best.combo.x - x) * 960 / w, 428);
            close((best.combo.y - y) * 640 / h, comboY);
            close(best.combo.width * 960 / w, 104);
            close(best.combo.height * 640 / h, 61);
        }
        const regular = classicFeedbackRects(viewport, DEFAULT_CLASSIC_PANEL, 149, 252, 53, 3, false);
        close((regular.combo.x - x) * 960 / w, 402);
        close((regular.combo.y - y) * 640 / h, 192);
    }
});

for (const [name, width, height, safe] of [
    ['KPad', 3008, 1880, { left: 180, top: 110, right: 96, bottom: 48 }],
    ['phone', 2608, 1200, { left: 180, top: 75, right: 74, bottom: 28 }],
]) {
    test(`${name} panel starts at the physical top; settings adjust only its width and lower edge`, () => {
        for (const insets of [NO_INSETS, safe]) {
            const frame = createViewport(width, height, insets);
            const portrait = classicGameplayPortrait(frame, DEFAULT_CLASSIC_PANEL);
            close(portrait.width / frame.safe.width, 250 / 960);
            close(portrait.height / frame.safe.height, 370 / 640);
            close((portrait.x - frame.safe.x) / frame.safe.width, -20 / 960);
            close((portrait.y - frame.safe.y) / frame.safe.height, 120 / 640);
            const viewport = createViewport(width, height, insets);
            const initial = classicBoard(viewport, DEFAULT_CLASSIC_PANEL);
            close(initial.x, 0);
            close(initial.y, 0);
            close(initial.width, viewport.canvas.width);
            close(initial.height, viewport.canvas.height);
            for (const widthPercent of [50, 73, 100]) {
                for (const verticalOffsetPercent of [-5, 0, 5]) {
                    const panel = { ...DEFAULT_CLASSIC_PANEL, widthPercent, verticalOffsetPercent };
                    assert.deepEqual(classicGameplayPortrait(viewport, panel), portrait);
                    const rect = classicBoard(viewport, panel);
                    const bounds = classicBoardBounds(viewport, panel);
                    close(rect.x + rect.width / 2, viewport.canvas.width / 2);
                    close(rect.width, initial.width * widthPercent / 100);
                    close(rect.y, 0);
                    close(bounds.top, 0);
                    close((rect.height - initial.height) * viewport.scale, height * verticalOffsetPercent / 100);
                    close(bounds.bottom, (rect.y + rect.height) / viewport.canvas.height);
                    assert.deepEqual(bounds.pause, classicBoardBounds(viewport, DEFAULT_CLASSIC_PANEL).pause);
                }
            }
            const pause = classicPauseRect(viewport);
            const bounds = classicBoardBounds(viewport, DEFAULT_CLASSIC_PANEL).pause;
            close(bounds.left * width, pause.x * viewport.scale);
            close(bounds.top * height, pause.y * viewport.scale);
            close(bounds.right * width, (pause.x + pause.width) * viewport.scale);
            close(bounds.bottom * height, (pause.y + pause.height) * viewport.scale);
        }
    });
}

test('panel reflection returns authority and board sends all three rectangles in View coordinates', () => {
    const value = { ...DEFAULT_CLASSIC_PANEL, widthPercent: 73, verticalOffsetPercent: -2 };
    const calls = [];
    const port = classicRoundPort((owner, method, signature, ...args) => {
        calls.push([owner, method, signature, ...args]);
        return JSON.stringify(method === 'board' ? { roundId: 11, panel: value } : value);
    });
    assert.deepEqual(port.panelSettings(), value);
    assert.deepEqual(port.setStageSettings(value), value);
    const board = classicBoardBounds(createViewport(2608, 1200, NO_INSETS), value);
    assert.deepEqual(port.board(11, board).panel, value);
    const owner = 'com/cocos/game/Rm64ClassicRound';
    assert.deepEqual(calls, [
        [owner, 'classicPanelSettings', '()Ljava/lang/String;'],
        [owner, 'setClassicStageSettings', '(Ljava/lang/String;)Ljava/lang/String;', JSON.stringify(value)],
        [owner, 'board', '(JFFFFFFFFFFFF)Ljava/lang/String;', 11, board.left, board.top, board.right, board.bottom,
            board.pause.left, board.pause.top, board.pause.right, board.pause.bottom,
            board.st.left, board.st.top, board.st.right, board.st.bottom],
    ]);
});

test('stage transforms use the canvas for movement and isolate all independently editable actors', () => {
    for (const [width, height] of [[3008, 1880], [2608, 1200]]) {
        const view = createViewport(width, height, { left: 180, top: 75, right: 74, bottom: 28 });
        const zero = classicBoardBounds(view, DEFAULT_CLASSIC_PANEL);
        const panel = { ...DEFAULT_CLASSIC_PANEL, layers: { ...DEFAULT_STAGE_LAYERS,
            board: { x: -121, y: 47, size: 10, opacity: 36 },
            role: { x: -200, y: 65, size: 300, opacity: 0 },
        } };
        const moved = classicBoardBounds(view, panel);
        close(moved.right - moved.left, .1);
        close((moved.right + moved.left) / 2, -.71);
        close((moved.bottom + moved.top) / 2, .97);
        assert.ok(moved.right < 0);
        assert.deepEqual(moved.pause, zero.pause);
        assert.deepEqual(moved.st, zero.st);
        for (const size of [10, 100, 1000]) {
            const changed = { ...panel, layers: { ...panel.layers,
                st: { x: 8, y: -13, size, opacity: 50 },
                pause: { x: 17, y: -5, size, opacity: 100 },
            } };
            const bounds = classicBoardBounds(view, changed);
            const st = classicSuperTimeRect(view, changed);
            close(bounds.st.left, st.x / view.canvas.width);
            close(bounds.st.bottom, (st.y + st.height) / view.canvas.height);
            close(bounds.st.right - bounds.st.left, (zero.st.right - zero.st.left) * size / 100);
            close((bounds.st.left + bounds.st.right - zero.st.left - zero.st.right) / 2, .08);
            close((bounds.pause.left + bounds.pause.right - zero.pause.left - zero.pause.right) / 2, .17);
            close(bounds.left, moved.left);
        }
    }
});
