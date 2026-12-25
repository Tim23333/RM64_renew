import { BlockInputEvents, Button, Camera, Color, EventTouch, Graphics, Label, Layers, Node, Sprite,
    UIOpacity, UITransform, Vec3 } from 'cc';
import type { Rect, Viewport } from '../../shell/ShellLayout';
import type { ClassicEntryView } from './classic-entry-view';
import { ClassicEffectsView } from './classic-effects';
import { CLASSIC_PLAY_FRAMES, ClassicPlayGeometry } from './classic-play-art';
import type { ClassicPlayArt, ClassicPlayAtlas } from './classic-play-art';
import { classicBackdropRect, classicBoardBounds, classicFeedbackRects, classicGameplayPortrait, classicPauseRect,
    classicSuperTimeRect, DEFAULT_CLASSIC_PANEL, DEFAULT_STAGE_LAYERS, stageRect, stageTransform, STAGE_LAYERS } from './classic-panel-layout';
import type { ClassicPanelSettings, EntryRole, RoundNote, StageLayer, StageTransform } from './round-session';

type Box = readonly [number, number, number, number];
type Actions = {
    readonly change: (draft: ClassicPanelSettings) => void;
    readonly save: (draft: ClassicPanelSettings) => void;
    readonly back: () => void;
    readonly skin: (draft: ClassicPanelSettings) => void;
};
type Preview = { readonly role?: EntryRole; readonly atlas?: ClassicPlayAtlas; readonly message?: string };

const LAYER_NAMES: Record<StageLayer, string> = {
    st: 'ST 条', judgement: '判定', combo: '连击', board: '面板', role: '角色', background: '背景', pause: '暂停按钮',
};
const NIGHT = new Color(16, 23, 41);
const INK = new Color(231, 242, 255);
const DIM = new Color(144, 166, 201);
const PANEL = new Color(16, 26, 58, 246);
const CONTROL = new Color(41, 70, 130);
const SELECTED = new Color(25, 112, 198);
const GOLD = new Color(255, 223, 122);
const LIGHT = new Color(95, 183, 255);
const NOTES: readonly RoundNote[] = [
    [1, 640_000, 490_000, 2, 0, 1, 1, 0, 0, -1, -1, false, false, false, false],
    [2, 370_000, 0, 1, 0, 2, 2, 0, 0, -1, -1, false, false, false, false],
    [3, 250_000, 0, 1, 0, 3, 3, 0, 0, -1, -1, false, false, false, false],
];

export class ClassicPanelView {
    private root?: Node;
    private selected: StageLayer = 'st';
    private expanded = true;

    constructor(private readonly parent: Node, private readonly camera: Camera) {}

    begin(): void {
        this.selected = 'st';
        this.expanded = true;
    }

