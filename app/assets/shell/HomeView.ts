import {
    Asset, BlockInputEvents, Button, Color, Graphics, ImageAsset, JsonAsset, Label, Layers, Node,
    Rect as CocosRect, resources, Size, Sprite, SpriteFrame, Texture2D, UIOpacity, UITransform,
} from 'cc';
import type { Rect, Viewport } from './ShellLayout';
import type { OnlineState } from '../scripts/pages/online-port';

type Page = 'Logo' | 'MainPage' | 'TopBar' | 'PublicNotify' | 'Setting';
type SourceRect = [number, number, number, number];
type Frame = { key: string; slice?: SourceRect };
type Style = { key?: string; font: { size: number; bold: boolean }; color: number; align: { horizontal: number } };
type Control = {
    id: string; parent: string; group: string; rect: SourceRect; visible: boolean; opacity: number;
    image?: Frame; down?: Frame; off?: Frame; on?: Frame; text?: Style;
};
type Models = { pages: Record<Page, Control[]>; frames: Record<string, SourceRect> };
export type HomeOverlay = 'notice' | 'settings' | 'roles' | 'classic-panel' | 'online-account';
export type HomeAction = 'modes' | 'announcement' | 'settings' | 'back' | 'retry' | 'library' |
    'notice-next' | 'notice-prev' | 'roles' | 'classic-panel' | 'online-account' | 'account-login' | 'account-logout' | 'pk';
export type HomeStatus = 'preparing' | 'failed' | 'empty' | 'ready';
type PlayerBadge = { name: string; avatarPath?: string };
type RoleHeaderProfile = { name: string; energy?: number; coin?: number; diamond?: number };

export interface HomeSnapshot {
    status: HomeStatus;
    detail?: string;
    overlay?: HomeOverlay;
    selectedRoleId?: number;
    player?: PlayerBadge;
    profile?: { name: string; level: number; energy: number; coin: number; diamond: number };
    notices?: readonly { title: string; body: string }[];
    noticeIndex: number;
    version?: string;
    settings?: readonly [boolean, boolean, boolean, boolean, boolean];
    onlineAccount?: { state: OnlineState; busy: boolean; error?: string };
    pkAvailable?: boolean;
}

const SOURCE_W = 960;
const SOURCE_H = 640;
const SWITCHES = ['MultiPictureNote', 'MultiPictureUseRole', 'MultiPicRotate', 'MultiPicShake', 'MultiPicMusic'];
const LOBBY_TEXT: ReadonlySet<string> = new Set([
    'BtnMore', 'ButtonRole', 'LabelSetting', 'LabelInvite', 'LabelNotice', 'LabelQuest',
]);
const LOBBY_INPUT: Partial<Record<string, HomeAction>> = {
    BtnMore: 'modes', BtnNotice: 'announcement', BtnSetting: 'settings',
    ButtonRole: 'roles', PictureDefaultRole: 'roles',
};
const DYNAMIC_LOBBY = new Set([
    'NoticeNew', 'ModeNew', 'ButtonQuestNum', 'BtnMsgNum', 'BtnItemNum', 'PictureSpeaker',
    'PicturePlayIconBG', 'PlayerIcon', 'PictureMask', 'PictureScrollBG', 'LabelScroll0', 'LabelScroll1',
]);

function load<T extends Asset>(path: string, type: new () => T): Promise<T> {
    return new Promise((resolve, reject) => resources.load(path, type, (error, asset) => {
        if (error) reject(error);
        else resolve(asset);
    }));
}

function cover(canvas: Rect, width: number, height: number): Rect {
    const scale = Math.max(canvas.width / width, canvas.height / height);
    const w = width * scale;
    const h = height * scale;
    return { x: (canvas.width - w) / 2, y: (canvas.height - h) / 2, width: w, height: h };
}

