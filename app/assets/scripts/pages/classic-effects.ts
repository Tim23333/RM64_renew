import { _decorator, Button, Color, gfx, ImageAsset, JsonAsset, Layers, Node, Rect, resources, Size,
    Sprite, SpriteFrame, Texture2D, UIOpacity, UITransform } from 'cc';
import type { ClassicPlayGeometry } from './classic-play-art';
import type { Rect as StageRect, Viewport } from '../../shell/ShellLayout';
import type { ClassicFinish } from './classic-route';
import type { RoundCore } from './round-session';

type Pair = readonly [number, number];
type Box = readonly [number, number, number, number];

interface Key {
    readonly tick: number;
    readonly frame?: string;
    readonly pivot: Pair;
    readonly trans: Pair;
    readonly scale: Pair;
    readonly angle: number;
    readonly alpha: number;
    readonly smooth: boolean;
}

interface Clip {
    readonly loop: boolean;
    readonly loopStartTick: number;
    readonly endTick: number;
    readonly layers: readonly { readonly name: string; readonly keys: readonly Key[];
        readonly tint?: readonly [number, number, number] }[];
}

export interface ClassicMotionLayout {
    readonly frames: Record<string, { readonly rect: Box; readonly offset: Pair }>;
    readonly clips: Record<string, Clip>;
}

interface EffectLayout extends ClassicMotionLayout {
    readonly st: { readonly trigger: Box; readonly fill: Box; readonly background: Box;
        readonly actors: Record<string, Pair> };
}

const TICK_US = 30_000;
const ST_ACTIVE_US = 10_000_000;
const READY_CLIPS = ['eff_fever_button_add', 'eff_fever_button', 'eff_fever_frame'] as const;
// Stage actors read their own original 4/5/6K center table (0x508BA4).
const HIT_CENTERS = { 4: [137, 372, 605, 834], 5: [109, 299, 486, 677, 863],
    6: [90, 244, 404, 567, 727, 882] } as const;

function load<T extends ImageAsset | JsonAsset>(path: string, type: new () => T): Promise<T> {
    return new Promise((resolve, reject) => resources.load(path, type, (error, asset) => {
        if (error) reject(error);
        else resolve(asset as T);
    }));
}

function node(parent: Node, name: string): Node {
    const result = new Node(name);
    result.layer = Layers.Enum.UI_2D;
    parent.addChild(result);
    result.addComponent(UITransform).setAnchorPoint(0, 1);
    return result;
}

// Keep the blend on the renderer so Cocos preserves it on texture changes and enable.
@_decorator.ccclass('ClassicAdditiveEffectSprite')
class AdditiveEffectSprite extends Sprite {
    protected override _dstBlendFactor = gfx.BlendFactor.ONE;
}

function picture(parent: Node, name: string, additive = false): Sprite {
    const sprite = node(parent, name).addComponent(additive ? AdditiveEffectSprite : Sprite);
    sprite.sizeMode = Sprite.SizeMode.CUSTOM;
    sprite.trim = false;
    return sprite;
}

function place(target: Node, [x, y, w, h]: Box): void {
    target.setPosition(x, -y);
    target.getComponent(UITransform)!.setContentSize(w, h);
}

class ClipView {
    private readonly layers: readonly { keys: readonly Key[]; sprite: Sprite; opacity: UIOpacity }[];
    readonly durationUs: number;
    private paintedTick = -1;

    constructor(readonly root: Node, private readonly art: ClassicEffectsArt<ClassicMotionLayout>, private readonly model: Clip,
        additive: boolean, private readonly loop: boolean, private readonly hold: boolean) {
        this.durationUs = model.endTick * TICK_US;
        this.layers = model.layers.map(({ name, keys, tint }, i) => {
            const sprite = picture(root, name || `Frame:${i}`, additive);
            if (tint) sprite.color = new Color(...tint);
            return { keys, sprite, opacity: sprite.node.addComponent(UIOpacity) };
        });
    }

