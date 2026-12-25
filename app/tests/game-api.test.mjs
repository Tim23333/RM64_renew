import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { stripTypeScriptTypes } from 'node:module';
import { test } from 'node:test';

const source = readFileSync(new URL('../assets/scripts/pages/game-api.ts', import.meta.url), 'utf8');
const script = stripTypeScriptTypes(source.replace(/^import .*$/gm, '').replaceAll('export ', ''), { mode: 'transform' });
class Vec { constructor(x, y, z) { Object.assign(this, { x, y, z }); } }
class Button { static EventType = { CLICK: 'click' }; }
class Node {
    static EventType = { TOUCH_END: 'touch-end' };
    children = [];
    activeInHierarchy = true;
    components = new Map();
    events = new Map();
    constructor(name, parent, x = 50, y = 20, size = 12) {
        this.name = name;
        parent?.children.push(this);
        this.components.set(UITransform, {
            enabledInHierarchy: true, width: size, height: size, anchorX: .5, anchorY: .5,
            convertToWorldSpaceAR: offset => new Vec(x + offset.x, y + offset.y),
            hitTest: (p, windowId) => windowId === 7 && Math.abs(p.x - x) <= size / 2 && Math.abs(p.y - y) <= size / 2,
        });
    }
    button(run) {
        this.components.set(Button, { enabledInHierarchy: true, interactable: true });
        this.events.set('click', run);
        return this;
    }
    getChildByName(name) { return this.children.find(child => child.name === name); }
    getComponent(type) { return this.components.get(type); }
    hasEventListener(name) { return this.events.has(name); }
    emit(name, value) { this.events.get(name)(value); }
}
class UIOpacity {}
class UITransform {}
class BlockInputEvents {}
class EventTouch {}

function fixture() {
    const listeners = new Map();
    const native = { jsbBridgeWrapper: {
        addNativeEventListener(name, callback) { listeners.set(name, callback); },
        removeNativeEventListener(name, callback) { assert.equal(callback, listeners.get(name)); listeners.delete(name); },
    }};
    const runtime = { native, Node, Button, Vec2: Vec, Vec3: Vec, UIOpacity, UITransform, BlockInputEvents, EventTouch,
        screen: { windowSize: { width: 100, height: 100 } }, isValid: node => !node.destroyed };
    const api = new Function(...Object.keys(runtime), script + '\nreturn {registerGameApi};')(...Object.values(runtime));
    const scene = { canvas: new Node('root'), camera: { camera: { systemWindowId: 7 }, worldToScreen: v => v },
        state: () => ({ page: 'lobby' }), foreground: () => true, back() {}, refresh: () => false };
    const calls = [];
    const event = 'RM64_API_REQUEST';
    const close = api.registerGameApi(scene, (owner, method, signature, ...args) => {
        assert.equal(owner, 'com/cocos/game/Rm64DevApi');
        assert.equal(signature, method === 'respond' ? '(Ljava/lang/String;Ljava/lang/String;)V' : '()V');
        assert.equal(listeners.has(event), method !== 'closed');
        calls.push([method, ...args]);
    });
    const send = (method, params = {}) => {
        const id = String(calls.length);
        listeners.get(event)(JSON.stringify({ method, params, id }));
        const [name, replyId, text] = calls.at(-1);
        assert.equal(name, 'respond');
        assert.equal(replyId, id);
        const reply = JSON.parse(text);
        assert.equal(reply.id, id);
        return reply;
    };
    return { send, scene, close, calls };
}

test('scene API binds before ready, limits commands and reports only safe errors', () => {
    const { send, scene, close, calls } = fixture();
    assert.deepEqual(calls[0], ['ready']);
    assert.deepEqual(send('scene.state').result, { page: 'lobby', foreground: true });
    assert.equal(send('scene.open', {page:'__proto__'}).error, 'unknown_page');
    assert.equal(send('scene.activate', {id:1}).error, 'invalid_params');
    assert.equal(send('scene.back', {script:'run'}).error, 'invalid_params');
    assert.equal(send('scene.eval').error, 'unknown_method');
    assert.equal(send('scene.refresh').error, 'return_to_catalog');
    scene.refresh = () => true;
    assert.equal(send('scene.refresh').ok, true);
    scene.back = () => { throw new Error('private details'); };
    assert.equal(send('scene.back').error, 'scene_action_failed');
    scene.foreground = () => false;
    assert.equal(send('scene.back').error, 'scene_inactive');
    close();
    assert.deepEqual(calls.at(-1), ['closed']);
});

