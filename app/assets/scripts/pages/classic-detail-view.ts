import {
    assetManager, Button, Color, ImageAsset, Label, Node, Rect, Sprite,
    SpriteFrame, Texture2D,
} from 'cc';
import type { Viewport } from '../../shell/ShellLayout';
import { OriginalPage } from '../OriginalPage';
import type { RectData } from '../OriginalPage';
import { DIFFICULTIES } from './classic-route';
import type { ClassicRoute } from './classic-route';
import type { ClassicEffectOptions } from './round-session';

// Fixed 1.8.4-personal MusicInfo: Picture22 is the backing, Picture27 is the title.
const TITLE_RECT: RectData = [71, 170, 148, 60];
const SUPER_TIME_NEXT = [1, 2, 0] as const;
const GAME_EFFECT_NEXT = [1, 2, 3, 0] as const;
const BADGES = [
    { label: 'LabelSuperTime', title: 'SuperTime', control: 'MPicSuperTime', first: 40, field: 'superTime' },
    { label: 'LabelEffect', title: '游戏效果', control: 'MPicEffect', first: 43, field: 'gameEffect' },
    { label: 'LabelMirror', title: '趣味键位', control: 'MPicMirror', first: 47, field: 'mirror' },
] as const;

type CoverResult = { url: string } | { error: string };
type DetailModel = {
    title: string;
    artist: string;
    durationUs?: number;
    noteCount?: number;
    keys: number;
    difficulty?: string;
    rating?: number;
    officialRating?: boolean;
    cover?: string | ((accept: (result: CoverResult) => void) => () => void);
    history: { runs: number; best: number | null } | { creator?: string };
    favorite?: { selected: boolean; action?: () => void };
    variants?: { count: number; action?: () => void };
    status: string;
};

type DetailActions = {
    current: () => boolean;
    start?: () => void;
    history?: () => void;
    back: () => void;
    readOptions: () => ClassicEffectOptions | undefined;
    optionsError: () => string | undefined;
    options: (options: ClassicEffectOptions) => void;
};

/** Shared MusicInfo presentation. Each mode supplies its own data and actions. */
export class ClassicDetailView {
    private art?: OriginalPage;
    private root?: Node;
    private coverFrame?: SpriteFrame;
    private coverTexture?: Texture2D;
    private cancelCover?: () => void;
    private disposed = false;
    private contentWidth = 960;

    constructor(private readonly parent: Node) {}

    async load(): Promise<void> {
        if (this.disposed) throw new Error('ClassicDetailView is disposed');
        if (this.art) return;
        const art = await OriginalPage.open('classic-detail');
        // Loading may finish after the owner has disposed the page.
        if (this.disposed || this.art) art.close();
        else this.art = art;
    }

    mount(viewport: Viewport, route: ClassicRoute, actions: { start: () => void; history: () => void; back: () => void;
        options: (options: ClassicEffectOptions) => void }): void {
        if (route.page !== 'detail' || !route.detail) throw new Error('ClassicDetailView requires the detail route');
        const detail = route.detail;
        this.present(viewport, {
            ...detail,
            difficulty: DIFFICULTIES[detail.difficulty],
            rating: detail.rating ?? undefined,
            cover: detail.titleImage,
            status: route.error ?? (detail.available ? '' : '谱面或本地媒体不可用'),
        }, {
            ...actions,
            current: () => route.page === 'detail' && route.detail === detail,
            start: detail.available && !route.error ? () => { if (!route.error) actions.start(); } : undefined,
            readOptions: () => route.options,
            optionsError: () => route.optionsError,
        });
    }

