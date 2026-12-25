import { _decorator, BlockInputEvents, Button, Color, EventTouch, Label, Mask, Node, ScrollView, Sprite, Touch, UITransform, Vec2 } from 'cc';
import type { Viewport } from '../../shell/ShellLayout';
import { OriginalPage } from '../OriginalPage';
import type { RectData } from '../OriginalPage';
import type { ClassicRolePreferences } from './round-session';

const VISIBLE_CARDS = 4;
const DOUBLE_TAP_MS = 350;
const OVERLAY_SCALE = 3;
const FONT_FAMILY = '"Microsoft YaHei", "Noto Sans CJK SC", "PingFang SC", sans-serif';
type Role = ClassicRolePreferences['roles'][number];
type Skill = NonNullable<Role['skills']>[number];

function inside(width: number, height: number, [x, y, w, h]: RectData): RectData {
    return [480 - width / 2 + x, 320 - height / 2 + y, w, h];
}

// Cocos normally cancels a card after seven UI units in any direction.
// Wait for a deliberate horizontal drag, while tolerating more vertical drift.
// Once a drag starts, ScrollView owns cancellation, inertia and snapping.
@_decorator.ccclass('ClassicRoleScroll')
class ClassicRoleScroll extends ScrollView {
    protected override _onTouchMoved(event: EventTouch, captureListeners?: Node[]): void {
        if (!this._touchMoved && event.touch) {
            const start = event.touch.getUIStartLocation();
            const point = event.touch.getUILocation();
            if (Math.abs(point.x - start.x) <= 12 && Math.abs(point.y - start.y) <= 18) return;
        }
        super._onTouchMoved(event, captureListeners);
    }

    protected override _handleReleaseLogic(touch: Touch): void {
        // ScrollView otherwise includes the final UP delta in its fling velocity.
        if (this._touchMoved || this.isScrolling()) super._handleReleaseLogic(touch);
        else this._onScrollBarTouchEnded();
    }
}

export class ClassicRoleView {
    private art?: OriginalPage;
    private overlay?: OriginalPage;
    private root?: Node;
    private firstVisible = 0;
    private listOffset = 0;
    private lastTap?: { readonly id: number; readonly at: number };
    private updateCardSelection?: (id: number) => void;
    private disposed = false;

    constructor(private readonly parent: Node) {}

    async load(): Promise<void> {
        if (this.art) return;
        const [art, overlay] = await Promise.all([
            OriginalPage.open('classic-entry'),
            OriginalPage.open('role-184/shared'),
        ]);
        if (this.disposed || this.art) {
            art.close();
            overlay.close();
        } else {
            this.art = art;
            this.overlay = overlay;
        }
    }

    present(viewport: Viewport, state: ClassicRolePreferences | undefined, error: string | undefined,
        detailId: number | undefined, choose: (id: number, inspect: boolean) => void,
        mountHeader: (root: Node, background: boolean) => void): void {
        const initialize = !this.root;
        this.clear();
        const detail = detailId === undefined ? undefined : state?.roles.find(role => role.id === detailId);
        if (detail) {
            this.lastTap = undefined;
            this.detail(viewport, detail, mountHeader);
            return;
        }
        const art = this.art!;
        const source = 'RoleMainUI';
        const { root, stage, extra } = this.mountPage(art, viewport, source);
        const edge = Math.max(14, 45 - extra * .08);
        const expansion = 960 + extra - 2 * edge - 870;
        const left = edge - 45 - extra / 2;
        const extend = ([x, y, w, h]: RectData): RectData => [x + left, y, w + expansion, h];
        this.decor(stage, 'PanelMain', extend(art.rect(source, 'PanelMain')), 'role-window-frame');
        this.title(art, stage, source, '角色选择');
        if (state) this.cards(art, stage, extend(art.rect(source, 'ListBoxAdvRole')), state, initialize, choose);
        if (error) this.label(art, stage, 'RoleError', [118, 605, 724, 28], error, 18, '#e5f6ff', false);
        mountHeader(root, true);
    }

