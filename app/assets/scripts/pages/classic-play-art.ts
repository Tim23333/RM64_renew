import {
    ImageAsset, JsonAsset, Layers, Mask, Node, Rect, resources, Size,
    Sprite, SpriteFrame, Texture2D, UIOpacity, UITransform,
} from 'cc';
import type { ClassicEffectOptions, RoundNote, ViewBounds } from './round-session';
import { CLASSIC_HOLD_HEAD_FRAMES, CLASSIC_HOLD_STRIP, CLASSIC_PLAY_SPACE, classicNoteAlpha, projectClassicNotes } from './classic-note-poses';
import { ClassicHoldBand } from './classic-hold-band';
import { ClassicEffectsArt } from './classic-effects';
import type { ClassicMotionLayout } from './classic-effects';
import { loadPageResources, OriginalPage } from '../OriginalPage';

export type ClassicKeys = 4 | 5 | 6;
export interface PlayPoint { readonly x: number; readonly y: number }
export interface PlayRect extends PlayPoint { readonly width: number; readonly height: number }
export interface PlaySize { readonly width: number; readonly height: number }
export type PlayQuad = readonly [PlayPoint, PlayPoint, PlayPoint, PlayPoint];

/** Original zero-based atlas indices. Sizes/bounds are available via art.bounds(key). */
export const CLASSIC_PLAY_FRAMES = Object.freeze({
    pressedKey: { 4: [20, 21, 22, 23], 5: [28, 29, 30, 31, 32], 6: [66, 67, 68, 69, 70, 71] },
    pause: 'Gaming:23', pausePressed: 'Gaming:24',
    judgement: { perfect: 'board:57', great: 'board:58', miss: 'board:56', bestPerfect: 'board:77' },
    comboDigitStart: 46, scoreDigitStart: 59,
});

const TABLE = {
    4: { left0: [424, 453, 481, 510], left558: [28, 260, 492, 723], width0: 25, width558: 212,
        touchEdges: [0, 260, 480, 703, 960],
        separators: [[450, 455, 261, 266], [478, 483, 478, 483], [508, 513, 698, 703]] },
    5: { left0: [423, 446, 469, 493, 516], left558: [20, 203, 392, 582, 766], width0: 20, width558: 173,
        touchEdges: [0, 206, 388, 570, 753, 960],
        separators: [[444, 448, 208, 212], [467, 471, 388, 392], [491, 495, 568, 572], [513, 517, 746, 750]] },
    6: { left0: [423, 441, 462, 481, 500, 517], left558: [12, 165, 323, 483, 638, 794], width0: 16, width558: 153,
        touchEdges: [0, 176, 327, 480, 629, 782, 960],
        separators: [[440, 445, 178, 183], [461, 465, 328, 332], [478, 482, 477, 481], [498, 502, 625, 629], [516, 521, 775, 780]] },
} as const;
const BOARD_BASE = { 4: 37, 5: 39, 6: 41 } as const;
const lerp = (a: number, b: number, t: number) => a + (b - a) * t;

/** Geometry only. x-right/y-down. board is EXACTLY the rectangle submitted to Android board().
 * This affine map intentionally does not apply a second fit/letterbox or change input policy.
 * V4A §1: separator 521, note lock 558, design viewport 960x640 are distinct consumers.
 */
export class ClassicPlayGeometry {
    readonly board: ViewBounds;
    readonly canvas: PlaySize;
    readonly rect: PlayRect;

    constructor(readonly keys: ClassicKeys, canvas: PlaySize, board: ViewBounds) {
        if (keys !== 4 && keys !== 5 && keys !== 6) throw new Error('Classic stage requires 4/5/6K');
        if (!Number.isFinite(canvas.width) || !Number.isFinite(canvas.height) || canvas.width <= 0 || canvas.height <= 0 ||
                ![board.left, board.top, board.right, board.bottom].every(Number.isFinite) ||
                board.left >= board.right || board.top >= board.bottom) throw new Error('Invalid Android View board rectangle');
        this.canvas = Object.freeze({ ...canvas });
        this.board = Object.freeze({ ...board });
        this.rect = Object.freeze({ x: board.left * canvas.width, y: board.top * canvas.height,
            width: (board.right - board.left) * canvas.width, height: (board.bottom - board.top) * canvas.height });
    }

    /** Canvas top-left pixels; Hold/Slide endpoints and diagnostics must use this same map. */
    project(x: number, y: number): PlayPoint {
        return { x: this.rect.x + x * this.rect.width / 960, y: this.rect.y + y * this.rect.height / 640 };
    }

