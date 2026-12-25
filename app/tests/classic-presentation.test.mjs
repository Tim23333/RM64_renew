import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { stripTypeScriptTypes } from 'node:module';
import { test } from 'node:test';
import { classicBoard, classicSuperTimeRect, DEFAULT_CLASSIC_PANEL, stageTransform } from
    '../assets/scripts/pages/classic-panel-layout.ts';

const read = file => readFileSync(new URL('../assets/' + file, import.meta.url), 'utf8');
const model = JSON.parse(read('resources/classic-effects/layout.json'));

// A small Cocos host for the product view classes. Art, animation keys and
// event handlers come from the regular presentation code.
class Node {
    static EventType = { TOUCH_START: 'start', TOUCH_END: 'end', TOUCH_CANCEL: 'cancel' };
    active = true;
    listeners = new Map();
    components = new Map();
    position = [0, 0];
    scale = [1, 1];
    constructor(name) { this.name = name; }
    addChild(child) { child.parent = this; }
    setPosition(x, y) { this.position = [x, y]; }
    setScale(x, y) { this.scale = [x, y]; }
    addComponent(Type) {
        const component = new Type();
        component.node = this;
        this.components.set(Type, component);
        return component;
    }
    getComponent(Type) { return this.components.get(Type); }
    on(name, fn) { this.listeners.set(name, fn); }
    emit(name) { this.listeners.get(name)?.(); }
}
class UITransform {
    setAnchorPoint() {}
    setContentSize(width, height) { Object.assign(this, { width, height }); }
}
class UIOpacity { opacity = 255; }
class Sprite { static SizeMode = {}; static Type = {}; static FillType = {}; }
class Button { static Transition = {}; static EventType = { CLICK: 'click' }; }
class Mask { static Type = {}; }
class ScrollView {
    static EventType = { SCROLL_ENDED: 'settled' };
    moved = [];
    releases = 0;
    scrollToOffset(point) { this.offset = point; }
    getScrollOffset() { return { x: -this.offset.x }; }
    isScrolling() { return false; }
    _onTouchMoved({target, touch}) {
        this.moved.push(touch.getUILocation());
        // Cocos 3.8.8 cancels the child after seven UI units and swallows UP.
        const {x, y} = touch.getUILocation();
        if (!this._touchMoved && Math.hypot(x, y) > 7) {
            this._touchMoved = true;
            target.emit('cancel');
        }
    }
    _handleReleaseLogic() { this.releases++; }
    _onScrollBarTouchEnded() {}
}
let now = 0;
const cc = {Node, UITransform, UIOpacity, Sprite, Button, ScrollView, Mask, Layers: {Enum: {}},
    gfx: {BlendFactor: {}}, Color: class {}, Label: {HorizontalAlign: {}}, Texture2D: class {},
    Vec2: class { constructor(x, y) { this.x = x; this.y = y; } }, performance: {now: () => now}};
function load(file, exports) {
    const source = read('scripts/pages/' + file + '.ts')
        .replace(/^import [^;]+;/gm, '').replace(/^@_decorator.*$/gm, '').replaceAll('export class ', 'class ');
    return new Function(...Object.keys(cc),
        stripTypeScriptTypes(source, {mode:'transform'}) + '\nreturn {' + exports + '};')(...Object.values(cc));
}
const { ClassicEffectsState, ClassicEffectsView, ClassicEffectsArt } =
    load('classic-effects', 'ClassicEffectsState,ClassicEffectsView,ClassicEffectsArt');
const { ClassicRoleView, ClassicRoleScroll } = load('classic-role-view', 'ClassicRoleView,ClassicRoleScroll');

test('terminal Slide flashes the reported hit lane without its note in the visible window', () => {
    const state = new ClassicEffectsState();
    const slide = [1, 1250000, 2, 2, 0, 0, 0, 0, 1, 7, 1, 0, 1, 1250000, 2, 0, 3];
    const core = {roundId:1, generation:1, keys:4, events:[slide], notes:[], st:{mode:0}};
    state.update(core);
    assert.deepEqual([...state.taps], [[3,1250000]]);
    assert.equal(slide[8], 1);
    state.update({...core, events:[[2, 1350000, 3, 6, 5, 0, 5, 0, 1]]});
    assert.deepEqual([...state.taps], [[3,1250000]]);
    state.update({...core, generation:2, events:[[1, 100000, 4, 0, 0, 0, 0, 0, 2]]});
    assert.deepEqual([...state.taps], [[2,100000]]);
});

const layer = (x, opacity) => ({x, y:0, size:100, opacity});
function effects(board, st) {
    const panel = {...DEFAULT_CLASSIC_PANEL, layers:{board, st}};
    const canvas = {width:960, height:640};
    const view = {canvas, safe:canvas};
    const root = new Node('board'), glow = new Node('glow'), hud = new Node('hud');
    root.addChild(glow);
    const rect = classicBoard(view, panel);
    root.setPosition(rect.x + rect.width / 2 - 480, 320 - rect.y - rect.height / 2);
    root.setScale(rect.width / 960, rect.height / 640);
    root.addComponent(UIOpacity).opacity = Math.round(board.opacity * 255 / 100);
    const art = new ClassicEffectsArt(model, {});
    art.frame = name => name;
    const fx = new ClassicEffectsView(root, glow, hud, {keys:4}, art, () => {});
    fx.layoutSuperTime(canvas, classicSuperTimeRect(view, panel), stageTransform(panel, 'st').opacity);
    return fx;
}
function projection(node) {
    let x = 0, y = 0, alpha = 1;
    for (let n = node; n; n = n.parent) {
        x = x * n.scale[0] + n.position[0];
        y = y * n.scale[1] + n.position[1];
        alpha *= (n.getComponent(UIOpacity)?.opacity ?? 255) / 255;
    }
    return [480 + x, 320 - y, alpha];
}

