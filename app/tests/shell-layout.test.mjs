import assert from 'node:assert/strict';
import { test } from 'node:test';
import { createViewport, fitSafeFrame, NO_INSETS, withSafeArea } from '../assets/shell/ShellLayout.ts';
import { hitControl, layoutShell, localPoint, screenRect } from './fixtures/ShellFixtureLayout.ts';
import { projectOnlineCatalog } from '../assets/scripts/pages/online-layout.ts';

const enabled = {
    'classic-4': true, 'classic-5': true, 'classic-6': true, papa: true, weekly: false, online: true,
};
const states = [
    { page: 'startup', startup: 'preparing' },
    { page: 'startup', startup: 'failed', detail: 'Read failed' },
    { page: 'startup', startup: 'empty' },
    { page: 'lobby', profile: { name: 'A', level: 4 } },
    { page: 'modes', enabled },
];

function near(actual, expected) {
    assert.ok(Math.abs(actual - expected) < 1e-8, `${actual} != ${expected}`);
}

const asym = { left: 104, top: 17, right: 46, bottom: 63 };
for (const [name, width, height, insets, profile] of [
    ['KPad', 3008, 1880, asym, 'tablet'],
    ['Phone', 2608, 1200, asym, 'phone'],
    ['Half KPad', 1504, 940, NO_INSETS, 'tablet'],
    ['Half phone', 1304, 600, NO_INSETS, 'phone'],
    ['Intermediate', 1920, 1080, { left: 120, top: 0, right: 0, bottom: 200 }, 'tablet'],
    ['Note reference', 2772, 1280, { left: 52, top: 10, right: 112, bottom: 39 }, 'phone'],
    ['Symmetric safe area', 2608, 1200, { left: 52, top: 29, right: 52, bottom: 29 }, 'phone'],
    ['4:3 high-resolution tablet', 4096, 3072, asym, 'tablet'],
    ['UHD 4K', 3840, 2160, asym, 'tablet'],
    ['UHD 8K', 7680, 4320, NO_INSETS, 'tablet'],
    ['21:9 ultrawide', 5040, 2160, asym, 'phone'],
    ['32:9 ultrawide', 5120, 1440, asym, 'phone'],
]) {
    test(`${name}: window, safe area, nonoverlapping controls and pixel hit roundtrip`, () => {
        const viewport = createViewport(width, height, insets);
        assert.equal(viewport.profile, profile);
        near(screenRect(viewport, viewport.canvas).width, width);
        near(screenRect(viewport, viewport.canvas).height, height);
        near(viewport.scale, height / viewport.canvas.height);
        for (const state of states) {
            const { controls } = layoutShell(viewport, state);
            assert.equal(controls.length, state.page === 'modes' ? 7 : state.page === 'lobby' ? 4 :
                state.startup === 'preparing' ? 0 : 1);
            for (const [index, item] of controls.entries()) {
                const r = screenRect(viewport, item.rect);
                assert.ok(r.x >= insets.left && r.y >= insets.top);
                assert.ok(r.x + r.width <= width - insets.right + 1e-8);
                assert.ok(r.y + r.height <= height - insets.bottom + 1e-8);
                for (const other of controls.slice(index + 1)) {
                    const a = item.rect;
                    const b = other.rect;
                    assert.ok(a.x + a.width <= b.x || b.x + b.width <= a.x ||
                        a.y + a.height <= b.y || b.y + b.height <= a.y, `Overlaps ${item.action} ${other.action}`);
                }
                const middle = { x: r.x + r.width / 2, y: r.y + r.height / 2 };
                near(localPoint(viewport, middle).x, item.rect.x + item.rect.width / 2);
                near(localPoint(viewport, middle).y, item.rect.y + item.rect.height / 2);
                assert.equal(hitControl(viewport, controls, middle), item.enabled ? item.action : undefined);
            }
            assert.equal(hitControl(viewport, controls, { x: 0, y: 0 }), undefined);
        }
    });
}

test('same aspect scales all controls by the same factor', () => {
    const big = createViewport(2608, 1200, asym);
    const small = createViewport(1304, 600, { left: 52, top: 8.5, right: 23, bottom: 31.5 });
    for (const state of states) {
        assert.deepEqual(layoutShell(big, state), layoutShell(small, state));
    }
});

test('safe insets affect anchoring and preserve the selected window profile', () => {
    const viewport = createViewport(2608, 1200, { left: 420, top: 17, right: 310, bottom: 63 });
    assert.equal(viewport.profile, 'phone');
    assert.throws(() => createViewport(1600, 900, { ...NO_INSETS, left: 1600 }), /Invalid window/);
});

