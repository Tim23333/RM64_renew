import { BlockInputEvents, Button, Camera, EventTouch, isValid, native, Node, screen, UIOpacity, UITransform, Vec2, Vec3 } from 'cc';
import type { AndroidCall } from './android-call';

const OWNER = 'com/cocos/game/Rm64DevApi';
const REQUEST = 'RM64_API_REQUEST';
const destinations = new Map<string, string[]>([
    ['modes', ['BtnMore']], ['roles', ['ButtonRole', 'PictureDefaultRole']],
    ['announcement', ['BtnNotice']], ['settings', ['BtnSetting']], ['pk', ['BtnPvp']],
    ...['classic-4', 'classic-5', 'classic-6', 'papa', 'online'].map((id): [string, string[]] => [id, [id]]),
    ...['game', 'profile', 'library', 'songs', 'classes', 'import', 'account', 'system', 'apply']
        .map((id): [string, string[]] => [id, ['ConfigPage-' + id]]),
]);

export interface SceneState {
    page: string;
    mode?: string;
    phase?: string;
    keys?: number;
    chartId?: string;
    roundId?: string | number;
    score?: number;
    outcome?: number;
    recordState?: string;
    automatic?: boolean;
    busy?: boolean;
}

export type ChartSelection = { mode: 'classic' | 'papa'; id: string; keys?: 4 | 5 | 6 };

interface Scene {
    canvas: Node;
    camera: Camera;
    state(): SceneState;
    back(): void;
    refresh(): boolean;
    foreground(): boolean;
    selectChart(selection: ChartSelection): string | undefined;
    autoStart(): void;
}

// OriginalPage.hit binds these PaPa actions to TOUCH_END instead of Button.CLICK.
const touchActions = new Set(['Button1', 'Button2', 'Button3', 'BtnPause', 'BtnReturn',
    'BtnRetry', 'btnOnceMore', 'Back', 'btnBack', 'PictureMode3', 'Import']);

// Names are scoped to the active page. In particular, the shared btnStart
// cannot implicitly advance the separate, mandatory item confirmation.
function roundControl({ mode, phase }: SceneState, action: string): string[] {
    if (mode !== 'classic' && mode !== 'papa') return [];
    const papa = mode === 'papa';
    switch (phase) {
    case 'detail':
        if (action === 'start' || (papa && action === 'autoStart')) return [papa ? 'PapaStart' : 'btnStart'];
        if (action === 'history') return [papa ? 'PapaHistory' : 'DetailHistory'];
        if (action === 'return') return [papa ? 'PapaHome' : 'Button1'];
        break;
    case 'items': if (action === 'confirm') return ['btnStart']; break;
    case 'playing': if (action === 'pause') return [papa ? 'BtnPause' : 'pause']; break;
    case 'paused':
        if (action === 'resume') return ['Button1'];
        if (action === 'retry') return ['Button3'];
        if (action === 'return') return ['Button2'];
        break;
    case 'result':
        if (action === 'return') return ['Button2', 'BtnReturn'];
        if (action === 'retry') return ['btnOnceMore', 'BtnRetry'];
        if (action === 'history') return ['Button1'];
        break;
    }
    return [];
}

// Row nodes can carry record identifiers after a colon. Never expose their payload,
// edit fields, captions, paths, or scene objects over the bridge.
function nameOf(node: Node): string {
    const name = node.name.split(':', 1)[0];
    return /^[A-Za-z_][A-Za-z0-9_-]{0,63}$/.test(name) ? name : 'node';
}

