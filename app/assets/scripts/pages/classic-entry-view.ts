import { assetManager, BlockInputEvents, Button, Color, ImageAsset, Label, Mask, Node,
    ScrollView, Sprite, SpriteFrame, Texture2D, UITransform, Vec2 } from 'cc';
import type { Viewport } from '../../shell/ShellLayout';
import { loadPageResources, OriginalPage } from '../OriginalPage';
import type { RectData } from '../OriginalPage';
import type { EntryItem, EntryRole, RoundLoading } from './round-session';

export type EntryPresentation =
    | { kind: 'loading'; progress?: RoundLoading; waitingForCover?: boolean }
    | { kind: 'items'; role?: EntryRole; wallet?: { coins: number; diamonds: number };
        items: readonly EntryItem[]; itemIds: readonly number[];
        error?: string; busy?: boolean; paid?: boolean; closeCancelsRound?: boolean }
    | { kind: 'role'; role: EntryRole; elapsedUs: number; durationUs: number }
    | { kind: 'failed'; message: string };
export type EntryChart = { title: string; artist: string; keys: number; difficulty: number; titleImage?: string };
export type EntryActions = { confirm: () => void; skip: () => void; back: () => void; purchase?: (buyId: number) => void };

/** View only: preparation, inventory, role readiness, audio and navigation belong to the caller. */
export class ClassicEntryView {
    private art?: OriginalPage;
    private openingArt?: OriginalPage;
    private root?: Node;
    private mountedKey?: string;
    private actions?: EntryActions;
    private fill?: Sprite;
    private percentage?: Label;
    private phase?: Label;
    private rolePanel?: Node;
    private images: { frame: SpriteFrame; texture: Texture2D }[] = [];
    private disposed = false;
    private itemList?: ScrollView;
    private itemOffset = 0;

    constructor(private readonly parent: Node) {}

    async load(): Promise<void> {
        if (this.disposed) throw new Error('ClassicEntryView is disposed');
        if (this.art) return;
        const [art, openingArt] = await loadPageResources(own => Promise.all([
            own(OriginalPage.open('classic-entry'), page => page.close()),
            own(OriginalPage.open('papa-pages'), page => page.close()),
        ]));
        if (this.disposed || this.art) {
            art.close();
            openingArt.close();
        } else {
            this.art = art;
            this.openingArt = openingArt;
        }
    }

    mount(viewport: Viewport, chart: EntryChart, model: EntryPresentation, actions: EntryActions): void {
        if (!this.art || this.disposed) throw new Error('ClassicEntryView.load() must complete before mount()');
        // Time/progress updates keep the same buttons and touch targets alive, including during a press.
        const structure = model.kind === 'loading' ? { kind: model.kind } :
            model.kind === 'role' ? { kind: model.kind, role: model.role } : model;
        const key = JSON.stringify([viewport, chart, structure]);
        this.actions = actions;
        if (this.mountedKey === key) { this.update(model); return; }
        this.clear();
        this.actions = actions;
        this.mountedKey = key;
        const art = this.art;
        const { canvas, safe } = viewport;
        const root = art.box(this.parent, 'ClassicEntry', [0, 0, canvas.width, canvas.height]);
        root.setPosition(0, 0);
        root.addComponent(BlockInputEvents);
        this.root = root;
        if (model.kind === 'items' || model.kind === 'role') {
            art.sprite(root, 'picMask',
                [480 - canvas.width / 2, 320 - canvas.height / 2, canvas.width, canvas.height],
                art.control('ItemPageNew', 'picMask').image!);
        } else {
            const cover = Math.max(canvas.width / 960, canvas.height / 640);
            art.sprite(root, 'BackgroundCover', [480 - 480 * cover, 320 - 320 * cover,
                960 * cover, 640 * cover], 'background');
        }
        if (model.kind === 'loading' || model.kind === 'failed') {
            this.loading(root, viewport, model);
            this.update(model);
            return;
        }
        const stage = art.box(root, 'EntryContent', [0, 0, 960, 640]);
        const scale = Math.min(safe.width / 960, safe.height / 640);
        stage.setScale(scale, scale);
        stage.setPosition(safe.x + safe.width / 2 - canvas.width / 2,
            canvas.height / 2 - safe.y - safe.height / 2);
        if (model.kind === 'items') this.items(stage, model);
        else {
            this.role(stage, model);
            const [x, y, width, height] = art.rect('Loading', 'Button1');
            this.sourceButton(root, 'Loading', 'Button1', [480 - canvas.width / 2 + safe.x + x * scale,
                320 - canvas.height / 2 + safe.y + y * scale, width * scale, height * scale], () => this.actions!.back());
        }
        this.update(model);
    }