/** Fit authored controls uniformly, then anchor the lobby's left and right groups within the real safe area. */
export function homeRect(viewport: Viewport, page: Page, control: Control): Rect {
    const { safe, canvas } = viewport;
    if (page === 'Logo') return cover(canvas, 2048, 1536);
    if (control.id === 'FixedWindow1' && (page === 'MainPage' || page === 'Setting')) {
        return cover(canvas, SOURCE_W, SOURCE_H);
    }
    const scale = Math.min(safe.width / SOURCE_W, safe.height / SOURCE_H);
    const horizontal = safe.width - SOURCE_W * scale;
    const vertical = safe.height - SOURCE_H * scale;
    const [x, y, w, h] = control.rect;
    let offset = horizontal / 2;
    if (page === 'MainPage' || page === 'TopBar') offset = x < 520 ? 0 : horizontal;
    if (page === 'TopBar' && x >= 367 && x < 520) offset = horizontal;
    if (page === 'TopBar' && control.id === 'pnlPlayerStatus') {
        return { x: 0, y: 0, width: canvas.width, height: safe.y + 96 * scale };
    }
    return {
        x: safe.x + offset + x * scale,
        y: safe.y + (page === 'TopBar' ? 0 : page === 'MainPage' && control.group === 'PanelBottom' ?
            vertical : vertical / 2) + y * scale,
        width: w * scale, height: h * scale,
    };
}

export class HomeView {
    private root?: Node;
    private textures?: { chrome: Texture2D; logo: Texture2D };
    private model!: Models;
    private readonly frames = new Map<string, SpriteFrame>();
    private viewport!: Viewport;
    private reportedRoleId?: number;

    constructor(private readonly parent: Node, private readonly submit: (action: HomeAction) => void,
        private readonly paintRolePortrait: (node: Node, id: number) => void,
        private readonly paintAvatar?: (node: Node, path: string) => void) {}

    async load(): Promise<void> {
        const [models, chrome, logo] = await Promise.all([
            load('home/pages', JsonAsset), load('home/chrome', ImageAsset), load('home/logo', ImageAsset),
        ]);
        this.model = models.json as unknown as Models;
        const texture = (image: ImageAsset) => {
            const result = new Texture2D();
            result.image = image;
            return result;
        };
        this.textures = { chrome: texture(chrome), logo: texture(logo) };
    }

    get ready(): boolean { return this.textures !== undefined; }

    present(viewport: Viewport, state: HomeSnapshot): void {
        this.hide();
        this.viewport = viewport;
        this.root = this.box(this.parent, 'B01Home', viewport.canvas);
        if (state.status !== 'ready') {
            this.startup(state);
            return;
        }
        this.draw('MainPage', control => {
            if (DYNAMIC_LOBBY.has(control.id)) return;
            if (control.id === 'PictureDefaultRole' && state.selectedRoleId) {
                this.selectedRole(control, state.selectedRoleId);
                return;
            }
            const action = control.id === 'BtnPvp' && state.pkAvailable ? 'pk' : LOBBY_INPUT[control.id];
            this.item('MainPage', control, action, LOBBY_TEXT.has(control.id) ? control.text?.key : undefined);
        });
        this.draw('TopBar', control => {
            const { id } = control;
            const p = state.profile;
            if (id === 'btnBack' || id.startsWith('btnAdd') || id === 'MultiPicture24' ||
                id === 'lblEnergyRecoverColdDown') return;
            const energyIcon = /^picEnergy([1-5])$/.exec(id);
            if (energyIcon && (!p || p.energy < Number(energyIcon[1]))) return;
            const values: Partial<Record<string, string>> = {
                lblPlayerName: state.player?.name || p?.name || '—', btnLevel: p ? `Lv ${p.level}` : 'Lv —',
                lblCoin: p ? String(p.coin) : '—', lblDiamond: p ? String(p.diamond) : '—',
                lblExtraEnergy: p && p.energy > 5 ? `+${p.energy - 5}` : '',
            };
            if (id === 'picPlayerProfile' && state.player?.avatarPath) {
                this.paintAvatar?.(this.box(this.root!, id, homeRect(viewport, 'TopBar', control)), state.player.avatarPath);
                return;
            }
            this.item('TopBar', control, undefined, values[id]);
        });
        if (state.overlay === 'notice' || state.overlay === 'settings' || state.overlay === 'online-account') {
            const lobby = this.root;
            const overlay = this.box(lobby, 'B01Overlay', viewport.canvas);
            overlay.addComponent(BlockInputEvents);
            this.root = overlay;
            if (state.overlay === 'settings') this.settings(state);
            else if (state.overlay === 'online-account') this.accountSettings(state.onlineAccount);
            else this.notice(state);
            this.root = lobby;
        }
    }