function inspect(scene: Scene) {
    const { width, height } = screen.windowSize;
    // Cocos defaults hitTest to window 0. Android assigns the render window its own ID.
    const windowId = scene.camera.camera.systemWindowId;
    const controls: { id: string; name: string; x: number; y: number }[] = [];
    const actions = new Map<string, () => void>();
    const blockers: UITransform[] = [];

    // Visit topmost siblings and descendants first. Cocos hitTest checks the
    // actual camera layer and parent masks, including scrolled song lists.
    function visit(node: Node, path: string, papa: boolean): void {
        if (!node.activeInHierarchy || !isValid(node, true) || node.getComponent(UIOpacity)?.opacity === 0) return;
        for (let i = node.children.length - 1; i >= 0; --i) {
            const child = node.children[i];
            visit(child, path + '/' + nameOf(child) + '[' + i + ']', papa || child.name === 'PapaVerificationRoute');
        }
        const button = node.getComponent(Button);
        const hit = papa && touchActions.has(node.name) && node.hasEventListener(Node.EventType.TOUCH_END);
        const shield = node.getComponent(BlockInputEvents)?.enabledInHierarchy ||
            (papa && (node.name === 'Modal' || node.name === 'PapaRoleMask'));
        if (!button && !hit && !shield) return;
        const ui = node.getComponent(UITransform);
        if (!ui?.enabledInHierarchy || ui.width <= 0 || ui.height <= 0) return;
        if (button ? button.enabledInHierarchy && button.interactable && node.hasEventListener(Button.EventType.CLICK) : hit) {
            const local = new Vec3((0.5 - ui.anchorX) * ui.width, (0.5 - ui.anchorY) * ui.height, 0);
            const pos = scene.camera.worldToScreen(ui.convertToWorldSpaceAR(local));
            const point = new Vec2(pos.x, pos.y);
            if (pos.x >= 0 && pos.x < width && pos.y >= 0 && pos.y < height &&
                    ui.hitTest(point, windowId) && !blockers.some(front => front.hitTest(point, windowId))) {
                controls.push({ id: path, name: nameOf(node), x: Math.round(pos.x), y: Math.round(height - pos.y) });
                actions.set(path, button ? () => node.emit(Button.EventType.CLICK, button) :
                    () => node.emit(Node.EventType.TOUCH_END, new EventTouch([], false, Node.EventType.TOUCH_END)));
            }
        }
        if (shield || hit || button?.enabledInHierarchy) blockers.push(ui);
    }
    visit(scene.canvas, '', false);
    return { result: { width, height, controls }, actions };
}

type Request = { id: string; method: string; params?: Record<string, unknown> };

function execute(scene: Scene, { method, params = {} }: Request) {
    const fail = (error: string) => ({ ok: false, error });
    const success = (result: unknown) => ({ ok: true, result });
    if (!params || typeof params !== 'object' || Array.isArray(params)) return fail('invalid_params');
    if (method === 'scene.selectChart') {
        const { mode, id, keys } = params;
        if (Object.keys(params).some(k => !['mode', 'id', 'keys'].includes(k)) ||
                (mode !== 'classic' && mode !== 'papa') || typeof id !== 'string' || !id.trim() ||
                (keys !== undefined && (mode !== 'classic' || (keys !== 4 && keys !== 5 && keys !== 6)))) {
            return fail('invalid_params');
        }
        if (!scene.foreground()) return fail('scene_inactive');
        const error = scene.selectChart({ mode, id, keys });
        return error ? fail(error) : success(scene.state());
    }
    const key = method === 'scene.activate' ? 'id' : method === 'scene.open' ? 'page' :
        method === 'scene.roundAction' ? 'action' : undefined;
    if (Object.keys(params).some(k => k !== key) || (key && typeof params[key] !== 'string')) return fail('invalid_params');
    if (method === 'scene.state') return success({ ...scene.state(), foreground: scene.foreground() });
    if (!scene.foreground()) return fail('scene_inactive');
    switch (method) {
    case 'scene.controls': return success(inspect(scene).result);
    case 'scene.back': scene.back(); break;
    case 'scene.refresh':
        if (!scene.refresh()) return fail('return_to_catalog');
        break;
    case 'scene.roundAction': {
        const names = roundControl(scene.state(), params.action as string);
        if (!names.length) return fail('action_unavailable');
        const { result, actions } = inspect(scene);
        const control = result.controls.find(c => names.includes(c.name));
        if (!control) return fail('action_unavailable');
        if (params.action === 'autoStart') scene.autoStart();
        else actions.get(control.id)!();
        break;
    }
    case 'scene.open':
    case 'scene.activate': {
        const { result, actions } = inspect(scene);
        const names = destinations.get(params.page as string);
        if (method === 'scene.open' && !names) return fail('unknown_page');
        const id = method === 'scene.activate' ? params.id as string :
            result.controls.find(control => names?.includes(control.name))?.id;
        const activate = id && actions.get(id);
        if (!activate) return fail(method === 'scene.open' ? 'page_unavailable' : 'control_unavailable');
        activate();
        break;
    }
    default: return fail('unknown_method');
    }
    return success(scene.state());
}

export function registerGameApi(scene: Scene, call: AndroidCall): () => void {
    const bridge = native.jsbBridgeWrapper;
    const receive = (payload: string) => {
        let request: Request;
        try { request = JSON.parse(payload); } catch { return; }
        if (!request || typeof request.id !== 'string') return;
        const { id } = request;
        let response;
        try { response = execute(scene, request); }
        catch { response = { ok: false, error: 'scene_action_failed' }; }
        call(OWNER, 'respond', '(Ljava/lang/String;Ljava/lang/String;)V', id, JSON.stringify({ id, ...response }));
    };
    bridge.addNativeEventListener(REQUEST, receive);
    call(OWNER, 'ready', '()V');
    return () => {
        bridge.removeNativeEventListener(REQUEST, receive);
        call(OWNER, 'closed', '()V');
    };
}