    private mountPage(art: OriginalPage, viewport: Viewport, source: string): { root: Node; stage: Node; extra: number } {
        const { canvas, safe } = viewport;
        const root = art.box(this.parent, source, inside(canvas.width, canvas.height, [0, 0, canvas.width, canvas.height]));
        root.addComponent(BlockInputEvents);
        this.root = root;
        const cover = Math.max(canvas.width / 960, canvas.height / 640);
        art.sprite(root, 'RoleBackground', [480 - 480 * cover, 320 - 320 * cover, 960 * cover, 640 * cover],
            art.control(source, 'FixedWindow1').image!);
        const stage = art.box(root, 'RoleContent', [0, 0, 960, 640]);
        const margin = Math.max(safe.x, canvas.width - safe.x - safe.width);
        const width = canvas.width - 2 * margin;
        const scale = Math.min(width / 960, safe.height / 640);
        stage.setScale(scale, scale);
        stage.setPosition(0, canvas.height / 2 - safe.y - safe.height / 2);
        const extra = viewport.profile === 'phone' ? Math.max(0, width / scale - 960) : 0;
        return { root, stage, extra };
    }

    private title(art: OriginalPage, stage: Node, source: string, text: string, dx = 0): void {
        for (const name of ['Picture5', 'Picture4', 'Picture3']) {
            const control = art.control(source, name);
            art.sprite(stage, name, this.move(control.rect, dx), control.image!);
        }
        const control = art.control(source, 'LabelTitle');
        this.label(art, stage, 'LabelTitle', this.move(control.rect, dx), text, control.font!, '#ffffff', true);
    }

    private detail(viewport: Viewport, role: Role, mountHeader: (root: Node, background: boolean) => void): void {
        const art = this.art!;
        const source = 'RoleInfoUI';
        const { root, stage, extra } = this.mountPage(art, viewport, source);
        const left = -extra / 2, middleWidth = extra * .58, rightWidth = extra - middleWidth;
        const right = left + middleWidth, rightCenter = right + rightWidth / 2;
        const nameplate = art.control(source, 'PictureNameBG');
        art.sprite(stage, 'PictureNameBG', this.move(nameplate.rect, left), nameplate.image!);
        this.decor(stage, 'PanelBase', this.move(art.rect(source, 'PanelBase'), left, middleWidth), 'role-base-frame');
        this.decor(stage, 'PanelUpgrade', this.move(art.rect(source, 'PanelUpgrade'), right, rightWidth), 'role-window-frame');
        this.decor(stage, 'PictureLine', this.move([718, 330, 219, 1], right, rightWidth), 'role-upgrade-divider');
        this.title(art, stage, source, '升级效果', rightCenter);
        this.portrait(stage, this.move(art.rect(source, 'PictureRole'), left), role.id);
        for (const [name, value] of [['LabelName', role.name], ['LabelLevel', `Lv.${role.level}`]]) {
            const control = art.control(source, name);
            this.label(art, stage, name, this.move(control.rect, left), value, control.font!,
                name === 'LabelName' ? '#ffc876' : '#ffffff', false);
        }
        if (role.noteDescription) {
            this.decor(stage, 'RoleNoteChip', this.move([36, 537, 267, 44], left), 'role-note-chip');
            this.label(art, stage, 'LabelNoteDesc', this.move([36, 540, 267, 40], left), role.noteDescription,
                20, '#e5f6ff', false);
        }
        const special = role.skills?.filter(skill => skill.type === 2) ?? [];
        const base = role.skills?.filter(skill => skill.type === 1) ?? [];
        const atMaxLevel = role.level >= role.maxLevel;
        this.skillList(art, stage, 'RoleSpecialList', this.move(art.rect(source, 'PanelSpecial'), left, middleWidth),
            special, 'special', atMaxLevel);
        this.skillList(art, stage, 'RoleBaseList', this.move([323, 440, 355, 135], left, middleWidth),
            base, 'base', atMaxLevel);
        this.skillList(art, stage, 'ListUpgradeSpecial', this.move([707, 190, 240, 135], right, rightWidth),
            special, 'effect');
        this.skillList(art, stage, 'ListUpgradeBase', this.move([707, 350, 240, 135], right, rightWidth),
            base, 'effect');
        if (atMaxLevel) {
            const placement = this.move([733, 490, 199, 89], rightCenter);
            this.decor(stage, 'RoleMaxLevelPlate', placement, 'role-max-level');
            this.label(art, stage, 'RoleMaxLevel', placement, '等级已满', 25, '#ffffff', true);
        }
        mountHeader(root, true);
    }