    present(viewport: Viewport, detail: DetailModel, actions: DetailActions, parent = this.parent): void {
        if (!this.art || this.disposed) throw new Error('ClassicDetailView.load() must complete before mount');
        this.hide();
        const art = this.art;
        const { canvas, safe } = viewport;
        const scale = safe.height / 640;
        this.contentWidth = safe.width / scale;
        const centerY = safe.y + safe.height / 2;
        const root = art.box(parent, 'ClassicDetail', [0, 0, 960, 640]);
        root.setScale(scale, scale);
        root.setPosition(safe.x + 480 * scale - canvas.width / 2, canvas.height / 2 - centerY);
        this.root = root;

        // Backing follows the full safe width. Foreground artwork remains uniformly scaled.
        const coverScale = Math.max(canvas.width / (960 * scale), canvas.height / (640 * scale));
        const bw = 960 * coverScale;
        const bh = 640 * coverScale;
        art.sprite(root, 'Background', [(canvas.width / 2 - safe.x) / scale - bw / 2,
            320 + (canvas.height / 2 - centerY) / scale - bh / 2, bw, bh],
        art.control('MusicInfo', 'FixedWindow1').image!);

        // Source XML lists some backing pieces after foreground controls; draw backing first.
        for (const name of ['Picture7', 'Picture12', 'Picture11', 'Picture10', 'Picture9', 'Picture8',
            'Picture6', 'Picture5', 'Picture4', 'Picture22', 'Picture23', 'Picture24',
            'Picture21', 'Picture20', 'Picture19', 'picSongDiffBG']) {
            this.picture(root, 'MusicInfo', name);
        }
        // Shared native topbar frames, pinned from the same authorized 1.8.4-personal APK.
        for (const name of ['Picture5', 'Picture7', 'Picture8']) this.picture(root, 'Topbar', name);
        art.caption(root, 'DetailHeading', [91, 11, 142, 45], '歌曲详情', 30);
        this.button(root, 'Topbar', 'Button1', actions.back);

        this.text(root, 'Label4', detail.title === '' ? '曲名未提供' : detail.title, new Color(255, 200, 118));
        this.text(root, 'Label5', detail.artist === '' ? '作者未提供' : detail.artist, new Color(133, 86, 18));
        if (detail.durationUs !== undefined) {
            const seconds = Math.ceil(detail.durationUs / 1_000_000);
            this.text(root, 'Label6', `时间 ${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, '0')}`);
        } else this.text(root, 'Label6', '时间 未提供');
        this.text(root, 'Label7', `音符总数 ${detail.noteCount ?? '未提供'}`);
        this.text(root, 'Label8', `${detail.keys}Key ${detail.difficulty ?? '难度未提供'}`);
        art.caption(root, 'Rating', this.rect(art.rect('MusicInfo', 'picSongDiffBG'), true),
            detail.rating === undefined ? '等级 未提供' : `Lv.${detail.rating}${detail.officialRating ? ' · 原版' : ''}`, 24);
        if (detail.variants) this.action(root, 'DetailVariant', [796, 179, 105, 60],
            `选择谱面 · ${detail.variants.count}`, 18, detail.variants.action);
        if (detail.favorite) this.action(root, 'DetailFavorite', [723, 285, 154, 37],
            detail.favorite.selected ? '★ 取消收藏' : '☆ 收藏', 20, detail.favorite.action);

        art.sprite(root, 'Picture27', this.titleRect(), 'NewCommon_4:65');
        this.presentCover(root, detail.cover);

        for (const badge of BADGES) {
            this.picture(root, 'MusicInfo', badge.label);
            this.text(root, badge.label, badge.title);
        }
        let badgePanel: Node | undefined;
        const drawOptions = () => {
            badgePanel?.removeFromParent();
            badgePanel?.destroy();
            badgePanel = art.box(root, 'DetailOptions', [0, 0, 960, 640]);
            const current = actions.readOptions();
            for (const badge of BADGES) {
                const rect = this.rect(art.rect('MusicInfo', badge.control), true);
                const node = art.box(badgePanel, badge.control, rect);
                const value = current?.[badge.field];
                const frame = value === undefined ? undefined : `MusicInfo:${badge.first + Number(value)}`;
                if (frame) {
                    // All children use this control's local coordinates, including the hit box.
                    art.sprite(node, 'StateFrame', [480 - rect[2] / 2, 320 - rect[3] / 2, rect[2], rect[3]], frame);
                } else {
                    art.caption(node, 'StateUnavailable',
                        [480 - rect[2] / 2, 320 - rect[3] / 2, rect[2], rect[3]], '设置未读取', 18);
                }
                const button = node.addComponent(Button);
                button.transition = Button.Transition.NONE;
                button.interactable = current !== undefined;
                node.on(Button.EventType.CLICK, () => {
                    // Read at click time; a failed write keeps the platform-confirmed old value.
                    if (this.root !== root || !actions.current()) return;
                    const actual = actions.readOptions();
                    if (!actual) return;
                    const next: ClassicEffectOptions = {
                        superTime: badge.field === 'superTime' ? SUPER_TIME_NEXT[actual.superTime] : actual.superTime,
                        gameEffect: badge.field === 'gameEffect' ? GAME_EFFECT_NEXT[actual.gameEffect] : actual.gameEffect,
                        mirror: badge.field === 'mirror' ? !actual.mirror : actual.mirror,
                    };
                    actions.options(next);
                    if (this.root === root && actions.current()) drawOptions();
                });
            }
            art.caption(badgePanel, 'OptionsStatus', this.rect([225, 423, 480, 25]),
                actions.optionsError() ?? '', 16);
        };
        drawOptions();
        const history = detail.history;
        if ('runs' in history) {
            this.text(root, 'Label9', '本机成绩');
            this.text(root, 'Label10', `本地游玩 ${history.runs} 次`);
            this.text(root, 'Label12', '我的最高分');
            this.text(root, 'Label20', history.best === null ?
                (history.runs === 0 ? '暂无成绩' : '未提供') : String(history.best), new Color(255, 200, 118));
        } else {
            this.text(root, 'Label9', '全球排行');
            if (history.creator) this.text(root, 'Label10', `谱师 ${history.creator}`);
        }
        this.action(root, 'DetailHistory', [327, 579, 211, 47], '更多排名', 29, actions.history);

        const start = this.picture(root, 'MusicInfo', 'btnStart');
        const startAction = actions.start;
        if (startAction) {
            let submitted = false;
            this.bind(start, 'MusicInfo', 'btnStart', () => {
                // A stale view or a repeated click must not submit another entry intent.
                if (submitted || this.root !== root || !actions.current()) return;
                submitted = true;
                start.node.getComponent(Button)!.interactable = false;
                startAction();
            });
        } else {
            start.color = new Color(132, 132, 132);
            start.node.addComponent(Button).interactable = false;
        }
        art.caption(root, 'DetailStatus', this.rect([545, 579, 350, 40]), detail.status, 20);
    }