    unproject(x: number, y: number): PlayPoint {
        return { x: (x - this.rect.x) * 960 / this.rect.width, y: (y - this.rect.y) * 640 / this.rect.height };
    }

    projectRect(rect: PlayRect): PlayRect {
        return { ...this.project(rect.x, rect.y), width: rect.width * this.rect.width / 960,
            height: rect.height * this.rect.height / 640 };
    }

    lane(lane: number, y: number): { left: number; center: number; width: number; y: number } {
        if (!Number.isInteger(lane) || lane < 0 || lane >= this.keys || !Number.isFinite(y)) throw new Error('Invalid Classic lane pose');
        const table = TABLE[this.keys];
        const t = y / CLASSIC_PLAY_SPACE.noteLockY;
        const left = lerp(table.left0[lane], table.left558[lane], t);
        const width = lerp(table.width0, table.width558, t);
        return { left, center: left + width / 2, width, y };
    }

    /** Original table quads in TL,TR,BR,BL order. Not uniform boundaries and not touch bins. */
    separatorQuads(): readonly PlayQuad[] {
        return TABLE[this.keys].separators.map(([a, b, c, d]) => [
            { x: a, y: 0 }, { x: b, y: 0 }, { x: d, y: 521 }, { x: c, y: 521 },
        ] as const);
    }

    judgementCenters(): readonly PlayPoint[] {
        return Array.from({ length: this.keys }, (_, lane) => this.project(this.lane(lane, 558).center, 558));
    }

    /** Board hit bins before native touch ownership. X is half-open; Y includes both ends within the screen. */
    bridgeLaneAt(x: number, y: number): number {
        const b = this.board;
        // The JNI board and Android MotionEvent coordinates use Java float.
        const f = Math.fround;
        const left = f(b.left), right = f(b.right), nx = f(x), ny = f(y);
        if (!(nx >= left && nx < right && nx >= 0 && nx < 1 && ny >= f(b.top) && ny <= f(b.bottom) && ny >= 0 && ny <= 1)) return -1;
        const width = f(right - left);
        const edges = TABLE[this.keys].touchEdges;
        for (let lane = 0; lane < this.keys - 1; ++lane) {
            const edge = f(left + f(width * f(edges[lane + 1] / CLASSIC_PLAY_SPACE.width)));
            if (nx < edge) return lane;
        }
        return this.keys - 1;
    }
}

type RectData = readonly [number, number, number, number];
interface ArtLayout { frames: Record<string, RectData>; sourceBounds: Record<string, RectData> }
function load<T extends ImageAsset | JsonAsset>(path: string, type: new () => T): Promise<T> {
    return new Promise((resolve, reject) => resources.load(path, type, (error, value) => {
        if (error) reject(error);
        else resolve(value as T);
    }));
}

export class ClassicPlayAtlas {
    private readonly frames = new Map<string, SpriteFrame>();
    private readonly texture = new Texture2D();

    static async load(path: string): Promise<ClassicPlayAtlas> {
        const [layout, image] = await Promise.all([load(path + '/layout', JsonAsset), load(path + '/presentation', ImageAsset)]);
        return new ClassicPlayAtlas(layout.json as unknown as ArtLayout, image);
    }

    private constructor(private readonly layout: ArtLayout, private readonly image: ImageAsset) {
        image.addRef();
        this.texture.image = image;
    }

    frame(key: string): SpriteFrame {
        const cached = this.frames.get(key);
        if (cached) return cached;
        const [x, y, w, h] = this.layout.frames[key];
        const frame = new SpriteFrame();
        frame.reset({ texture: this.texture, rect: new Rect(x, y, w, h), originalSize: new Size(w, h) });
        this.frames.set(key, frame);
        return frame;
    }

    bounds(key: string): RectData { return this.layout.sourceBounds[key]; }

    dispose(): void {
        for (const frame of this.frames.values()) frame.destroy();
        this.frames.clear();
        this.texture.destroy();
        this.image.decRef();
    }
}

/** Common board, effects and HUD; a round may supply one admitted role atlas. */
export class ClassicPlayArt {
    static async load(): Promise<ClassicPlayArt> {
        const [sheet, effects, hud, roleSkills, finish] = await loadPageResources(own => Promise.all([
            own(ClassicPlayAtlas.load('classic-play'), art => art.dispose()),
            own(ClassicEffectsArt.load(), art => art.dispose()),
            own(OriginalPage.open('classic-hud'), art => art.close()),
            own(OriginalPage.open('classic-role-skills'), art => art.close()),
            own(ClassicEffectsArt.load<ClassicMotionLayout>('classic-finish'), art => art.dispose()),
        ]));
        return new ClassicPlayArt(sheet, effects, hud, roleSkills, finish);
    }