    private selectedRole(control: Control, id: number): void {
        const button = this.model.pages.MainPage.find(item => item.id === 'ButtonRole')!;
        const [x, y, w] = button.rect;
        const [, top, width, height] = control.rect;
        const slot: Control = { ...control, rect: [x + (w - width) / 2, top, width, Math.min(height, y - top - 6)] };
        const node = this.box(this.root!, control.id, homeRect(this.viewport, 'MainPage', slot));
        this.paintRolePortrait(node, id);
        this.bind(node, 'roles');
        if (this.reportedRoleId !== id) {
            this.reportedRoleId = id;
            console.info(`[RM64_LOBBY_PORTRAIT] role=${id}`);
        }
    }

    hide(): void {
        this.root?.removeFromParent();
        this.root?.destroy();
        this.root = undefined;
    }

    mountPageNavigation(parent: Node, viewport: Viewport, compact?: { height: number; left: number }): void {
        const previous = this.root;
        this.root = parent;
        this.draw('TopBar', control => {
            if (control.id !== 'pnlPlayerStatus' && control.id !== 'btnBack') return;
            let rect = homeRect(viewport, 'TopBar', control);
            if (compact) {
                const scale = compact.height / 96;
                const [, y, w, h] = control.rect;
                rect = control.id === 'pnlPlayerStatus' ? { x: 0, y: 0, width: viewport.canvas.width,
                    height: viewport.safe.y + compact.height } : { x: compact.left, y: viewport.safe.y + y * scale,
                    width: w * scale, height: h * scale };
            }
            this.item('TopBar', control, control.id === 'btnBack' ? 'back' : undefined, undefined,
                control.image, false, rect);
        });
        this.root = previous;
    }

    mountPlayerHeader(parent: Node, viewport: Viewport, background: boolean,
        profile?: RoleHeaderProfile, player?: PlayerBadge, roomHeader = false): void {
        const lobby = this.root;
        this.viewport = viewport;
        this.root = parent;
        this.draw('TopBar', control => {
            const { id } = control;
            if (id === 'btnBack') return this.item('TopBar', control, 'back');
            if (!background) return;
            if (id === 'pnlPlayerStatus') return this.item('TopBar', control);
            if (id === 'lblEnergyRecoverColdDown' || (!roomHeader && id === 'MultiPicture24')) return;
            if (id.startsWith('btnAdd') && !(roomHeader && id === 'btnAddEnergy')) return;
            const energyIcon = /^picEnergy([1-5])$/.exec(id);
            if (energyIcon && (profile?.energy ?? 0) < Number(energyIcon[1])) return;
            const values: Partial<Record<string, string>> = {
                lblPlayerName: player?.name || profile?.name || '—', btnLevel: 'Lv —',
                lblCoin: String(profile?.coin ?? '—'), lblDiamond: String(profile?.diamond ?? '—'),
                lblExtraEnergy: String(profile?.energy ?? '—'),
            };
            if (id === 'picPlayerProfile' && player?.avatarPath) {
                this.paintAvatar?.(this.box(parent, id, this.roleHeaderRect(control)), player.avatarPath);
                return;
            }
            const image = id === 'picPlayerProfile' ? { key: 'RoleHead:1001' } : control.image;
            this.item('TopBar', control, undefined, values[id], image, false, this.roleHeaderRect(control));
        });
        this.root = lobby;
    }