    hide(): void {
        this.cancelCover?.();
        this.cancelCover = undefined;
        if (this.root) {
            this.root.removeFromParent();
            this.root.destroy();
            this.root = undefined;
        }
        this.coverFrame?.destroy();
        this.coverTexture?.destroy();
        this.coverFrame = undefined;
        this.coverTexture = undefined;
    }

    dispose(): void {
        this.disposed = true;
        this.hide();
        this.art?.close();
        this.art = undefined;
    }

    private text(parent: Node, name: string, value: string, color = Color.WHITE): Label {
        const control = this.art!.control('MusicInfo', name);
        const label = this.art!.caption(parent, name, this.rect(control.rect, BADGES.some(badge => badge.label === name)),
            value, control.font!);
        label.horizontalAlign = Label.HorizontalAlign.LEFT;
        label.isBold = true;
        label.color = color;
        return label;
    }

    private button(parent: Node, page: string, name: string, action: () => void): void {
        this.bind(this.picture(parent, page, name), page, name, action);
    }

    private action(parent: Node, name: string, rect: RectData, text: string, size: number, action?: () => void): Label {
        const label = this.art!.caption(parent, name, this.rect(rect), text, size);
        label.isBold = true;
        label.color = action ? new Color(255, 200, 118) : new Color(170, 166, 158);
        if (action) {
            label.node.addComponent(Button);
            label.node.on(Button.EventType.CLICK, action);
        }
        return label;
    }

    private bind(sprite: Sprite, page: string, name: string, action: () => void): void {
        const art = this.art!;
        const ref = art.control(page, name);
        const button = sprite.node.addComponent(Button);
        button.transition = Button.Transition.NONE;
        if (ref.pressed) {
            sprite.node.on(Node.EventType.TOUCH_START, () => art.setPicture(sprite, ref.pressed!));
            const restore = () => art.setPicture(sprite, ref.image!);
            sprite.node.on(Node.EventType.TOUCH_END, restore);
            sprite.node.on(Node.EventType.TOUCH_CANCEL, restore);
        }
        sprite.node.on(Button.EventType.CLICK, action);
    }