    present(viewport: Viewport, art: ClassicPlayArt, entry: ClassicEntryView, initial: ClassicPanelSettings | undefined,
        preview: Preview, error: string | undefined, actions: Actions): void {
        this.hide();
        const { canvas, safe } = viewport;
        const root = this.place(this.parent, 'ClassicStageEditor', canvas, canvas);
        root.addComponent(BlockInputEvents);
        this.fill(root, NIGHT, 0);
        this.root = root;

        const drawer = this.box(root, 'StageEditorDrawer', [0, 0, 960, 640]);
        const editorScale = Math.min(safe.width / 960, safe.height / 640);
        drawer.setScale(editorScale, editorScale);
        drawer.setPosition(safe.x + safe.width / 2 - canvas.width / 2, canvas.height / 2 - safe.y - safe.height / 2);
        const grip = this.button(drawer, 'StageEditorToggle', this.expanded ? '▾' : '▴', [451, 293, 58, 32], () => {
            this.expanded = !this.expanded;
            this.present(viewport, art, entry, draft, preview, error, actions);
        }, CONTROL);
        grip.fontSize = 22;

        const tray = this.box(drawer, 'StageEditorTray', [0, 0, 960, 640]);
        tray.active = this.expanded;
        const trayBackground = this.box(tray, 'TrayBackground', [226, 325, 508, 233]);
        trayBackground.addComponent(BlockInputEvents);
        this.fill(trayBackground, PANEL, 7);
        this.button(tray, 'StageEditorExit', '退出', [241, 335, 126, 38], actions.back, CONTROL);
        const message = this.label(tray, 'StageEditorStatus', error ?? preview.message ?? '', [235, 527, 490, 26], 16, GOLD);
        let draft = initial;
        if (!draft) return;

        const scene = this.place(root, 'StageEditorScene', canvas, canvas);
        scene.setSiblingIndex(0);
        const backdrop = entry.mountPreviewBackground(scene);
        const portrait = preview.role ? entry.mountGameplayPortrait(scene, preview.role, [0, 0, 250, 370]) : undefined;
        const geometry = (panel: ClassicPanelSettings) => new ClassicPlayGeometry(4, canvas, classicBoardBounds(viewport, panel));
        const stage = art.mount(scene, geometry(draft), preview.atlas);
        stage.setLaneLights([1, 2]);
        const boardAlpha = stage.root.addComponent(UIOpacity);
        const effects = new ClassicEffectsView(stage.root, stage.boardGlow, scene, geometry(draft), art.effects, () => {});
        effects.previewSuperTime();

        const hud = art.hud.picture(scene, 'GamingHud', 'PictureBG');
        const scaleX = safe.width / 960, scaleY = safe.height / 640;
        this.position(hud.node, { x: safe.x, y: safe.y, width: safe.width, height: 125 * scaleY }, canvas);
        for (let i = 0; i < 23; i++) {
            const slot = art.hud.sprite(scene, `PreviewLife:${i}`, [0, 0, 11, 34], `Gaming:${i === 0 ? 4 : i}`);
            this.position(slot.node, { x: safe.x + (19 + 13 * i) * scaleX, y: safe.y + 20 * scaleY,
                width: 11 * scaleX, height: 34 * scaleY }, canvas);
        }
        const score = this.picture(scene, 'PreviewScore', art, `board:${CLASSIC_PLAY_FRAMES.scoreDigitStart}`);
        this.position(score.node, { x: safe.x + 731 * scaleX, y: safe.y + 23 * scaleY,
            width: 30 * scaleX, height: 33 * scaleY }, canvas);

        const pause = this.picture(scene, 'PreviewPause', art, CLASSIC_PLAY_FRAMES.pause);
        const judge = this.picture(scene, 'PreviewJudgement', art, CLASSIC_PLAY_FRAMES.judgement.bestPerfect);
        const combo = Array.from('6666', (digit, i) =>
            this.picture(scene, `PreviewCombo:${i}`, art, `board:${CLASSIC_PLAY_FRAMES.comboDigitStart + Number(digit)}`));
        const actors = [backdrop, portrait, pause, judge, ...combo];
        for (const actor of actors) actor?.node.addComponent(UIOpacity);
        const [, , judgeWidth, judgeHeight] = art.bounds(CLASSIC_PLAY_FRAMES.judgement.bestPerfect);
        const previewPaint = (panel: ClassicPanelSettings) => {
            const projected = geometry(panel);
            stage.layout(projected);
            stage.drawNotes(NOTES, 0, 1_450_000, 0, false);
            boardAlpha.opacity = this.alpha(panel, 'board');
            effects.layoutSuperTime(canvas, classicSuperTimeRect(viewport, panel), stageTransform(panel, 'st').opacity);
            const backgroundSize = backdrop.spriteFrame!.originalSize;
            this.actor(backdrop, classicBackdropRect(viewport, panel, backgroundSize.width, backgroundSize.height),
                canvas, this.alpha(panel, 'background'));
            if (portrait) {
                const rect = classicGameplayPortrait(viewport, panel);
                this.actor(portrait, rect, canvas, this.alpha(panel, 'role'));
            }
            this.actor(pause, classicPauseRect(viewport, panel), canvas, this.alpha(panel, 'pause'));
            const rects = classicFeedbackRects(viewport, panel, 149, judgeWidth, judgeHeight, combo.length, true);
            this.actor(judge, rects.judgement, canvas, this.alpha(panel, 'judgement'));
            combo.forEach((digit, index) => {
                const { x, y, width, height } = rects.combo;
                this.actor(digit, { x: x + index * width / combo.length, y, width: width / combo.length, height },
                    canvas, this.alpha(panel, 'combo'));
            });
        };

        const setDraft = (next: ClassicPanelSettings) => {
            draft = next;
            actions.change(next);
            refresh();
        };
        const modify = (changes: Partial<StageTransform>) => {
            const next = { ...stageTransform(draft!, this.selected), ...changes };
            setDraft({ ...draft!, layers: { ...(draft!.layers ?? DEFAULT_STAGE_LAYERS), [this.selected]: next } });
        };
        this.button(tray, 'StageEditorReset', '初始化', [415, 335, 130, 38], () => {
            const skinChanged = draft!.skin !== DEFAULT_CLASSIC_PANEL.skin;
            setDraft(DEFAULT_CLASSIC_PANEL);
            if (skinChanged) actions.skin(DEFAULT_CLASSIC_PANEL);
        }, SELECTED);
        this.button(tray, 'StageEditorSave', '保存', [594, 335, 126, 38], () => actions.save(draft!), CONTROL);
        const tabs = STAGE_LAYERS.map((key, i) => this.button(tray, `StageLayer:${key}`, LAYER_NAMES[key],
            [236 + i * 70, 380, 68, 32], () => { this.selected = key; refresh(); }, CONTROL));
        const size = this.slider(tray, 'StageSize', '调整大小', 423, ratio => modify({ size: Math.round(10 * 100 ** ratio) }));
        const opacity = this.slider(tray, 'StageOpacity', '不透明度', 470, ratio => modify({ opacity: Math.round(100 * ratio) }));
        const coordinates = this.label(tray, 'StagePosition', '', [242, 505, 300, 26], 15, DIM);
        for (const [label, x, y, dx, dy] of [
            ['▲', 635, 418, 0, -1], ['◀', 591, 451, -1, 0], ['▶', 680, 451, 1, 0], ['▼', 635, 485, 0, 1],
        ] as const) {
            const arrow = this.button(tray, `StageMove:${label}`, label, [x, y, 40, 34], () => {
                const current = stageTransform(draft!, this.selected);
                modify({ x: current.x + dx, y: current.y + dy });
            }, CONTROL);
            arrow.color = GOLD;
        }
        const skin = this.button(tray, 'StageEditorSkin', '', [537, 500, 92, 29], () => {
            const next: ClassicPanelSettings = { ...draft!, skin: draft!.skin === 'classic' ? 'role' : 'classic' };
            setDraft(next);
            actions.skin(next);
        }, CONTROL);
        skin.fontSize = 15;

        let touch: { id: number; x: number; y: number; base: StageTransform } | undefined;
        const drag = this.place(root, 'StageDrag', canvas, canvas);
        drag.setSiblingIndex(1);
        drag.on(Node.EventType.TOUCH_START, (event: EventTouch) => {
            if (touch) return;
            const id = event.getID();
            if (id === null) return;
            const point = this.world(event);
            touch = { id, x: point.x, y: point.y, base: stageTransform(draft!, this.selected) };
        });
        drag.on(Node.EventType.TOUCH_MOVE, (event: EventTouch) => {
            if (touch?.id !== event.getID()) return;
            const point = this.world(event);
            modify({ x: touch.base.x + 100 * (point.x - touch.x) / canvas.width,
                y: touch.base.y - 100 * (point.y - touch.y) / canvas.height });
        });
        const release = (event: EventTouch) => { if (touch?.id === event.getID()) touch = undefined; };
        drag.on(Node.EventType.TOUCH_END, release);
        drag.on(Node.EventType.TOUCH_CANCEL, release);
        const refresh = () => {
            const hint = this.selected === 'st' ? '位置和大小调整按钮与充能条，不透明度也控制轨道光效' :
                this.selected === 'board' ? 'ST 扫光和持续光效跟随面板移动与缩放' : '';
            message.string = error || preview.message || hint;
            previewPaint(draft!);
            const current = stageTransform(draft!, this.selected);
            size(Math.log10(current.size / 10) / 2, `${current.size}%`);
            opacity(current.opacity / 100, `${current.opacity}%`);
            tabs.forEach((tab, i) => { tab.color = STAGE_LAYERS[i] === this.selected ? LIGHT : INK; });
            coordinates.string = `位置 ${current.x.toFixed(1)}% / ${current.y.toFixed(1)}%`;
            skin.node.parent!.active = this.selected === 'board';
            skin.string = draft!.skin === 'classic' ? '原版皮肤' : '角色皮肤';
        };
        refresh();
    }