    private roleHeaderRect(control: Control): Rect {
        const { safe } = this.viewport;
        const scale = Math.min(safe.width / SOURCE_W, safe.height / SOURCE_H);
        const [x, y, w, h] = control.rect;
        const house = 86;
        const stretch = (safe.width - house * scale) / (SOURCE_W - house);
        const playerOffset = control.parent === 'pnlPlayer' ? 80 : 0;
        const fitsWidth = !!control.image?.slice || !!control.text;
        // Keep the original energy plus cap inside pnlEnergy's right edge (381 + 208).
        const width = control.id === 'btnAddEnergy' ? Math.min(w, 589 - x) : w;
        return {
            x: safe.x + house * scale + (x + playerOffset - house) * stretch, y: safe.y + y * scale,
            width: width * (fitsWidth ? stretch : scale), height: h * scale,
        };
    }

    dispose(): void {
        this.hide();
        for (const frame of this.frames.values()) frame.destroy();
        this.frames.clear();
        this.textures?.chrome.destroy();
        this.textures?.logo.destroy();
        this.textures = undefined;
    }

    private startup(state: HomeSnapshot): void {
        this.draw('Logo', item => this.item('Logo', item));
        if (state.status === 'preparing') return;
        const { safe } = this.viewport;
        const width = Math.min(safe.width * .88, 570);
        const rect = { x: safe.x + (safe.width - width) / 2, y: safe.y + safe.height * .76,
            width, height: 48 };
        const line = state.detail ?? (state.status === 'empty' ? '尚无可选谱面' : '初始化失败');
        this.caption(this.box(this.root!, 'StartupStatus', rect), line, 24, new Color(30, 41, 65));
        const action = state.status === 'empty' ? 'library' : 'retry';
        const buttonRect = { ...rect, y: rect.y + 51, width: Math.min(width, 240),
            x: rect.x + (width - Math.min(width, 240)) / 2 };
        const node = this.box(this.root!, action, buttonRect);
        const bg = node.addComponent(Graphics);
        bg.fillColor = new Color(38, 61, 105);
        bg.roundRect(-buttonRect.width / 2, -24, buttonRect.width, 48, 6);
        bg.fill();
        this.caption(this.box(node, 'Caption', buttonRect, true), action === 'library' ? '曲库目录 / 导入' : '重试', 24);
        this.bind(node, action);
    }

    private notice(state: HomeSnapshot): void {
        const items = state.notices;
        const current = items?.[state.noticeIndex];
        this.draw('PublicNotify', control => {
            const { id } = control;
            if (id === 'picMask') {
                this.sprite(this.box(this.root!, id, this.viewport.canvas), control.image!);
                return;
            }
            if (id === 'Button1' && state.noticeIndex === 0 || id === 'Button2' && (!items || state.noticeIndex + 1 >= items.length)) return;
            if (id === 'Button3' || id === 'Button4') return;
            if (id.startsWith('MultiPicture')) {
                const idx = Number(id.slice(-1)) - 1;
                if (items && idx < items.length) this.item('PublicNotify', control, undefined, undefined,
                    idx === state.noticeIndex ? control.on : control.off);
                return;
            }
            const action = id === 'btnClose' ? 'back' : id === 'Button1' ? 'notice-prev' : id === 'Button2' ? 'notice-next' : undefined;
            this.item('PublicNotify', control, action, id === 'lblTitle' ? control.text?.key : undefined);
        });
        const body: Control = { id: 'NoticeBody', parent: 'pnlWindow', group: '', rect: [145, 175, 670, 360],
            opacity: 1, visible: true };
        const rect = homeRect(this.viewport, 'PublicNotify', body);
        const node = this.box(this.root!, body.id, rect);
        this.caption(node, current ? `${current.title}\n\n${current.body}` : items ? '暂无公告' : '公告内容暂不可用',
            Math.round(24 * rect.width / body.rect[2]), Color.WHITE, Label.HorizontalAlign.LEFT, true);
    }