    private loading(root: Node, { canvas, safe }: Viewport,
        model: Extract<EntryPresentation, { kind: 'loading' | 'failed' }>): void {
        const art = this.openingArt!;
        const page = 'PaPaLoading';
        const sx = safe.width / 960;
        const sy = safe.height / 640;
        const scale = Math.min(sx, sy);
        const originX = 480 - canvas.width / 2;
        const originY = 320 - canvas.height / 2;
        const rect = ([x, y, w, h]: RectData): RectData =>
            [originX + safe.x + x * sx, originY + safe.y + y * sy, w * sx, h * sy];
        const piece = (name: string, bounds = rect(art.rect(page, name))) =>
            art.sprite(root, name, bounds, art.control(page, name).image!);

        const [x4, y4, w4, h4] = rect(art.rect(page, 'Picture4'));
        const [x6, y6, , h6] = rect(art.rect(page, 'Picture6'));
        piece('Picture4', [originX, originY, x4 + w4 - originX, y4 + h4 - originY]);
        const [x5, y5, w5, h5] = rect(art.rect(page, 'Picture5'));
        piece('Picture5', [x5, originY, w5, y5 + h5 - originY]);
        piece('Picture6', [x6, originY, originX + canvas.width - x6, y6 + h6 - originY]);
        const [bx, by, bw, bh] = this.art!.rect('Loading', 'Button1');
        this.sourceButton(root, 'Loading', 'Button1',
            [originX + safe.x + bx * scale, originY + safe.y + by * sy, bw * scale, bh * scale], () => this.actions!.back());
        const label = art.caption(root, 'Label3', [originX + safe.x + 91 * scale, originY + safe.y + 11 * sy,
            152 * scale, 45 * sy], '返回上层', Math.round(30 * scale));
        label.horizontalAlign = Label.HorizontalAlign.LEFT;

        for (const name of ['Picture7', 'Picture1']) piece(name);
        this.fill = piece('Picture8');
        this.fill.type = Sprite.Type.FILLED;
        this.fill.fillType = Sprite.FillType.HORIZONTAL;
        this.fill.fillStart = 0;
        this.percentage = art.caption(root, 'Label1', rect(art.rect(page, 'Label1')), '', Math.round(24 * scale));
        const [loadingX, loadingY, loadingWidth, loadingHeight] = art.rect(page, 'Picture9');
        const title: RectData = [originX + safe.x + (loadingX + loadingWidth) * sx - loadingWidth * scale,
            originY + safe.y + loadingY * sy, loadingWidth * scale, loadingHeight * scale];
        if (model.kind === 'loading') piece('Picture9', title);
        this.phase = this.message(root, 'LoadingState', rect([76, 566, model.kind === 'failed' ? 710 : 485, 47]),
            '', Math.round(22 * scale));
        this.phase.horizontalAlign = Label.HorizontalAlign.LEFT;
    }