    private presentCover(root: Node, source: DetailModel['cover']): void {
        const request = typeof source === 'function' ? source : undefined;
        const status = this.art!.caption(root, 'TitleStatus', [this.titleRect()[0] - 13, 230, 200, 19], '', 16);
        const retry = request ? this.action(root, 'DetailRetryCover', [58, 248, 200, 17], '重试曲绘', 16, () => load()) : undefined;
        const fail = (error: string) => {
            status.string = error;
            if (retry) retry.node.active = true;
        };
        const load = () => {
            if (retry) retry.node.active = false;
            status.string = '题图读取中';
            if (request) {
                this.cancelCover = request(result => {
                    if (this.root !== root) return;
                    if ('error' in result) fail(result.error);
                    else this.loadCover(root, result.url, status, fail);
                });
            } else if (typeof source === 'string') this.loadCover(root, source, status, fail);
        };
        if (source) load();
    }

    private loadCover(root: Node, url: string, status: Label, fail: (error: string) => void): void {
        assetManager.loadRemote<ImageAsset>(url, { cacheAsset: false }, (error, image) => {
            // The route may have changed while the platform's local media URL was loading.
            if (this.root !== root) return;
            if (error) {
                fail('题图读取失败');
                return;
            }
            const texture = new Texture2D();
            texture.image = image;
            const frame = new SpriteFrame();
            const rect = this.titleRect();
            const w = Math.min(image.width, image.height * rect[2] / rect[3]);
            const h = Math.min(image.height, image.width * rect[3] / rect[2]);
            frame.reset({ texture, rect: new Rect((image.width - w) / 2, (image.height - h) / 2, w, h) });
            const sprite = this.art!.box(root, 'SongTitleImage', rect).addComponent(Sprite);
            sprite.sizeMode = Sprite.SizeMode.CUSTOM;
            sprite.spriteFrame = frame;
            this.coverFrame = frame;
            this.coverTexture = texture;
            status.node.active = false;
        });
    }

    /** Stretch allocation/flat backing; keep artwork size and center it inside that allocation. */
    private rect([x, y, w, h]: RectData, artwork = false): RectData {
        const horizontal = this.contentWidth / 960;
        return artwork ? [(x + w / 2) * horizontal - w / 2, y, w, h] : [x * horizontal, y, w * horizontal, h];
    }

    private titleRect(): RectData {
        return [58 * this.contentWidth / 960 + TITLE_RECT[0] - 58, TITLE_RECT[1], TITLE_RECT[2], TITLE_RECT[3]];
    }

    private picture(parent: Node, page: string, name: string): Sprite {
        const control = this.art!.control(page, name);
        const [x, y, w, h] = control.rect;
        const horizontal = this.contentWidth / 960;
        let rect: RectData;
        if (page === 'Topbar') {
            // Keep the home/title decoration intact, extending only the one-pixel red strip.
            rect = name === 'Picture8' ? [x, y, this.contentWidth - x, h] : control.rect;
        } else if (name === 'Picture22') rect = [x * horizontal, y, w, h];
        else if (name === 'Picture23') {
            const left = 58 * horizontal + 200, right = 941 * horizontal - 29;
            rect = [left, y, right - left, h];
        } else if (name === 'Picture24') rect = [(x + w) * horizontal - w, y, w, h];
        else if (['Picture9', 'Picture5', 'Picture12'].includes(name)) rect = [x * horizontal, y, w, h];
        else if (['Picture8', 'Picture4', 'Picture11'].includes(name)) rect = [(x + w) * horizontal - w, y, w, h];
        else if (name === 'Picture10' || name === 'Picture6') {
            const left = 23 * horizontal + 33, right = 920 * horizontal - 33;
            rect = [left, y, right - left, h];
        } else if (name === 'Picture7') {
            const left = 23 * horizontal + 32, right = 920 * horizontal - 32;
            rect = [left, y, right - left, h];
        } else if (name === 'Picture21') rect = this.rect(control.rect);
        else rect = this.rect(control.rect, true);
        return this.art!.sprite(parent, name, rect, control.image!);
    }
}