    private settings(state: HomeSnapshot): void {
        this.draw('Setting', control => {
            const { id } = control;
            const idx = SWITCHES.indexOf(id);
            if (id === 'ButtonLogout') {
                this.item('Setting', control, 'online-account', '联网账号');
                return;
            }
            if (id === 'LabelVersion') {
                if (state.version) this.item('Setting', control, undefined, `版本 ${state.version}`);
                return;
            }
            if (idx >= 0 && !state.settings) {
                this.item('Setting', control, undefined, '—', undefined, true);
                return;
            }
            this.item('Setting', control, id === 'BtnBack' || id === 'LabelBack' ? 'back' : undefined,
                control.text?.key, idx < 0 ? undefined : state.settings?.[idx] ? control.on : control.off);
        });
        this.item('Setting', {
            id: 'ClassicPanelEntry', parent: 'PanelRight', group: '', rect: [564, 518, 273, 31],
            visible: true, opacity: 1, image: { key: 'NewCommon_4:41' }, down: { key: 'NewCommon_4:42' },
        }, 'classic-panel', '游戏配置');
    }

    private accountSettings(account: HomeSnapshot['onlineAccount']): void {
        const viewport = this.viewport;
        this.draw('Setting', control => {
            if (control.id === 'FixedWindow1' || control.group === 'PanelWindow') {
                this.item('Setting', control, undefined, control.id === 'lblTitle' ? '联网账号' : undefined);
            }
        });
        this.mountPageNavigation(this.root!, viewport);
        const state = account?.state;
        const phase = state?.auth.phase;
        const user = state?.auth.username;
        const busy = account?.busy || phase === 'signing-in' || phase === 'refreshing';
        const active = phase === 'authenticated';
        const status = !state?.enabled ? '联网服务暂不可用' : busy ? '正在处理账号…' :
            active ? '已登录' : phase === 'expired' ? '会话已失效，请重新登录' : '未登录';
        const label = (id: string, rect: SourceRect, text: string) =>
            this.item('Setting', { id, rect, parent: '', group: '', visible: true, opacity: 1 }, undefined, text);
        label('AccountStatus', [155, 215, 650, 50], status);
        if (user) label('AccountUsername', [155, 272, 650, 52], `账号 ${user}`);
        const message = account?.error ?? state?.accountStorageError?.message ?? state?.error?.message;
        if (message) label('AccountMessage', [118, 344, 724, 53], message);
        if (!state?.enabled || busy) return;
        const button = (id: string, rect: SourceRect, action: HomeAction, text: string) =>
            this.item('Setting', { id, rect, parent: '', group: '', visible: true, opacity: 1,
                image: { key: 'NewCommon_4:32', slice: [35, 30, 35, 30] },
                down: { key: 'NewCommon_4:47', slice: [35, 30, 35, 30] } }, action, text);
        if (!active) button('AccountLogin', [user ? 241 : 370, 453, 220, 65], 'account-login', user ? '重新登录' : '登录');
        if (active || user) button('AccountLogout', [active ? 370 : 499, 453, 220, 65], 'account-logout',
            active ? '退出登录' : '清除账号');
    }

    private draw(page: Page, visit: (control: Control) => void): void {
        const controls = this.model.pages[page];
        const children = new Map<string, Control[]>();
        for (const control of controls) {
            let siblings = children.get(control.parent);
            if (!siblings) children.set(control.parent, siblings = []);
            siblings.push(control);
        }
        const walk = (control: Control) => {
            if (!control.visible) return;
            visit(control);
            const parts = children.get(control.id) ?? [];
            for (let i = parts.length - 1; i >= 0; --i) walk(parts[i]);
        };
        walk(controls[0]);
    }