    private items(stage: Node, model: Extract<EntryPresentation, { kind: 'items' }>): void {
        const art = this.art!;
        const source = 'ItemPageNew';
        const page = art.box(stage, 'ItemPageNew', [0, 0, 960, 640]);
        const rect = (name: string): RectData => {
            const [x, y, w, h] = art.rect(source, name);
            // Center the complete popup, including the close button beyond pnlWindow.
            return [x - 69, y - 43, w, h];
        };
        for (const name of ['picBG', 'picTitleBG', 'Picture4', 'Picture5', 'Picture6', 'picCoinBGL',
            'picCoinBGC', 'picCoinBGR', 'picCoin', 'picDiamond']) {
            art.sprite(page, name, rect(name), art.control(source, name).image!);
        }
        const title = art.control(source, 'lblTitle');
        art.caption(page, 'lblTitle', rect('lblTitle'), title.text!, title.font!);
        if (model.wallet) {
            art.caption(page, 'lblCoin', rect('lblCoin'), String(model.wallet.coins),
                art.control(source, 'lblCoin').font!).isBold = true;
            art.caption(page, 'm_pLblDiamond', rect('m_pLblDiamond'), String(model.wallet.diamonds),
                art.control(source, 'm_pLblDiamond').font!).isBold = true;
        }
        this.sourceButton(page, source, 'btnClose', rect('btnClose'),
            () => model.closeCancelsRound ? this.actions!.back() : this.actions!.skip(), !model.busy);
        if (model.role) this.portrait(page, 'Picture1', rect('Picture1'), model.role);

        const listRect = rect('lstItem');
        const [, , width, height] = listRect;
        const list = art.box(page, 'lstItem', listRect);
        list.addComponent(Mask).type = Mask.Type.GRAPHICS_RECT;
        const scroll = list.addComponent(ScrollView);
        scroll.horizontal = false;
        scroll.elastic = false;
        this.itemList = scroll;
        const template = 'Lstitemforitem';
        const [, , itemWidth, itemHeight] = art.rect(template, template);
        const content = art.box(list, 'Content', [0, 0, width, Math.max(height, model.items.length * itemHeight)]);
        content.getComponent(UITransform)!.setAnchorPoint(0, 1);
        content.setPosition(-width / 2, height / 2);
        scroll.content = content;
        for (const [index, item] of model.items.entries()) {
            const row = art.box(content, `Item:${item.id}`, [480, 320 + index * itemHeight, itemWidth, itemHeight]);
            const region = (name: string): RectData => {
                const [x, y, w, h] = art.rect(template, name);
                return [480 - itemWidth / 2 + x, 320 - itemHeight / 2 + y, w, h];
            };
            const picture = (name: string) => art.sprite(row, name, region(name), art.control(template, name).image!);
            const text = (name: string, value: string, control = name) =>
                art.caption(row, name, region(control), value, art.control(template, control).font!);
            picture('picBackgroundCB');
            art.sprite(row, 'picItem', region('picItem'), `ItemIcon:${item.iconId}`);
            picture('picCoinBGR');
            if (item.currency === 'diamonds') {
                art.sprite(row, 'picDiamond', region('picCoin'), art.control(source, 'picDiamond').image!);
            } else picture('picCoin');
            const [px, py, pw, ph] = region('picCoinBGR');
            const price = art.caption(row, 'lblCoin', [px + 42, py, pw - 57, ph], String(item.price),
                art.control(template, 'lblCoin').font!);
            price.horizontalAlign = Label.HorizontalAlign.RIGHT;
            price.isBold = true;
            this.message(row, 'lblDesc', region('lblDesc'), item.description, art.control(template, 'lblDesc').font!);
            if (item.count > 0) {
                picture('btnItemNum');
                text('ItemCount', String(item.count), 'btnItemNum');
            }
            const buy = picture('btnBuy');
            const active = item.count > 0 && model.paid;
            const enabled = !!this.actions?.purchase && item.enabled && !model.busy && !active;
            if (!enabled) buy.color = new Color(140, 140, 140);
            if (enabled) {
                const button = buy.node.addComponent(Button);
                button.node.on(Button.EventType.CLICK, () => this.actions?.purchase?.(item.buyId));
            }
            text('BuyCaption', active ? '已激活' : item.enabled ? art.control(template, 'btnBuy').text! : '不可购买', 'btnBuy');
        }
        scroll.scrollToOffset(new Vec2(0, this.itemOffset));
        this.sourceButton(page, source, 'btnStart', rect('btnStart'), () => this.actions!.confirm(), !model.busy);
        const start = art.control(source, 'btnStart');
        art.caption(page, 'StartCaption', rect('btnStart'), model.busy ? '正在确认开局' : start.text!, start.font!);
        if (model.error) this.message(page, 'EntryError', [557, 458, 350, 53], model.error, 20);
    }