    private constructor(private readonly sheet: ClassicPlayAtlas, readonly effects: ClassicEffectsArt,
        readonly hud: OriginalPage, readonly roleSkills: OriginalPage,
        readonly finish: ClassicEffectsArt<ClassicMotionLayout>) {}

    mount(parent: Node, geometry: ClassicPlayGeometry, roleArt?: ClassicPlayAtlas): ClassicPlayStage {
        return new ClassicPlayStage(parent, geometry, this, roleArt);
    }

    frame(key: string): SpriteFrame { return this.sheet.frame(key); }
    bounds(key: string): RectData { return this.sheet.bounds(key); }

    dispose(): void {
        this.finish.dispose();
        this.roleSkills.close();
        this.hud.close();
        this.effects.dispose();
        this.sheet.dispose();
    }
}

function layer(parent: Node, name: string): Node {
    const node = new Node(name);
    node.layer = Layers.Enum.UI_2D;
    parent.addChild(node);
    node.addComponent(UITransform).setContentSize(960, 640);
    return node;
}

/** Parent must be the centered full-View canvas coordinate space used for geometry.canvas.
 * Descendants use design-space Cocos coordinates (x-480,320-y), under the same board transform.
 * Key actors sit below the moving note actors. Track glow and separators remain behind both.
 */
export class ClassicPlayStage {
    readonly root: Node;
    readonly boardGlow: Node;
    private readonly noteLayer: Node;
    private readonly holdLayer: Node;
    private readonly base: Sprite;
    private readonly dividers: Sprite;
    private readonly keys: Sprite;
    private readonly highlights: readonly { track: Sprite; key: Sprite }[];
    private readonly foldKeys: readonly Sprite[];
    private readonly notes = new Map<string, Sprite>();
    private readonly holds = new Map<number, ClassicHoldBand>();
    private geometry: ClassicPlayGeometry;

    constructor(parent: Node, geometry: ClassicPlayGeometry, private readonly art: ClassicPlayArt,
        private readonly roleArt?: ClassicPlayAtlas) {
        this.geometry = geometry;
        this.root = layer(parent, 'ClassicPlayArt');
        this.root.addComponent(Mask).type = Mask.Type.GRAPHICS_RECT;
        this.base = this.picture(this.root, 'Base');
        this.base.node.addComponent(UIOpacity);
        this.boardGlow = layer(this.root, 'BoardGlow');
        const trackLights = layer(this.root, 'TrackLights');
        this.dividers = this.picture(this.root, 'Separators');
        this.keys = this.picture(this.root, 'KeyForeground');
        this.keys.node.addComponent(UIOpacity);
        const pressedKeys = layer(this.root, 'PressedKeys');
        const foldKeys = layer(this.root, 'FoldKeys');
        this.holdLayer = layer(this.root, 'HoldRibbons');
        this.noteLayer = layer(this.root, 'Notes');
        this.highlights = CLASSIC_PLAY_FRAMES.pressedKey[geometry.keys].map((frame, lane) => {
            const track = this.picture(trackLights, `TrackGlow:${lane}`);
            const key = this.picture(pressedKeys, `PressedKey:${lane}`);
            this.source(track, `track-glow:${geometry.keys}:${lane}`);
            key.spriteFrame = this.boardFrame(`NoteBoard1:${frame}`);
            const { left, width } = geometry.lane(lane, CLASSIC_PLAY_SPACE.noteLockY);
            this.place(key, { x: left, y: 530, width, height: 66 });
            track.node.active = key.node.active = false;
            return { track, key };
        });
        this.foldKeys = CLASSIC_HOLD_HEAD_FRAMES[geometry.keys].map((frame, lane) => {
            const key = this.picture(foldKeys, `FoldKey:${lane}`);
            key.spriteFrame = this.boardFrame(`NoteBoard1:${frame}`);
            const { left, width } = geometry.lane(lane, CLASSIC_PLAY_SPACE.noteLockY);
            this.place(key, { x: left, y: 525, width, height: 66 });
            key.node.active = false;
            return key;
        });
        this.layout(geometry);
    }

    setLaneLights(held: readonly number[], video = false): void {
        // Video can have white or neon frames. Retain subdued lane material beneath the chart
        // and a solid key silhouette; the original's full track flashes stay suppressed.
        this.base.node.getComponent(UIOpacity)!.opacity = video ? 154 : 255;
        this.keys.node.getComponent(UIOpacity)!.opacity = video ? 205 : 255;
        this.highlights.forEach(({ track, key }, lane) => {
            const pressed = held.includes(lane);
            track.node.active = pressed && !video;
            key.node.active = pressed && !video;
        });
    }