    hide(): void {
        this.root?.removeFromParent();
        this.root?.destroy();
        this.root = undefined;
    }

    private slider(parent: Node, name: string, title: string, y: number, update: (ratio: number) => void) {
        this.label(parent, name + 'Title', title, [237, y, 108, 36], 17);
        const meter = this.label(parent, name + 'Value', '', [506, y, 69, 36], 18, LIGHT);
        const track = this.box(parent, name + 'Track', [353, y, 153, 35]);
        const paint = track.addComponent(Graphics);
        const ui = track.getComponent(UITransform)!;
        let touch: number | undefined;
        const apply = (event: EventTouch) => {
            const local = ui.convertToNodeSpaceAR(this.world(event)).x;
            update(Math.max(0, Math.min(1, local / ui.width + .5)));
        };
        track.on(Node.EventType.TOUCH_START, (event: EventTouch) => {
            if (touch !== undefined) return;
            const id = event.getID();
            if (id === null) return;
            touch = id;
            apply(event);
        });
        track.on(Node.EventType.TOUCH_MOVE, (event: EventTouch) => { if (touch === event.getID()) apply(event); });
        const release = (event: EventTouch) => { if (touch === event.getID()) touch = undefined; };
        track.on(Node.EventType.TOUCH_END, release);
        track.on(Node.EventType.TOUCH_CANCEL, release);
        return (ratio: number, text: string) => {
            meter.string = text;
            const start = -ui.width / 2, fill = ratio * ui.width;
            paint.clear();
            paint.fillColor = NIGHT; paint.roundRect(start, -3, ui.width, 6, 3); paint.fill();
            paint.fillColor = LIGHT; paint.rect(start, -3, fill, 6); paint.fill();
            paint.circle(start + fill, 0, 10); paint.fill();
            paint.fillColor = CONTROL; paint.circle(start + fill, 0, 6); paint.fill();
        };
    }