test('Cocos safe area can change at the same resolution and clips to the current canvas', () => {
    const viewport = createViewport(3840, 2160, NO_INSETS);
    const next = withSafeArea(viewport, { x: 80, y: 40, width: viewport.canvas.width - 110, height: 730 });
    assert.deepEqual(next.safe, { x: 80, y: 30, width: viewport.canvas.width - 110, height: 730 });
    assert.equal(next.canvas, viewport.canvas);
    assert.equal(next.scale, viewport.scale);
    assert.equal(withSafeArea(next, { x: 0, y: 0, width: 0, height: 0 }), next);
    assert.deepEqual(withSafeArea(next, { x: -15, y: -20, width: 10000, height: 10000 }).safe, viewport.canvas);
});

test('fitted UI uses the safe width, retains proportions, and scales to higher pixel density', () => {
    const pixelFrame = (width, height, insets) => {
        const viewport = createViewport(width, height, insets);
        const frame = fitSafeFrame(viewport, 960, 640);
        const scale = frame.scale * viewport.scale;
        near(frame.width * scale, width - insets.left - insets.right);
        near(frame.x * viewport.scale, insets.left);
        assert.ok(frame.y * viewport.scale >= insets.top - 1e-8);
        assert.ok(frame.y * viewport.scale + 640 * scale <= height - insets.bottom + 1e-8);
        return { scale, frame };
    };
    const low = pixelFrame(3840, 2160, asym);
    const high = pixelFrame(7680, 4320, { left: 208, top: 34, right: 92, bottom: 126 });
    assert.deepEqual(low.frame, high.frame);
    near(high.scale, low.scale * 2);
    const narrow = pixelFrame(4096, 3072, asym);
    const wide = pixelFrame(5120, 1440, asym);
    near(narrow.frame.width, 960);
    assert.ok(wide.frame.width > 2000);
});

for (const [name, width, height, inset, visible] of [
    ['Phone', 2608, 1200, { left: 180, top: 75, right: 74, bottom: 28 }, 6],
    ['KPad', 3008, 1880, { left: 180, top: 110, right: 96, bottom: 48 }, 8],
    ['Note', 2772, 1280, { left: 152, top: 0, right: 0, bottom: 0 }, 6],
    ['Intermediate', 1920, 1080, { left: 120, top: 0, right: 0, bottom: 200 }, 8],
]) {
    test(`${name}: full-screen online catalog uses each safe edge and complete rows`, () => {
        const viewport = createViewport(width, height, inset);
        const { design, scale, navigation } = projectOnlineCatalog(viewport);
        const right = ([x, , w]) => x + w;
        const bottom = ([, y, , h]) => y + h;
        for (const rect of [design.account, design.speedWheel, design.speedButton, design.catalogList, design.refresh,
            design.search, design.searchExpanded, design.searchAction, design.searchClose, design.searchToggle,
            ...design.keys, ...design.filters, ...design.difficulties]) {
            assert.ok(rect[0] * scale >= viewport.safe.x - 1e-8 && rect[1] * scale >= viewport.safe.y - 1e-8);
            assert.ok(right(rect) * scale <= viewport.safe.x + viewport.safe.width + 1e-8);
            assert.ok(bottom(rect) * scale <= viewport.safe.y + viewport.safe.height + 1e-8);
            assert.ok(rect[2] > 0 && rect[3] > 0);
        }
        near(design.width * scale, viewport.canvas.width);
        near(design.body[1] * scale, viewport.safe.y + navigation.height);
        near(right(design.catalogList) * scale, Math.min(viewport.safe.x + viewport.safe.width, viewport.canvas.width * .9865));
        near(bottom(design.footerShelf) * scale, viewport.safe.y + viewport.safe.height);
        near(design.catalogList[3], visible * design.rowHeight);
        near(bottom(design.catalogList), design.footerShelf[1]);
        assert.ok(bottom(design.difficulties.at(-1)) <= design.speedWheel[1]);
        for (const toolbar of [[...design.keys, design.search, design.searchToggle, ...design.filters],
            [...design.keys, design.searchExpanded, design.searchAction, design.searchClose, ...design.filters]]) {
            toolbar.slice(1).forEach((rect, index) => assert.ok(right(toolbar[index]) <= rect[0] + 1e-8));
        }
    });
}