test('scene activation rechecks visibility, blocking dialogs, disabled controls and clipped lists', () => {
    const { send, scene } = fixture();
    const root = new Node('Row:privatePlayerId', scene.canvas);
    let count = 0;
    const button = new Node('BtnMore', root).button(() => count++);
    new Node('disabled', root, 20).button(() => {}).getComponent(Button).interactable = false;
    new Node('hidden', root, 30).button(() => {}).activeInHierarchy = false;
    new Node('clipped', root, 40).button(() => {}).getComponent(UITransform).hitTest = () => false;
    new Node('offscreen', root, -10).button(() => {});
    new Node('transparent', root, 80).button(() => {}).components.set(UIOpacity, {opacity:0});
    const { controls } = send('scene.controls').result;
    assert.deepEqual(controls, [{name:'BtnMore', id:'/Row[0]/BtnMore[0]', x:50, y:80}]);
    const { id } = controls[0];
    assert.equal(send('scene.activate', {id}).ok, true);
    assert.equal(send('scene.open', {page:'modes'}).ok, true);
    const dialog = new Node('dialog', scene.canvas, 50, 50, 100);
    dialog.components.set(BlockInputEvents, {enabledInHierarchy:true});
    new Node('ConfigurationCancel', dialog).button(() => {});
    assert.equal(send('scene.activate', {id}).error, 'control_unavailable');
    assert.equal(send('scene.open', {page:'modes'}).error, 'page_unavailable');
    assert.deepEqual(send('scene.controls').result.controls.map(c => c.name), ['ConfigurationCancel']);
    dialog.activeInHierarchy = false;
    button.getComponent(Button).interactable = false;
    assert.equal(send('scene.activate', {id}).error, 'control_unavailable');
    assert.equal(count, 2);
});

test('PaPa touch-only buttons use OriginalPage handlers and the pause overlay covers gameplay', () => {
    const {send, scene} = fixture();
    const owner = new Node('PapaVerificationRoute', scene.canvas);
    const page = new Node('PaPa', owner);
    scene.state = () => ({ mode: 'papa', phase: owner.getChildByName('Modal') ? 'paused' : 'playing' });
    let tapped = false;
    new Node('BtnPause', page).events.set('touch-end', e => { tapped = e instanceof EventTouch; });
    assert.equal(send('scene.state').result.phase, 'playing');
    const {id} = send('scene.controls').result.controls[0];
    assert.equal(send('scene.roundAction', {action:'pause'}).ok, true);
    assert.equal(tapped, true);
    const paused = new Node('Modal', owner, 50, 50, 100);
    new Node('Button1', paused, 12).events.set('touch-end', () => {});
    assert.equal(send('scene.state').result.phase, 'paused');
    assert.equal(send('scene.activate', {id}).error, 'control_unavailable');
    assert.deepEqual(send('scene.controls').result.controls.map(c=>c.name), ['Button1']);
});

test('selectChart validates mode, ID, key count and forbids extra arguments before selection', () => {
    const {send, scene} = fixture();
    const calls = [];
    scene.selectChart = request => { calls.push(request); return request.id === 'missing' ? 'chart_not_found' : undefined; };
    for (const params of [{mode:'online',id:'1'}, {mode:'papa',id:'1',keys:4}, {mode:'classic',id:'',keys:5},
            {mode:'classic',id:'2',keys:7}, {mode:'classic',id:'2',script:'submit()'}]) {
        assert.equal(send('scene.selectChart',params).error, 'invalid_params');
    }
    assert.equal(calls.length, 0);
    assert.equal(send('scene.selectChart',{mode:'classic',id:'chosen',keys:6}).ok, true);
    assert.equal(send('scene.selectChart',{mode:'papa',id:'missing'}).error,'chart_not_found');
    assert.deepEqual(calls, [{mode:'classic',id:'chosen',keys:6}, {mode:'papa',id:'missing',keys:undefined}]);
});

test('round actions check phase and mode even when buttons have the same control name', () => {
    const {send, scene} = fixture();
    const run = action => send('scene.roundAction', {action});
    const trace = [];
    const state = {mode:'classic', phase:'detail'};
    scene.state = () => state;
    new Node('btnStart', scene.canvas).button(() => trace.push(state.phase));
    new Node('btnBuy', scene.canvas, 10).button(() => trace.push('purchase'));
    assert.equal(run('confirm').error,'action_unavailable');
    assert.equal(run('autoStart').error,'action_unavailable');
    assert.equal(run('start').ok,true);
    state.phase = 'items';
    assert.equal(run('start').error,'action_unavailable');
    assert.equal(run('confirm').ok,true);
    for (const mode of ['online','pk']) {
        state.mode = mode;
        assert.equal(run('confirm').error,'action_unavailable');
    }
    state.mode = 'papa';
    state.phase = 'detail';
    scene.autoStart = () => trace.push('auto');
    assert.equal(run('autoStart').error,'action_unavailable');
    new Node('PapaStart', scene.canvas, 70).button(() => trace.push('normal'));
    assert.equal(run('autoStart').ok,true);
    assert.equal(run('start').ok,true);
    assert.deepEqual(trace,['detail','items','auto','normal']);
});

test('pause and result controls use their own actions and respect disabled saves', () => {
    for (const [mode, phase, name, action] of [
        ['classic','paused','Button1','resume'], ['classic','paused','Button3','retry'],
        ['classic','paused','Button2','return'], ['classic','result','Button1','history'],
        ['classic','result','Button2','return'], ['papa','result','BtnReturn','return'],
        ['papa','result','BtnRetry','retry'], ['papa','result','btnOnceMore','retry'],
    ]) {
        const {send, scene} = fixture();
        scene.state = () => ({mode,phase});
        let ran = 0;
        const node = new Node(name,scene.canvas).button(() => ran++);
        node.getComponent(Button).interactable = false;
        assert.equal(send('scene.roundAction',{action}).error,'action_unavailable');
        node.getComponent(Button).interactable = true;
        assert.equal(send('scene.roundAction',{action}).ok,true);
        assert.equal(ran,1);
    }
});