    paint(ageUs: number): void {
        const { endTick, loopStartTick } = this.model;
        let tick = Math.floor(ageUs / TICK_US);
        if (tick >= endTick && this.loop) tick = loopStartTick + (tick - loopStartTick) % (endTick - loopStartTick);
        else if (this.hold) tick = Math.min(tick, endTick - 1);
        const visible = tick >= 0 && tick < endTick;
        if (this.root.active !== visible) this.root.active = visible;
        if (!visible) { this.paintedTick = -1; return; }
        if (tick === this.paintedTick) return;
        this.paintedTick = tick;
        for (const { keys, sprite, opacity } of this.layers) {
            const after = keys.findIndex(key => key.tick > tick);
            const index = after < 0 ? keys.length - 1 : after - 1;
            const from = keys[index];
            if (!from?.frame) {
                sprite.node.active = false;
                continue;
            }
            const to = from.smooth ? keys[index + 1] : undefined;
            const t = to ? (tick - from.tick) / (to.tick - from.tick) : 0;
            const mix = (a: number, b: number): number => a + (b - a) * t;
            const { rect: [, , w, h], offset } = this.art.bounds(from.frame);
            const sx = mix(from.scale[0], to?.scale[0] ?? from.scale[0]);
            const sy = mix(from.scale[1], to?.scale[1] ?? from.scale[1]);
            const angle = mix(from.angle, to?.angle ?? from.angle);
            const start = !sprite.node.active || sprite.spriteFrame !== this.art.frame(from.frame);
            if (start) {
                sprite.spriteFrame = this.art.frame(from.frame);
                sprite.node.active = true;
            }
            const dx = (offset[0] - from.pivot[0]) * sx;
            const dy = (offset[1] - from.pivot[1]) * sy;
            const r = angle * Math.PI / 180;
            place(sprite.node, [mix(from.trans[0], to?.trans[0] ?? from.trans[0]) + dx * Math.cos(r) - dy * Math.sin(r),
                mix(from.trans[1], to?.trans[1] ?? from.trans[1]) + dx * Math.sin(r) + dy * Math.cos(r), w, h]);
            sprite.node.setScale(sx, sy, 1);
            sprite.node.angle = -angle;
            opacity.opacity = Math.round(255 * mix(from.alpha, to?.alpha ?? from.alpha));
        }
    }
}

export class ClassicEffectsArt<Layout extends ClassicMotionLayout = EffectLayout> {
    private readonly texture = new Texture2D();
    private readonly frames = new Map<string, SpriteFrame>();

    static async load<Layout extends ClassicMotionLayout = EffectLayout>(
        bundle = 'classic-effects',
    ): Promise<ClassicEffectsArt<Layout>> {
        const [layout, png] = await Promise.all([
            load(bundle + '/layout', JsonAsset), load(bundle + '/presentation', ImageAsset),
        ]);
        return new ClassicEffectsArt(layout.json as unknown as Layout, png);
    }

    private constructor(readonly model: Layout, png: ImageAsset) {
        this.texture.image = png;
    }

    bounds(name: string): EffectLayout['frames'][string] { return this.model.frames[name]; }

    frame(name: string): SpriteFrame {
        let sprite = this.frames.get(name);
        if (!sprite) {
            const [x, y, w, h] = this.bounds(name).rect;
            sprite = new SpriteFrame();
            sprite.reset({ texture: this.texture, rect: new Rect(x, y, w, h), originalSize: new Size(w, h) });
            this.frames.set(name, sprite);
        }
        return sprite;
    }

    clip(parent: Node, name: string, [x, y]: Pair,
        options: { loop?: boolean; additive?: boolean; hold?: boolean; layer?: string } = {}): ClipView {
        const host = node(parent, name);
        host.setPosition(x, -y);
        host.active = false;
        const source = this.model.clips[name];
        const clip = options.layer === undefined ? source :
            { ...source, layers: source.layers.filter(layer => layer.name === options.layer) };
        return new ClipView(host, this, clip, options.additive ?? name !== 'eff_fever_button',
            options.loop ?? clip.loop, options.hold ?? false);
    }

    dispose(): void {
        for (const frame of this.frames.values()) frame.destroy();
        this.texture.destroy();
    }
}

export class ClassicFinishView {
    private readonly effects: Record<ClassicFinish['kind'], readonly ClipView[]>;
    private readonly backdrop: ClipView;