    private role(stage: Node, model: Extract<EntryPresentation, { kind: 'role' }>): void {
        const art = this.openingArt!;
        const source = 'PaPaRoleIntro';
        const panel = art.control(source, 'Panel1');
        this.rolePanel = art.sprite(stage, 'Panel1', [244, 236, 543, 150], panel.image!, [91, 93]).node;
        const [left, top] = [480 - 543 / 2, 320 - 150 / 2];
        const local = (x: number, y: number, width: number, height: number): RectData => [left + x, top + y, width, height];
        this.portrait(this.rolePanel, 'Picture36', local(-129, -112, 250, 370), model.role);
        const line = art.caption(this.rolePanel, 'Label7', local(145, 13, 373, 47),
            model.role.introLine || model.role.name, 30);
        line.horizontalAlign = Label.HorizontalAlign.LEFT;

        const order = model.role.id === 1017 ? [19, 20] : [17, 13, 10, 8, 9, 18, 16, 7];
        const skills = order.flatMap(id => (model.role.skills ?? []).filter(skill => skill.id === id && skill.value > 0)).slice(0, 2);
        if (!skills.length) return;
        art.sprite(this.rolePanel, 'Panel2', local(128, 88, 339, 33), art.control(source, 'Panel2').image!);
        for (const [slot, skill] of skills.entries()) {
            const x = 143 + slot * 153;
            const name = art.caption(this.rolePanel, 'IntroSkillName:' + slot, local(x, 91, 99, 27), skill.name, 18);
            name.color = new Color(255, 199, 55);
            art.caption(this.rolePanel, 'IntroSkillValue:' + slot, local(x + 96, 91, 53, 27),
                `${skill.value}${skill.unit ?? ''}`, 18);
        }
    }

    private update(model: EntryPresentation): void {
        if (model.kind === 'loading' || model.kind === 'failed') {
            const progress = model.kind === 'loading' ? model.progress : undefined;
            const waitingForCover = model.kind === 'loading' && model.waitingForCover;
            const phase = waitingForCover ? 'cover' : progress?.phase;
            const measured = progress !== undefined && progress.total > 0 && phase !== 'cover';
            const ceiling = progress?.online && progress.phase !== 'complete' ? .99 : 1;
            const ratio = measured ? Math.max(0, Math.min(ceiling, progress.completed / progress.total)) : 0;
            this.fill!.node.active = measured;
            this.fill!.fillRange = ratio;
            this.percentage!.string = measured ? `${Math.floor(ratio * 100)}%` : '';
            this.phase!.string = model.kind === 'failed' ? model.message : phase ? {
                cover: '读取封面', download: '下载歌曲资源', chart: '读取谱面', media: progress?.online ? '校验资源并准备演奏' : '准备音轨',
                complete: '准备完成',
            }[phase] : '正在确认开局';
        } else if (model.kind === 'role') {
            // Fixed personal APK: 500ms in, 3000ms stationary, 500ms out. No local timer or completion action.
            const us = Math.max(0, Math.min(model.elapsedUs, model.durationUs));
            const x = us < 500_000 ? -800 + 1044 * us / 500_000 :
                us <= 3_500_000 ? 244 : 244 - 1044 * Math.min(1, (us - 3_500_000) / 500_000);
            this.rolePanel!.setPosition(x + 543 / 2 - 480, 320 - 236 - 150 / 2);
        }
    }

    hide(): void { this.clear(); this.itemOffset = 0; }
    dispose(): void {
        this.hide();
        this.disposed = true;
        this.art?.close();
        this.openingArt?.close();
        this.art = this.openingArt = undefined;
    }

    private clear(): void {
        if (this.itemList) this.itemOffset = Math.abs(this.itemList.getScrollOffset().y);
        this.itemList = undefined;
        this.root?.removeFromParent();
        this.root?.destroy();
        this.root = undefined;
        this.mountedKey = undefined;
        this.actions = undefined;
        this.fill = undefined;
        this.percentage = undefined;
        this.phase = undefined;
        this.rolePanel = undefined;
        for (const image of this.images) { image.frame.destroy(); image.texture.destroy(); }
        this.images = [];
    }