    private world(event: EventTouch): Vec3 {
        const point = event.getLocation();
        return this.camera.screenToWorld(new Vec3(point.x, point.y, 0));
    }

    private alpha(panel: ClassicPanelSettings, key: StageLayer): number {
        return Math.round(stageTransform(panel, key).opacity * 255 / 100);
    }

    private actor(sprite: Sprite, rect: Rect, canvas: Viewport['canvas'], opacity: number): void {
        this.position(sprite.node, rect, canvas);
        sprite.node.getComponent(UIOpacity)!.opacity = opacity;
    }

    private picture(parent: Node, name: string, art: ClassicPlayArt, frame: string): Sprite {
        const sprite = this.box(parent, name, [0, 0, 1, 1]).addComponent(Sprite);
        sprite.trim = false;
        sprite.sizeMode = Sprite.SizeMode.CUSTOM;
        sprite.spriteFrame = art.frame(frame);
        return sprite;
    }

    private place(parent: Node, name: string, rect: Rect, canvas: { width: number; height: number }): Node {
        const node = new Node(name);
        node.layer = Layers.Enum.UI_2D;
        parent.addChild(node);
        node.addComponent(UITransform);
        this.position(node, rect, canvas);
        return node;
    }

    private position(node: Node, { x, y, width, height }: Rect, canvas: { width: number; height: number }): void {
        node.getComponent(UITransform)!.setContentSize(width, height);
        node.setPosition(x + (width - canvas.width) / 2, (canvas.height - height) / 2 - y);
    }

    private box(parent: Node, name: string, [x, y, width, height]: Box): Node {
        return this.place(parent, name, { x, y, width, height }, { width: 960, height: 640 });
    }

    private fill(node: Node, color: Color, radius: number): void {
        const { width, height } = node.getComponent(UITransform)!.contentSize;
        const graphic = node.addComponent(Graphics);
        graphic.fillColor = color;
        graphic.roundRect(-width / 2, -height / 2, width, height, radius);
        graphic.fill();
    }

    private label(parent: Node, name: string, text: string, rect: Box, size: number, color = INK): Label {
        const label = this.box(parent, name, rect).addComponent(Label);
        label.string = text;
        label.fontSize = size;
        label.lineHeight = size + 3;
        label.color = color;
        label.horizontalAlign = Label.HorizontalAlign.CENTER;
        label.verticalAlign = Label.VerticalAlign.CENTER;
        label.overflow = Label.Overflow.SHRINK;
        return label;
    }

    private button(parent: Node, name: string, text: string, rect: Box, press: () => void, color: Color): Label {
        const node = this.box(parent, name, rect);
        this.fill(node, color, 8);
        const tap = node.addComponent(Button);
        tap.transition = Button.Transition.SCALE;
        node.on(Button.EventType.CLICK, press);
        return this.label(node, name + 'Text', text,
            [480 - rect[2] / 2, 320 - rect[3] / 2, rect[2], rect[3]], 19);
    }
}