    constructor(parent: Node, { canvas, safe }: Viewport, art: ClassicEffectsArt<ClassicMotionLayout>) {
        const light = node(parent, 'ClassicFinishLights');
        light.setPosition(-canvas.width / 2, canvas.height / 2);
        light.setScale(canvas.width / 960, canvas.height / 640, 1);

        const emblem = node(parent, 'ClassicFinishEmblem');
        const scale = Math.min(safe.width / 960, safe.height / 320);
        emblem.setPosition(safe.x + safe.width / 2 - canvas.width / 2 - 480 * scale,
            canvas.height / 2 - safe.y - safe.height / 2 + 320 * scale);
        emblem.setScale(scale, scale, 1);

        const flare = node(parent, 'ClassicFinishFlare');
        flare.setPosition(-canvas.width / 2, canvas.height / 2);
        flare.setScale(canvas.width / 960, canvas.height / 640, 1);

        this.backdrop = art.clip(light, 'finish_backdrop', [0, 0], { additive: false });
        this.effects = {
            'all-combo': [art.clip(light, 'finish_combo_light', [0, 0]),
                art.clip(emblem, 'finish_combo_emblem', [0, 0], { additive: false }),
                art.clip(flare, 'finish_combo_flare', [0, 0])],
            'all-perfect': [art.clip(light, 'finish_perfect_light', [0, 0]),
                art.clip(emblem, 'finish_perfect_emblem', [0, 0], { additive: false }),
                art.clip(flare, 'finish_perfect_flare', [0, 0])],
        };
    }

    paint(finish?: ClassicFinish): void {
        const ageUs = finish ? finish.elapsedMs * 1000 : -1;
        this.backdrop.paint(ageUs);
        for (const [kind, clips] of Object.entries(this.effects)) {
            clips.forEach(clip => clip.paint(finish?.kind === kind ? ageUs : -1));
        }
    }
}

/** Lifetime belongs to the round, including paused UI remounts. */
export class ClassicEffectsState {
    private round = 0;
    private generation = -1;
    private lastEvent = 0;
    private phase = 'off';
    private enteredUs = 0;
    readonly taps = new Map<number, number>();
    readonly skillConsumedAt = new Map<number, number>();

    update(core: RoundCore): void {
        if (core.roundId !== this.round || core.generation !== this.generation) {
            this.round = core.roundId;
            this.generation = core.generation;
            this.lastEvent = 0;
            this.phase = 'off';
            this.taps.clear();
            this.skillConsumedAt.clear();
        }
        const phase = this.superTimePhase(core);
        if (phase !== this.phase) {
            this.phase = phase;
            this.enteredUs = core.chartUs;
        }
        for (const event of core.events) {
            const [sequence, stamp, , kind, raw] = event;
            const lane = event[16] ?? event[8];
            if (sequence <= this.lastEvent) continue;
            this.lastEvent = sequence;
            const mask = event[15] ?? 0;
            for (const skill of core.roleSkills ?? []) {
                if (mask & (1 << skill.id)) this.skillConsumedAt.set(skill.id, stamp);
            }
            if (raw < 0 || lane < 0 || lane >= core.keys) continue;
            if (kind === 0 || kind === 2) {
                this.taps.set(lane, stamp);
            }
        }
    }

    superTimePhase(core: RoundCore): 'off' | 'charging' | 'ready' | 'active' {
        if (!core.st.mode) return 'off';
        if (core.st.remainingUs > 0) return 'active';
        if (core.st.ready) return 'ready';
        return 'charging';
    }

    readyAge(chartUs: number): number { return chartUs - this.enteredUs; }
}

export class ClassicEffectsView {
    private readonly stRoot: Node;
    private readonly stOpacities: readonly UIOpacity[];
    private readonly triggerRect: Box;
    private readonly fill: Sprite;
    private readonly fillOpacity: UIOpacity;
    private readonly background: Sprite;
    private readonly ready: readonly ClipView[];
    private readonly intro: ClipView;
    private readonly fever: ClipView;
    private readonly trigger: Button;
    private readonly hits: readonly { group: Node; tap: ClipView; hold: ClipView }[];