    private message(parent: Node, name: string, rect: RectData, text: string, size: number): Label {
        const label = this.art!.caption(parent, name, rect, text, size);
        label.enableWrapText = true;
        return label;
    }

    private sourceButton(parent: Node, page: string, name: string, rect: RectData, action: () => void, enabled = true): void {
        const art = this.art!;
        const skin = art.control(page, name);
        const sprite = art.sprite(parent, name, rect, skin.image!);
        const button = sprite.node.addComponent(Button);
        button.transition = Button.Transition.NONE;
        button.interactable = enabled;
        sprite.color = enabled ? new Color(255, 255, 255) : new Color(130, 130, 130);
        if (skin.pressed) {
            sprite.node.on(Node.EventType.TOUCH_START, () => { if (button.interactable) art.setPicture(sprite, skin.pressed!); });
            const restore = () => art.setPicture(sprite, skin.image!);
            sprite.node.on(Node.EventType.TOUCH_CANCEL, restore);
            sprite.node.on(Node.EventType.TOUCH_END, restore);
        }
        sprite.node.on(Button.EventType.CLICK, () => { if (button.interactable) action(); });
    }

    mountPreviewBackground(parent: Node): Sprite {
        if (!this.art) throw new Error('ClassicEntryView.load() must complete before background mount');
        return this.art.sprite(parent, 'PreviewBackground', [0, 0, 960, 640], 'NewCommon_2:2');
    }

    paintItemIcon(parent: Node, id: number): Sprite {
        return this.art!.sprite(parent, 'ConsumedItemIcon', [0, 0, 50, 50], `ItemIcon:${id}`);
    }

    /** Local admitted portraits only. The gameplay owner supplies final geometry and lifetime. */
    mountGameplayPortrait(parent: Node, role: EntryRole, rect: RectData, fit = true): Sprite {
        if (!this.art || this.disposed) throw new Error('ClassicEntryView.load() must complete before portrait mount');
        const key = `RolePortrait:${role.id}`;
        const node = this.art.box(parent, key, rect);
        if (fit) return this.paintRolePortrait(node, role.id);
        const sprite = node.addComponent(Sprite);
        sprite.sizeMode = Sprite.SizeMode.CUSTOM;
        this.art.setPicture(sprite, key);
        return sprite;
    }

    /** Paint the shared portrait atlas in a slot laid out by the calling page. */
    paintRolePortrait(node: Node, id: number): Sprite {
        if (!this.art || this.disposed) throw new Error('ClassicEntryView.load() must complete before portrait mount');
        const sprite = node.addComponent(Sprite);
        sprite.sizeMode = Sprite.SizeMode.CUSTOM;
        this.art.setPicture(sprite, `RolePortrait:${id}`);
        const transform = node.getComponent(UITransform)!;
        const { width, height } = sprite.spriteFrame!.rect;
        const fit = Math.min(transform.width / width, transform.height / height);
        transform.setContentSize(width * fit, height * fit);
        return sprite;
    }

    private portrait(parent: Node, name: string, rect: RectData, role: EntryRole): void {
        if (!role.portrait) {
            const sprite = this.mountGameplayPortrait(parent, role, rect);
            sprite.node.name = name;
            return;
        }
        this.image(parent, name, rect, role.portrait);
    }

    private image(parent: Node, name: string, rect: RectData, url?: string): void {
        const root = this.root!;
        const slot = this.art!.box(parent, name, rect).addComponent(Sprite);
        slot.sizeMode = Sprite.SizeMode.CUSTOM;
        if (!url) return;
        assetManager.loadRemote<ImageAsset>(url, { cacheAsset: false }, (error, image) => {
            if (this.root !== root) return;
            if (error) {
                this.message(parent, `${name}:Error`, rect, '图片读取失败', 18);
                return;
            }
            const texture = new Texture2D();
            texture.image = image;
            const frame = new SpriteFrame();
            frame.texture = texture;
            slot.spriteFrame = frame;
            const fit = Math.min(rect[2] / image.width, rect[3] / image.height);
            slot.node.getComponent(UITransform)!.setContentSize(image.width * fit, image.height * fit);
            this.images.push({ frame, texture });
        });
    }
}