    private item(page: Page, control: Control, action?: HomeAction, text?: string,
        image = control.image, textOnly = false, rect = homeRect(this.viewport, page, control)): void {
        if ((!image || textOnly) && !text && !action) return;
        if (rect.width <= 0 || rect.height <= 0) return;
        const node = this.box(this.root!, control.id, rect);
        const sprite = image && !textOnly ? this.sprite(node, image) : undefined;
        if (text) {
            const style = control.text;
            const factor = rect.height / control.rect[3];
            const packedColor = style ? Color.fromHEX(new Color(), `#${(style.color & 0xffffff).toString(16).padStart(6, '0')}`) : Color.WHITE;
            const label = this.caption(this.box(node, 'Caption', rect, true), text, Math.round((style?.font.size ?? 26) * factor),
                packedColor, style?.align.horizontal === 0 ? Label.HorizontalAlign.LEFT : Label.HorizontalAlign.CENTER);
            label.isBold = style?.font.bold ?? false;
        }
        if (control.opacity < 1) node.addComponent(UIOpacity).opacity = Math.round(control.opacity * 255);
        if (action) {
            if (sprite && control.down) {
                const down = control.down;
                const normal = image!;
                const draw = (frame: Frame) => { sprite.spriteFrame = this.frame(frame); };
                node.on(Node.EventType.TOUCH_START, () => draw(down));
                node.on(Node.EventType.TOUCH_END, () => draw(normal));
                node.on(Node.EventType.TOUCH_CANCEL, () => draw(normal));
            }
            this.bind(node, action);
        }
    }

    private bind(node: Node, action: HomeAction): void {
        const button = node.addComponent(Button);
        button.transition = Button.Transition.NONE;
        node.on(Button.EventType.CLICK, () => this.submit(action));
    }

    private frame(ref: Frame): SpriteFrame {
        const key = `${ref.key}/${ref.slice?.join(',') ?? ''}`;
        const cached = this.frames.get(key);
        if (cached) return cached;
        const [x, y, w, h] = this.model.frames[ref.key];
        const frame = new SpriteFrame();
        frame.reset({ texture: ref.key === 'Logo:0' ? this.textures!.logo : this.textures!.chrome,
            rect: new CocosRect(x, y, w, h), originalSize: new Size(w, h) });
        if (ref.slice) [frame.insetLeft, frame.insetTop, frame.insetRight, frame.insetBottom] = ref.slice;
        this.frames.set(key, frame);
        return frame;
    }

    private sprite(node: Node, ref: Frame): Sprite {
        const sprite = node.addComponent(Sprite);
        sprite.sizeMode = Sprite.SizeMode.CUSTOM;
        sprite.type = ref.slice ? Sprite.Type.SLICED : Sprite.Type.SIMPLE;
        sprite.spriteFrame = this.frame(ref);
        return sprite;
    }

    private box(parent: Node, id: string, rect: Rect, centered = false): Node {
        const node = new Node(id);
        node.layer = Layers.Enum.UI_2D;
        parent.addChild(node);
        const { width, height } = this.viewport.canvas;
        if (!centered) node.setPosition(rect.x + rect.width / 2 - width / 2, height / 2 - rect.y - rect.height / 2);
        node.addComponent(UITransform).setContentSize(rect.width, rect.height);
        return node;
    }

    private caption(node: Node, value: string, size: number, color = Color.WHITE,
        align = Label.HorizontalAlign.CENTER, wrap = false): Label {
        const label = node.addComponent(Label);
        label.string = value;
        label.fontFamily = 'sans-serif';
        label.color = color;
        label.fontSize = size;
        label.lineHeight = Math.ceil(size * 1.22);
        label.horizontalAlign = align;
        label.verticalAlign = wrap ? Label.VerticalAlign.TOP : Label.VerticalAlign.CENTER;
        label.overflow = Label.Overflow.SHRINK;
        label.enableWrapText = wrap;
        return label;
    }
}