    constructor(boardParent: Node, boardGlow: Node, hudParent: Node, geometry: ClassicPlayGeometry, art: ClassicEffectsArt,
        onActivate: () => void) {
        // The board layer shares the note-lock projection. The HUD takes the same
        // View projection so its clickable area also agrees with the pre-Cocos Android gate.
        const hitRoot = node(boardParent, 'ClassicHitEffects');
        hitRoot.setPosition(-480, 320);
        this.hits = HIT_CENTERS[geometry.keys].map((x, lane) => {
            const group = node(hitRoot, `HitEffect:${lane}`);
            group.setPosition(x, -558);
            const offset: Pair = [-128, -128];
            return { group, tap: art.clip(group, 'EFF_NOTE', offset),
                hold: art.clip(group, 'EFF_NOTE_LONG', offset, { loop: true }) };
        });

        const model = art.model.st;
        const activeBoard = node(boardParent, 'SuperTimeBoardEffects');
        activeBoard.setPosition(-480, 320);
        // The requested single sweep uses the original v layer and its authored keyframes.
        this.intro = art.clip(activeBoard, 'eff_fever_start', model.actors.eff_fever_start, { layer: 'v' });
        const sustain = node(boardGlow, 'SuperTimeSustain');
        sustain.setPosition(-480, 320);
        this.fever = art.clip(sustain, 'eff_fever_board', model.actors.eff_fever_board, { layer: 'base' });
        this.stRoot = node(hudParent, 'PanelSuperTime');
        // The sweep and sustain follow the board geometry. Apply the ST
        // setting once to each independent branch, outside the animated layers.
        this.stOpacities = [this.stRoot, activeBoard, sustain].map(root => root.addComponent(UIOpacity));
        this.triggerRect = model.trigger;
        this.ready = READY_CLIPS.map(name => art.clip(this.stRoot, name, model.actors[name]));
        this.fill = picture(this.stRoot, 'ProgressBarSuperTime', true);
        this.fillOpacity = this.fill.node.addComponent(UIOpacity);
        place(this.fill.node, model.fill);
        this.fill.spriteFrame = art.frame('Gaming_f071');
        this.fill.type = Sprite.Type.FILLED;
        this.fill.fillType = Sprite.FillType.VERTICAL;
        this.background = picture(this.stRoot, 'PictureSuperTimeBarBG', true);
        place(this.background.node, model.background);
        this.background.spriteFrame = art.frame('Gaming_f072');

        const trigger = node(this.stRoot, 'ButtonUseSuperTime');
        place(trigger, model.trigger);
        this.trigger = trigger.addComponent(Button);
        this.trigger.transition = Button.Transition.NONE;
        trigger.on(Button.EventType.CLICK, onActivate);
        this.stRoot.active = false;
    }

    layoutSuperTime(canvas: { width: number; height: number }, rect: StageRect, opacity: number): void {
        const [x, y, width, height] = this.triggerRect;
        const sx = rect.width / width, sy = rect.height / height;
        this.stRoot.setPosition(rect.x - x * sx - canvas.width / 2, canvas.height / 2 - rect.y + y * sy);
        this.stRoot.setScale(sx, sy, 1);
        const alpha = Math.round(opacity * 255 / 100);
        for (const layer of this.stOpacities) layer.opacity = alpha;
    }

    previewSuperTime(): void {
        this.stRoot.active = true;
        this.trigger.node.active = false;
        this.fill.fillRange = 1;
        this.ready.forEach(clip => clip.paint(360_000));
        this.intro.paint(-1);
        this.fever.paint(0);
    }

    paint(core: RoundCore, state: ClassicEffectsState, playing: boolean, video = false): void {
        state.update(core);
        const phase = state.superTimePhase(core);
        this.stRoot.active = phase !== 'off';
        const ready = phase === 'ready' && core.st.mode === 2;
        this.trigger.node.active = ready;
        this.trigger.interactable = ready && playing;
        this.fillOpacity.opacity = video ? 128 : 255;
        this.background.node.active = !video;
        if (this.stRoot.active) {
            const percent = core.st.target ? Math.floor(100 * core.st.charge / core.st.target) : 0;
            const ratio = phase === 'active' ? core.st.remainingUs / ST_ACTIVE_US : Math.min(1, percent / 100);
            const height = this.fill.node.getComponent(UITransform)!.height;
            // Original Mode 5 truncates the moving top cut in design pixels.
            this.fill.fillRange = (height - Math.trunc(height * (1 - ratio))) / height;
        }
        this.ready.forEach(clip => clip.paint(!video && ready ? state.readyAge(core.chartUs) : -1));
        const age = !video && phase === 'active' ? ST_ACTIVE_US - core.st.remainingUs : -1;
        this.intro.paint(age);
        this.fever.paint(age - this.intro.durationUs);
        const zoom = phase === 'active' ? 1.75 : 1.5;
        this.hits.forEach(({ group, tap, hold }, lane) => {
            const tapStamp = state.taps.get(lane);
            const holding = core.holdEffects.find(effect => effect[1] === lane);
            group.setScale(zoom, zoom, 1);
            tap.paint(video || tapStamp === undefined ? -1 : core.chartUs - tapStamp);
            hold.paint(holding === undefined ? -1 : core.chartUs - holding[2]);
        });
    }
}