test('ST bar follows its own transform, board glow and sweep stay aligned with the board', () => {
    for (const [boardX, stX] of [[0, 0], [10, 0], [0, 10], [-10, 10]]) {
        const fx = effects(layer(boardX,100),layer(stX,100));
        fx.previewSuperTime();
        assert.equal(fx.fever.root.active,true);
        assert.deepEqual(projection(fx.fill.node),[19 + stX * 9.6,271,1]);
        assert.deepEqual(projection(fx.trigger.node),[stX * 9.6,132,1]);
        assert.deepEqual(projection(fx.intro.root),[boardX * 9.6,0,1]);
        assert.deepEqual(projection(fx.fever.root),[boardX * 9.6,0,1]);
        assert.deepEqual(projection(fx.fever.layers[0].sprite.node).slice(0,2),[boardX * 9.6,3]);
    }
});

test('ST opacity is applied once to each independent branch and composes with board and video', () => {
    const state = new ClassicEffectsState();
    for (const opacity of [100, 50, 0]) {
        const fx = effects(layer(0,50),layer(0,opacity));
        const alpha = Math.round(255 * opacity / 100) / 255;
        const half = 128 / 255;
        const core = {roundId:1,generation:1,chartUs:0,keys:4,events:[],holdEffects:[],
            st:{mode:2,ready:true,remainingUs:0,target:10,charge:10}};
        fx.paint(core,state,true);
        for (const node of [fx.fill.node,fx.background.node,...fx.ready.map(clip => clip.root)])
            assert.equal(projection(node)[2],alpha);
        core.st.remainingUs = 9600000;
        fx.paint(core,state,true);
        assert.equal(fx.intro.root.active,true);
        assert.equal(projection(fx.intro.root)[2],alpha * half);
        core.st.remainingUs = 8000000;
        fx.paint(core,state,true);
        assert.equal(fx.fever.root.active,true);
        assert.equal(projection(fx.fever.root)[2],alpha * half);
        fx.paint(core,state,true,true);
        assert.equal(projection(fx.fill.node)[2],alpha * half);
        assert.equal(fx.background.node.active,false);
        assert.equal(fx.fever.root.active,false);
    }
});

function roleList() {
    const nodes = new Map(), choices = [];
    const art = {
        rect: () => [0,0,210,460],
        box(parent, name) {
            const node = new Node(name);
            node.addComponent(UITransform);
            nodes.set(name, node);
            return node;
        },
        control: () => ({rect:[0,0,20,20]}),
        sprite: () => ({node:new Node('picture')}),
        setPicture() {},
    };
    const view = new ClassicRoleView();
    view.portrait = view.decor = () => {};
    view.label = () => ({});
    const roles = Array.from({length:6},(_,id) => ({id, selectable:true, level:1,maxLevel:10}));
    view.cards(art, new Node('stage'), [0,0,840,460], {roles,selectedRoleId:0}, true,
        (id,detail) => { choices.push([id,detail]); view.select(id); });
    const scroll = nodes.get('ListBoxAdvRole').getComponent(ClassicRoleScroll);
    function touch(id, points, elapsed = 95) {
        const target = nodes.get('Role:' + id);
        scroll._touchMoved = false;
        target.emit('start');
        let touch;
        for (const [x,y] of points) {
            touch = {getUILocation: () => ({x,y}), getUIStartLocation: () => ({x:0,y:0})};
            scroll._onTouchMoved({target,touch});
        }
        now += elapsed;
        scroll._handleReleaseLogic(touch);
        if (!scroll._touchMoved) { target.emit('click'); target.emit('end'); }
    }
    return {touch,choices,scroll};
}

test('role card accepts slight motion, preserves rapid switching and double-tap detail', () => {
    const {touch,choices,scroll} = roleList();
    touch(1,[[8,0]]);
    touch(2,[[10,0]]);
    touch(1,[[0,12]]);
    touch(1,[[12,18]]);
    touch(1,[[0,0]],400);
    assert.deepEqual(choices,[[1,false],[2,false],[1,false],[1,true],[1,false]]);
    assert.equal(scroll.moved.length,0);
    assert.equal(scroll.releases,0);
});

test('dragging across role cards cancels clicks and hands the remaining motion to ScrollView', () => {
    const {touch,choices,scroll} = roleList();
    touch(1,[[0,0]]);
    touch(1,[[4,1],[13,0],[24,0],[2,0]]);
    touch(1,[[1,2]]);
    touch(2,[[0,-25]]);
    assert.deepEqual(choices,[[1,false],[1,false]]);
    assert.deepEqual(scroll.moved.map(p => p.x),[13,24,2,0]);
    assert.equal(scroll.releases,2);
});