    setFoldKeys(lanes: readonly number[]): void {
        this.foldKeys.forEach((key, lane) => { key.node.active = lanes.includes(lane); });
    }

    /** Resize with the same board you send to Android. A key-count change requires a new stage. */
    layout(geometry: ClassicPlayGeometry): void {
        if (geometry.keys !== this.geometry.keys) throw new Error('Remount stage when Classic key count changes');
        this.geometry = geometry;
        const { rect, canvas, keys } = geometry;
        this.root.setPosition(rect.x + rect.width / 2 - canvas.width / 2, canvas.height / 2 - rect.y - rect.height / 2);
        this.root.setScale(rect.width / 960, rect.height / 640, 1);
        const base = BOARD_BASE[keys];
        this.source(this.base, `NoteBoard2:${base}`);
        this.source(this.dividers, `dividers:${keys}`);
        this.source(this.keys, `NoteBoard2:${base + 1}`);
    }

    drawNotes(notes: readonly RoundNote[], chartUs: number, travelUs: number,
        effect: ClassicEffectOptions['gameEffect'], customScroll: boolean): void {
        const poses = projectClassicNotes(notes, chartUs, travelUs, this.geometry, customScroll);
        const activeHolds = new Set<number>();
        for (const pose of poses.holds) {
            activeHolds.add(pose.noteId);
            let band = this.holds.get(pose.noteId);
            if (!band) {
                band = layer(this.holdLayer, `Note:${pose.horizontal ? 'slide-band' : 'hold-body'}:${pose.noteId}`).addComponent(ClassicHoldBand);
                band.sizeMode = Sprite.SizeMode.CUSTOM;
                if (effect) band.node.addComponent(UIOpacity);
                this.holds.set(pose.noteId, band);
            }
            band.setPose(pose);
            const frame = pose.gray ? this.art.frame(pose.horizontal ? 'NoteBoard1:9' : 'NoteBoard1:10') : this.boardFrame(CLASSIC_HOLD_STRIP);
            if (band.spriteFrame !== frame) {
                frame.packable = false;
                band.spriteFrame = frame;
            }
            if (effect) band.node.getComponent(UIOpacity)!.opacity = classicNoteAlpha(effect, pose.visibilityY);
        }
        for (const [id, band] of this.holds) {
            if (!activeHolds.has(id)) {
                band.node.removeFromParent();
                band.node.destroy();
                this.holds.delete(id);
            }
        }
        const seen = new Set<string>();
        for (const { id, frame, rect, visibilityY, gray } of poses.sprites) {
            seen.add(id);
            let sprite = this.notes.get(id);
            if (!sprite) {
                sprite = this.picture(this.noteLayer, `Note:${id}`);
                if (effect) sprite.node.addComponent(UIOpacity);
                this.notes.set(id, sprite);
            }
            const texture = gray ? this.art.frame(frame) : this.boardFrame(frame);
            if (sprite.spriteFrame !== texture) sprite.spriteFrame = texture;
            this.place(sprite, rect);
            if (effect) sprite.node.getComponent(UIOpacity)!.opacity = classicNoteAlpha(effect, visibilityY);
        }
        for (const [id, sprite] of this.notes) {
            if (!seen.has(id)) { sprite.node.removeFromParent(); sprite.node.destroy(); this.notes.delete(id); }
        }
    }

    dispose(): void {
        this.root.removeFromParent();
        this.root.destroy();
        this.notes.clear();
        this.holds.clear();
    }

    private picture(parent: Node, name: string): Sprite {
        const sprite = layer(parent, name).addComponent(Sprite);
        sprite.sizeMode = Sprite.SizeMode.CUSTOM;
        sprite.trim = false;
        return sprite;
    }

    private source(sprite: Sprite, key: string): void {
        const source = this.roleArt && (key.startsWith('NoteBoard2:') || key.startsWith('dividers:')) ? this.roleArt : this.art;
        sprite.spriteFrame = source.frame(key);
        const [x, y, width, height] = source.bounds(key);
        this.place(sprite, { x, y, width, height });
    }

    private boardFrame(key: string): SpriteFrame {
        return (this.roleArt ?? this.art).frame(key);
    }

    private place(sprite: Sprite, rect: PlayRect): void {
        sprite.node.setPosition(rect.x + rect.width / 2 - 480, 320 - rect.y - rect.height / 2);
        sprite.node.getComponent(UITransform)!.setContentSize(rect.width, rect.height);
    }
}