    private skillList(art: OriginalPage, stage: Node, name: string, bounds: RectData,
        skills: readonly Skill[], display: 'special' | 'base' | 'effect', atMaxLevel = false): void {
        const [, , width, height] = bounds;
        const special = display === 'special';
        const rowHeight = special ? 105 : display === 'base' ? 40 : 45;
        const list = art.box(stage, name, bounds);
        list.addComponent(Mask).type = Mask.Type.GRAPHICS_RECT;
        const scroll = list.addComponent(ScrollView);
        scroll.horizontal = false;
        scroll.elastic = false;
        const content = art.box(list, 'Content', [0, 0, width, Math.max(height, skills.length * rowHeight)]);
        content.getComponent(UITransform)!.setAnchorPoint(0, 1);
        content.setPosition(-width / 2, height / 2);
        scroll.content = content;
        for (const [index, skill] of skills.entries()) {
            const y = 320 + index * rowHeight;
            const row = art.box(content, `RoleSkill:${skill.id}`, [480, y, width, rowHeight]);
            const local = (rect: RectData) => inside(width, rowHeight, rect);
            const value = `${skill.value}${skill.unit ?? ''}`;
            if (display === 'effect') {
                const textWidth = skill.unit ? width - 100 : width - 20;
                this.label(art, row, 'EffectName', local([10, 0, textWidth, skill.scope ? 25 : 40]),
                    skill.effect ?? skill.name, 19, '#ebf5ff', false).horizontalAlign = Label.HorizontalAlign.LEFT;
                if (skill.unit) {
                    this.label(art, row, 'EffectValue', local([width - 87, 0, 77, skill.scope ? 25 : 40]),
                        value, 19, '#ffe0a1', true).horizontalAlign = Label.HorizontalAlign.RIGHT;
                }
                if (skill.scope) {
                    this.label(art, row, 'EffectScope', local([10, 25, width - 20, 18]), skill.scope,
                        14, '#b9cbea', false).horizontalAlign = Label.HorizontalAlign.LEFT;
                }
                continue;
            }
            if (special) this.decor(row, 'SkillSurface', local([0, 0, width, 91]), 'role-skill-ready');
            const trackX = special ? 130 : 115;
            const trackWidth = width - trackX - (special ? 24 : 12);
            this.decor(row, 'SkillTrack', local([trackX, 15, trackWidth, 18]), 'role-property-track');
            if (atMaxLevel) {
                this.decor(row, 'SkillFill', local([trackX + 4, 19, trackWidth - 8, 10]), 'role-property-fill');
            }
            this.label(art, row, 'SkillName', local(special ? [20, 5, 104, 40] : [15, 10, 96, 30]),
                skill.name, special ? 23 : 18, '#ebf5ff', true)
                .horizontalAlign = Label.HorizontalAlign.LEFT;
            this.label(art, row, 'SkillValue', local(special ? [30, 50, 100, 30] : [width - 138, 8, 122, 30]),
                value, special ? 23 : 18, '#ffe0a1', true);
            if (special && skill.scope) this.label(art, row, 'SkillScope', local([146, 50, 215, 30]),
                skill.scope, 16, '#b9cbea', false);
        }
    }

    private cards(art: OriginalPage, stage: Node, bounds: RectData, state: ClassicRolePreferences,
        initialize: boolean, choose: (id: number, inspect: boolean) => void): void {
        const listName = 'ListBoxAdvRole';
        const template = 'RoleSelectListItem';
        const [, , width, height] = bounds;
        const [,, sourceWidth, cardH] = art.rect(template, template);
        const cardW = width / VISIBLE_CARDS, extra = cardW - sourceWidth;
        const list = art.box(stage, listName, bounds);
        list.addComponent(Mask).type = Mask.Type.GRAPHICS_RECT;
        const scroll = list.addComponent(ClassicRoleScroll);
        scroll.vertical = false;
        scroll.elastic = false;
        const contentWidth = Math.max(width, state.roles.length * cardW);
        const content = art.box(list, 'Content', [0, 0, contentWidth, height]);
        content.getComponent(UITransform)!.setAnchorPoint(0, 1);
        content.setPosition(-width / 2, height / 2);
        scroll.content = content;

        const updateCards = new Map<number, (selected: boolean) => void>();
        const wide = extra > 0;
        const idle = art.control(template, 'PictureBG0');
        const highlighted = art.control(template, 'PictureBG1');
        const namePlate = art.control(template, 'PicNameBG');
        const line = art.control(template, 'PictureLine');
        const mark = art.control(template, 'PictureSelect');
        const [markX, markY, markW, markH] = mark.rect;
        const badgeScale = .84;
        const badgeWidth = markW * badgeScale;
        const badgeX = markX + extra + markW - badgeWidth;
        const [nameX, nameY, plateWidth, plateHeight] = this.move(namePlate.rect, extra / 2);
        const nameCenter = nameX + plateWidth / 2;
        const nameWidth = Math.min(plateWidth - 8, 2 * (badgeX - 4 - nameCenter));
        const normalFace = wide ? 'role-card-normal' : idle.image!;
        const selectedFace = wide ? 'role-card-selected' : highlighted.image!;
        const pressedFace = wide ? 'role-card-pressed' : selectedFace;
        for (const [index, role] of state.roles.entries()) {
            let selected = state.selectedRoleId === role.id;
            const card = art.box(content, `Role:${role.id}`, [480 + index * cardW, 320, cardW, cardH]);
            const local = (rect: RectData) => inside(cardW, cardH, rect);
            const face = selected ? selectedFace : normalFace;
            const sprite = wide ? this.decor(card, 'RoleCardSurface', local(this.move(idle.rect, 0, extra)), face) :
                art.sprite(card, 'RoleCardSurface', local(idle.rect), face);
            const showFace = (image: string) => {
                if (wide) this.setFrame(this.overlay!, sprite, image, this.overlay!.rect('Slice', image));
                else art.setPicture(sprite, image);
            };
            art.sprite(card, 'PicNameBG', local([nameX, nameY, plateWidth, plateHeight]), namePlate.image!);
            art.sprite(card, 'PictureLine', local(this.move(line.rect, 0, extra)), line.image!);
            this.portrait(card, local(this.move(art.rect(template, 'PictureRole'), extra / 2)), role.id);
            const nameLabel = art.control(template, 'LabelName'), level = art.control(template, 'LabelLevel');
            this.label(art, card, 'LabelName', local([nameCenter - nameWidth / 2, nameY, nameWidth, plateHeight]),
                role.name, nameLabel.font!, '#ffc876', true);
            const [levelX, levelY, , levelH] = level.rect;
            this.label(art, card, 'LabelLevel', local([levelX, levelY, 58, levelH]), `Lv${role.level}`, level.font!, '#ffffff', true)
                .horizontalAlign = Label.HorizontalAlign.LEFT;
            const atMaxLevel = role.level >= role.maxLevel;
            this.decor(card, 'PanelBar', local(this.move([73, 60, 120, 18], 0, extra)), 'role-property-track');
            if (atMaxLevel) {
                this.decor(card, 'ProgressBarLevel', local(this.move([77, 64, 112, 10], 0, extra)), 'role-property-fill');
            }
            if (role.description) {
                const description = this.label(art, card, 'LabelDesc', local(this.move([15, 325, 180, 58], 0, extra)),
                    role.description, 18, '#ffffff', false);
                description.enableWrapText = true;
                description.overflow = Label.Overflow.CLAMP;
                description.lineHeight = 19;
            }
            if (atMaxLevel) {
                art.sprite(card, 'RoleMaxLevelPlate', local(this.move([20, 380, 170, 70], extra / 2)), 'RoleMainUI:9');
                this.label(art, card, 'RoleMaxLevel', local(this.move([40, 398, 125, 35], extra / 2)),
                    '等级已满', 24, '#ffffff', true);
            }
            const badge = art.sprite(card, 'PictureSelect', local([badgeX, markY, badgeWidth, markH * badgeScale]), mark.image!);
            badge.node.active = selected;
            const restore = () => showFace(selected ? selectedFace : normalFace);
            updateCards.set(role.id, value => {
                if (selected === value) return;
                selected = value;
                badge.node.active = selected;
                restore();
            });
            if (role.selectable) {
                const button = card.addComponent(Button);
                button.transition = Button.Transition.NONE;
                card.on(Node.EventType.TOUCH_START, () => showFace(pressedFace));
                card.on(Node.EventType.TOUCH_END, restore);
                card.on(Node.EventType.TOUCH_CANCEL, () => {
                    restore();
                    this.lastTap = undefined;
                });
                card.on(Button.EventType.CLICK, () => {
                    const now = performance.now();
                    const inspect = this.lastTap?.id === role.id && now - this.lastTap.at <= DOUBLE_TAP_MS;
                    this.lastTap = inspect ? undefined : { id: role.id, at: now };
                    this.listOffset = Math.max(0, -scroll.getScrollOffset().x);
                    choose(role.id, inspect);
                });
            }
        }
        let selectedId = state.selectedRoleId;
        this.updateCardSelection = id => {
            updateCards.get(selectedId)?.(false);
            updateCards.get(id)?.(true);
            selectedId = id;
        };
        const last = Math.max(0, state.roles.length - VISIBLE_CARDS);
        const go = (index: number, duration = 0) => {
            this.firstVisible = Math.min(last, Math.max(0, index));
            this.listOffset = this.firstVisible * cardW;
            scroll.scrollToOffset(new Vec2(this.listOffset, 0), duration);
        };
        list.on(ScrollView.EventType.SCROLL_ENDED, () => {
            const distance = -scroll.getScrollOffset().x;
            const index = Math.min(last, Math.max(0, Math.round(distance / cardW)));
            if (index !== this.firstVisible) this.lastTap = undefined;
            if (Math.abs(distance - index * cardW) > .5) go(index, .12);
            else {
                this.firstVisible = index;
                this.listOffset = distance;
            }
        });
        const selectedIndex = state.roles.findIndex(role => role.id === state.selectedRoleId);
        if (initialize) go(Math.floor(Math.max(0, selectedIndex) / VISIBLE_CARDS) * VISIBLE_CARDS);
        else scroll.scrollToOffset(new Vec2(Math.min(last * cardW, this.listOffset), 0), 0);
    }

    private move([x, y, w, h]: RectData, dx: number, dw = 0): RectData {
        return [x + dx, y, w + dw, h];
    }

    private decor(parent: Node, name: string, rect: RectData, image: string): Sprite {
        const art = this.overlay!;
        const sprite = art.sprite(parent, name, rect, image);
        const slice = art.rect('Slice', image);
        if (slice.some(value => value !== 0)) {
            sprite.node.getComponent(UITransform)!.setContentSize(rect[2] * OVERLAY_SCALE, rect[3] * OVERLAY_SCALE);
            sprite.node.setScale(1 / OVERLAY_SCALE, 1 / OVERLAY_SCALE);
            this.setFrame(art, sprite, image, slice);
        }
        return sprite;
    }

    private setFrame(art: OriginalPage, sprite: Sprite, image: string, [left, top, right, bottom]: RectData): void {
        art.setPicture(sprite, image);
        const frame = sprite.spriteFrame!;
        frame.insetLeft = left;
        frame.insetTop = top;
        frame.insetRight = right;
        frame.insetBottom = bottom;
        sprite.type = Sprite.Type.SLICED;
    }

    private label(art: OriginalPage, parent: Node, name: string, rect: RectData, text: string,
        size: number, color: string, bold: boolean): Label {
        const label = art.caption(parent, name, rect, text, size);
        label.fontFamily = FONT_FAMILY;
        label.color = Color.fromHEX(new Color(), color);
        label.isBold = bold;
        return label;
    }

    private portrait(parent: Node, rect: RectData, id: number): void {
        const portrait = this.art!.sprite(parent, 'PictureRole', rect, `RolePortrait:${id}`);
        const { width, height } = portrait.spriteFrame!.rect;
        const fit = Math.min(rect[2] / width, rect[3] / height);
        const node = portrait.node;
        node.getComponent(UITransform)!.setContentSize(width * fit, height * fit);
    }

    select(id: number): void { this.updateCardSelection?.(id); }

    hide(): void { this.clear(); this.firstVisible = 0; this.listOffset = 0; this.lastTap = undefined; }

    dispose(): void {
        this.hide();
        this.disposed = true;
        this.art?.close();
        this.overlay?.close();
        this.art = undefined;
        this.overlay = undefined;
    }

    private clear(): void {
        this.root?.removeFromParent();
        this.root?.destroy();
        this.root = undefined;
        this.updateCardSelection = undefined;
    }
}
