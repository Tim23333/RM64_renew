import {
    assetManager, BlockInputEvents, Button, Color, EditBox, Graphics, ImageAsset, isValid,
    Label, Mask, Node, Rect as CocosRect, ScrollView, Sprite, SpriteFrame, Texture2D, UITransform, Vec2,
} from 'cc';
import { fitSafeFrame } from '../../shell/ShellLayout';
import type { Mode, Viewport } from '../../shell/ShellLayout';
import { OriginalPage } from '../OriginalPage';
import type { RectData } from '../OriginalPage';
import { CLASSIC_LIST_HEIGHT, CLASSIC_ROW_HEIGHT } from './classic-route';
import type { ClassicCatalogSong, ClassicRoute } from './classic-route';
import type { ClassicChart } from './round-session';

const CARD_ACTIONS: readonly Mode[] = ['classic-4', 'classic-5', 'classic-6', 'papa', 'weekly', 'online'];
const DIFFICULTY_BUTTONS = ['Button8', 'Button7', 'Button3'];
const DIFFICULTY_CAPTIONS = ['EZ', 'NM', 'HD'];
// Same SongLevelDigits bands and glyph geometry as OnlineView.songLevel.
const LEVEL_BAND_ENDS = [4, 6, 7, 9, 10, 12, 15, 65535];
const PANEL_TINT = new Color(15, 26, 49, 230);
// Preserve the artwork beside the jacket and around the right-hand rating.
const ROW_ENDS = [220, 196] as const;

export class SelectionView {
    private root?: Node;
    private art?: OriginalPage;
    private levelArt?: OriginalPage;
    private width = 960;
    private viewport!: Viewport;
    private active?: { route: ClassicRoute; select: () => void; back: () => void; refresh: () => void;
        importLibrary?: () => void };
    private overlay?: Node;
    private input?: EditBox;
    private editing = false;
    private searchText?: Label;
    private catalogResults?: Node;
    private paintCatalogDifficulty?: () => void;

    constructor(private readonly parent: Node) {}

    get overlayVisible(): boolean { return !!this.overlay; }
    get ready(): boolean { return this.art !== undefined && this.levelArt !== undefined; }
    async load(): Promise<void> {
        [this.art, this.levelArt] = await Promise.all([
            OriginalPage.open('selection'), OriginalPage.open('song-level-digits'),
        ]);
    }

    modes(viewport: Viewport, enabled: Readonly<Record<Mode, boolean>>, enter: (mode: Mode) => void, back: () => void): void {
        const stage = this.begin(viewport, 'SelectMode');
        const art = this.art!;
        for (const name of ['Picture5', 'Picture11', 'Picture12', 'Picture2']) {
            const ref = art.control('SelectMode', name);
            const [x, y, w, h] = ref.rect;
            const rect = name === 'Picture2' ? this.contentRect([x, 640 - h, w, h]) :
                [x, y, name === 'Picture12' ? w + this.width - 960 : w, h] as RectData;
            art.sprite(stage, name, rect, ref.image!);
        }
        art.caption(stage, 'ModeTitle', [(this.width - 420) / 2, 38, 420, 53], '选择您要玩的模式', 33);
        this.sourceButton(stage, 'SelectMode', 'btnBack', 'back', back);
        CARD_ACTIONS.forEach((mode, index) => {
            const ref = art.control('SelectMode', `PictureMode${index}`);
            const [, y, w] = ref.rect;
            const rect = this.contentRect(ref.rect);
            const sprite = art.sprite(stage, mode, rect, ref.image!);
            if (enabled[mode]) {
                const border = art.box(stage, `ModePressed${index}`, [0, 0, 960, 640]);
                for (const piece of art.controlNames('SelectMode').filter(name => name.startsWith(`PanelRect${index}/`))) {
                    const { rect: pieceRect, image } = art.control('SelectMode', piece);
                    art.sprite(border, piece, this.contentRect(pieceRect), image!);
                }
                border.active = false;
                this.bind(sprite.node, () => enter(mode));
                sprite.node.on(Node.EventType.TOUCH_START, () => border.active = true);
                sprite.node.on(Node.EventType.TOUCH_END, () => border.active = false);
                sprite.node.on(Node.EventType.TOUCH_CANCEL, () => border.active = false);
            } else {
                sprite.color = new Color(142, 142, 142);
                art.caption(stage, `${mode}-closed`, [rect[0] + 18, y + 99, w - 36, 32], '暂未开放', 19);
            }
        });
    }

    catalog(viewport: Viewport, route: ClassicRoute, select: () => void, back: () => void, refresh: () => void,
        importLibrary?: () => void): void {
        this.active = { route, select, back, refresh, importLibrary };
        this.drawCatalog(viewport);
    }

    dismissOverlay(): boolean {
        if (!this.overlay) return false;
        if (this.editing || this.input?.isFocused()) {
            this.input?.blur();
            this.editing = false;
            return true;
        }
        this.input = undefined;
        this.searchText = undefined;
        this.overlay.removeFromParent();
        this.overlay.destroy();
        this.overlay = undefined;
        return true;
    }

    hide(): void {
        this.input?.blur();
        this.input = undefined;
        this.editing = false;
        this.searchText = undefined;
        this.overlay = undefined;
        this.catalogResults = undefined;
        this.paintCatalogDifficulty = undefined;
        this.root?.removeFromParent();
        this.root?.destroy();
        this.root = undefined;
    }

    dispose(): void {
        this.hide();
        this.art?.close(); this.art = undefined;
        this.levelArt?.close(); this.levelArt = undefined;
    }

    private begin(viewport: Viewport, page: 'SelectMode' | 'SelectSong'): Node {
        this.hide();
        this.viewport = viewport;
        const { canvas } = viewport;
        const { scale, x: left, y: top, width } = fitSafeFrame(viewport, 960, 640);
        this.width = width;
        const art = this.art!;
        const root = art.box(this.parent, page, [0, 0, 960, 640]);
        root.setScale(scale, scale);
        root.setPosition(left + 480 * scale - canvas.width / 2, canvas.height / 2 - top - 320 * scale);
        this.root = root;
        const background = Math.max(canvas.width / (960 * scale), canvas.height / (640 * scale));
        art.sprite(root, 'Background', [(canvas.width / scale - 960 * background) / 2 - left / scale,
            (canvas.height / scale - 640 * background) / 2 - top / scale,
            960 * background, 640 * background], art.control(page, 'FixedWindow1').image!);
        return root;
    }

    private contentRect([x, y, width, height]: RectData): RectData {
        return [x + (this.width - 960) / 2, y, width, height];
    }

    private rightRect([x, y, width, height]: RectData): RectData {
        return [x + this.width - 960, y, width, height];
    }

    private drawCatalog(viewport: Viewport): void {
        const stage = this.begin(viewport, 'SelectSong');
        const { route, back } = this.active!;
        const art = this.art!;
        const extra = this.width - 960;
        for (const name of ['Picture5', 'Picture7', 'Picture8', 'Picture6']) {
            const ref = art.control('SelectSong', name);
            const [x, y, w, h] = ref.rect;
            const rect: RectData = [x, y, name === 'Picture8' ? w + extra : w, h];
            art.sprite(stage, name, rect, ref.image!);
        }
        art.text(stage, 'SelectSong', 'Label3');
        this.sourceButton(stage, 'SelectSong', 'Button1', 'back', back);
        const difficultyPaints = DIFFICULTY_BUTTONS.map((name, difficulty) => {
            const ref = art.control('SelectSong', name);
            const rect = ref.rect;
            const sprite = art.sprite(stage, `difficulty-${difficulty}`, rect, ref.image!);
            const paint = () => art.setPicture(sprite, route.difficulty === difficulty ? ref.pressed! : ref.image!);
            paint();
            this.bind(sprite.node, () => {
                if (route.difficulty === difficulty) return;
                route.setDifficulty(difficulty);
                difficultyPaints.forEach(update => update());
                this.paintCatalogDifficulty?.();
            });
            sprite.node.on(Node.EventType.TOUCH_START, () => art.setPicture(sprite, ref.pressed!));
            sprite.node.on(Node.EventType.TOUCH_END, paint);
            sprite.node.on(Node.EventType.TOUCH_CANCEL, paint);
            art.caption(stage, `difficulty-label-${difficulty}`, rect, DIFFICULTY_CAPTIONS[difficulty], ref.font!);
            return paint;
        });
        const speedMessage = () => route.settingsError ? `调速设置读取或保存失败 · ${route.settingsError}` : '';
        if (route.settings) {
            const disc = art.control('SelectSong', `Picture${route.settings.speed}`);
            const wheel = art.sprite(stage, 'SpeedDisc', [0, disc.rect[1], disc.rect[2], disc.rect[3]], disc.image!);
            const status = art.caption(stage, 'SpeedError', [15, 465, 235, 35], speedMessage(), 20);
            const cycle = () => {
                route.cycleSpeed();
                art.setPicture(wheel, art.control('SelectSong', `Picture${route.settings!.speed}`).image!);
                status.string = speedMessage();
            };
            this.bind(wheel.node, cycle);
            const [, y, w, h] = art.rect('SelectSong', 'Button6');
            this.sourceButton(stage, 'SelectSong', 'Button6', 'SpeedControl', cycle, [0, y, w, h]);
        } else if (route.settingsError) {
            art.caption(stage, 'SpeedError', [15, 465, 235, 35], speedMessage(), 20);
        }

        const filterRect = this.rightRect(art.rect('SelectSong', 'btnSongType'));
        this.sourceButton(stage, 'SelectSong', 'btnSongType', 'filter', () => this.openFilters(), filterRect);
        const category = route.filters?.filters.find(row => row.id === route.filterId)?.title ?? '全部';
        art.caption(stage, 'FilterName', filterRect, category, 23);
        this.iconButton(stage, 'search', this.rightRect([648, 17, 49, 64]), 'search', () => this.openSearch());
        this.drawCatalogResults(stage);
    }

    private drawCatalogResults(stage: Node): void {
        const { route, select, refresh, importLibrary } = this.active!;
        const art = this.art!;
        this.catalogResults?.removeFromParent();
        this.catalogResults?.destroy();
        const results = art.box(stage, 'ClassicCatalogResults', [0, 0, 960, 640]);
        this.catalogResults = results;
        const [sourceX, top, sourceWidth, height] = art.rect('SelectSong', 'SelectSongListBoxAdv');
        const left = sourceX + 12;
        const width = sourceWidth + this.width - 960 - 12;
        const songs = route.pageSongs;
        const list = this.scroll(results, 'SongList', [left, top, width, height], songs.length * CLASSIC_ROW_HEIGHT);
        const mounted = new Map<number, ReturnType<SelectionView['row']>>();
        this.paintCatalogDifficulty = () => {
            for (const row of mounted.values()) row.paintDifficulty();
        };
        const scroll = () => {
            if (this.catalogResults !== results) return;
            route.setListScroll(list.getScrollOffset().y);
            const first = Math.floor(route.listScroll / CLASSIC_ROW_HEIGHT);
            const end = Math.min(songs.length, Math.ceil((route.listScroll + CLASSIC_LIST_HEIGHT) / CLASSIC_ROW_HEIGHT));
            for (const [index, row] of mounted) {
                if (index >= first && index < end) continue;
                row.node.removeFromParent();
                row.node.destroy();
                mounted.delete(index);
            }
            for (let i = first; i < end; ++i) {
                if (!mounted.has(i)) mounted.set(i, this.row(list.content!, songs[i], i, width, route, chart => {
                    route.setListScroll(list.getScrollOffset().y);
                    route.select(chart);
                    if (route.page === 'detail') select();
                    else this.drawCatalogResults(stage);
                }));
            }
        };
        list.scrollToOffset(new Vec2(0, route.listScroll), 0);
        scroll();
        list.node.on(ScrollView.EventType.SCROLLING, scroll);
        list.node.on(ScrollView.EventType.SCROLL_ENDED, scroll);

        const count = route.listCount;
        const pages = route.listPages;
        const foot = left + (width - 440) / 2;
        this.iconButton(results, 'previous', [foot, 584, 52, 48], 'prev', route.listPage > 0 ?
            () => { route.turnPage(route.listPage - 1); this.drawCatalogResults(stage); } : undefined);
        this.iconButton(results, 'next', [foot + 388, 584, 52, 48], 'next', route.listPage + 1 < pages ?
            () => { route.turnPage(route.listPage + 1); this.drawCatalogResults(stage); } : undefined);
        art.caption(results, 'page-count', [foot + 60, 584, 320, 48],
            `第 ${pages ? route.listPage + 1 : 0} / ${pages} 页 · 共 ${count} 首`, 23);
        if (route.error || !count) {
            art.caption(results, 'CatalogStatus', [left + 24, top + 108, width - 48, 60], route.error ??
                (route.hasSongs ? '当前筛选没有歌曲' : '当前键型没有可选谱面'), 25);
            if (route.error) this.textButton(results, 'refresh', [left + 95, top + 176, 150, 49], '重试', refresh);
            else if (!route.hasSongs && importLibrary) {
                this.textButton(results, 'import', [left + 95, top + 176, 150, 49], '导入曲库', importLibrary);
            }
        }
    }

    private row(content: Node, song: ClassicCatalogSong, index: number, width: number,
        route: ClassicRoute, choose: (chart: ClassicChart) => void): { node: Node; paintDifficulty: () => void } {
        const art = this.art!;
        const display = song.display;
        const row = art.box(content, `chart-${index}`, [480, 320 + index * CLASSIC_ROW_HEIGHT, width, CLASSIC_ROW_HEIGHT]);
        const extra = width - art.rect('SongRow', 'SelectBtn')[2];
        const local = (name: string): RectData => {
            const [x, y, w, h] = art.rect('SongRow', name);
            const right = name === 'picSongDiffBG' ? extra : 0;
            const text = name === 'SongNameTxt' || name === 'SingerTxt' ? extra : 0;
            return [480 - width / 2 + x + right, 320 - CLASSIC_ROW_HEIGHT / 2 + y, w + text, h];
        };
        const skin = art.control('SongRow', 'SelectBtn');
        const base = route.selectedSongId === display.song ? skin.pressed! : skin.image!;
        const bg = art.sprite(row, 'RowSkin',
            [480 - width / 2, 320 - CLASSIC_ROW_HEIGHT / 2, width, CLASSIC_ROW_HEIGHT], base, ROW_ENDS);
        const button = this.bind(row, () => {
            const chart = song.charts.get(route.difficulty);
            if (chart) choose(chart);
        }, bg, base, skin.pressed, ROW_ENDS);
        const titleRect = local('TitleImg');
        art.sprite(row, 'TitleImg', titleRect, art.control('SongRow', 'TitleImg').image!);
        if (display.titleImage) this.titleImage(row, titleRect, display.titleImage);
        art.sprite(row, 'TitleImgTop', local('TitleImgTop'), art.control('SongRow', 'TitleImgTop').image!);
        for (const [name, value] of [['SongNameTxt', display.title], ['SingerTxt', display.artist]] as const) {
            const label = art.caption(row, name, local(name), value, art.control('SongRow', name).font!);
            label.horizontalAlign = Label.HorizontalAlign.LEFT;
            label.overflow = Label.Overflow.CLAMP;
        }
        const download = art.sprite(row, 'DownImg', local('DownImg'), art.control('SongRow', 'DownImg').image!);
        const rating = local('picSongDiffBG');
        art.sprite(row, 'picSongDiffBG', rating, art.control('SongRow', 'picSongDiffBG').image!);
        const level = art.box(row, 'ChartLevel', [0, 0, 960, 640]);
        const paintDifficulty = () => {
            const chart = song.charts.get(route.difficulty);
            button.interactable = chart !== undefined;
            bg.color = chart ? Color.WHITE : new Color(145, 154, 168);
            download.node.active = chart !== undefined && !chart.available;
            for (const child of [...level.children]) {
                child.removeFromParent();
                child.destroy();
            }
            this.songLevel(level, rating, chart?.rating ?? null);
        };
        paintDifficulty();
        return { node: row, paintDifficulty };
    }

    private songLevel(row: Node, badge: RectData, rating: number | null): void {
        const [x, y, w, h] = badge;
        if (rating === null || !Number.isInteger(rating) || rating < 1 || rating > 65535) {
            const label = this.art!.caption(row, 'Rating', badge, '—', Math.round(h * .53));
            label.color = new Color(174, 198, 224);
            return;
        }
        const band = LEVEL_BAND_ENDS.findIndex(end => rating <= end);
        const digits = String(rating);
        const glyphH = Math.min(h * 1.23, (w * .84 / (.18 + digits.length * .82)) / .75);
        const glyphW = glyphH * .75, step = glyphW * .82;
        const groupW = glyphW + (digits.length - 1) * step;
        const start = x + (w - groupW) / 2;
        const glyphY = y + (h - glyphH) / 2;
        for (let i = 0; i < digits.length; i++) {
            this.levelArt!.sprite(row, `ClassicLevelDigit:${i}`, [start + step * i, glyphY, glyphW, glyphH],
                `${band}:${digits[i]}`);
        }
    }

    private openFilters(): void {
        const { route } = this.active!;
        const art = this.art!;
        const stage = this.panel('CategoryOverlay');
        const panel = this.rightRect(art.rect('SelectSong', 'Panel1'));
        const [x, y, w] = panel;
        art.sprite(stage, 'Panel1', panel, art.control('SelectSong', 'Panel1').image!);
        const filters = route.filters?.filters;
        if (!filters?.length) {
            art.caption(stage, 'CategoryUnavailable', [x, y + 13, w, 52],
                filters ? '暂无分类' : '分类暂不可用', 20);
            return;
        }
        const bounds = this.rightRect(art.rect('SelectSong', 'ListBoxAdv1'));
        const lw = bounds[2];
        const list = this.scroll(stage, 'CategoryList', bounds, filters.length * 75);
        filters.forEach((filter, i) => {
            const rect: RectData = [480, 320 + i * 75, lw, 75];
            const image = art.control('Category', filter.id === route.filterId ? 'Picture2' : 'Picture1').image!;
            this.iconButton(list.content!, `category-${filter.id}`, rect, image, () => {
                route.setFilter(filter.id);
                this.drawCatalog(this.viewport);
            });
            art.caption(list.content!, `category-title-${i}`, rect, filter.title, 23);
        });
    }

    private openSearch(message = ''): void {
        const { route } = this.active!;
        const art = this.art!;
        const stage = this.panel('SearchOverlay');
        const [x] = this.rightRect([282, 23, 358, 62]);
        art.sprite(stage, 'SearchSkin', [x, 23, 358, 62], 'search-panel');
        const node = art.box(stage, 'SearchInput', [x + 12, 23, 233, 62]);
        // Bind both labels before EditBox creates its default labels on activation.
        node.active = false;
        const edit = node.addComponent(EditBox);
        const label = art.caption(node, 'InputText', [480 - 108, 320 - 22, 216, 44], '', 21);
        label.horizontalAlign = Label.HorizontalAlign.LEFT;
        edit.textLabel = label;
        const placeholder = art.caption(node, 'InputPlaceholder', [480 - 108, 320 - 22, 216, 44], '', 21);
        placeholder.horizontalAlign = Label.HorizontalAlign.LEFT;
        placeholder.color = new Color(164, 183, 205);
        edit.placeholderLabel = placeholder;
        edit.inputMode = EditBox.InputMode.SINGLE_LINE;
        edit.placeholder = '请输入歌名';
        edit.maxLength = 100;
        edit.returnType = EditBox.KeyboardReturnType.SEARCH;
        edit.string = route.query;
        node.active = true;
        for (const text of [label, placeholder]) {
            text.node.getComponent(UITransform)!.setContentSize(216, 44);
            text.node.setPosition(0, 0);
        }
        this.input = edit;
        this.searchText = art.caption(stage, 'SearchFeedback', [x, 88, 358, 47], message, 22);
        node.on(EditBox.EventType.EDITING_DID_BEGAN, () => { this.editing = true; });
        node.on(EditBox.EventType.EDITING_DID_ENDED, () => { this.editing = false; route.query = edit.string; });
        const submit = () => {
            const result = route.findNext(edit.string);
            if (result === 'found') {
                this.drawCatalog(this.viewport);
                this.openSearch('已定位 · 再点查找下一个');
            } else this.searchText!.string = result === 'empty' ? '请输入歌名' : '没有匹配的歌曲';
        };
        node.on(EditBox.EventType.EDITING_RETURN, submit);
        this.textButton(stage, 'find-next', [x + 237, 27, 79, 52], '查找', submit);
        this.textButton(stage, 'close-search', [x + 319, 27, 36, 52], '×', () => {
            this.input?.blur();
            this.editing = false;
            this.dismissOverlay();
        });
    }

    private panel(name: string): Node {
        this.dismissOverlay();
        const stage = this.art!.box(this.root!, name, [0, 0, 960, 640]);
        this.art!.box(stage, 'InputShield', [0, 0, this.width, 640]).addComponent(BlockInputEvents)
            .node.on(Node.EventType.TOUCH_END, () => this.dismissOverlay());
        this.overlay = stage;
        return stage;
    }

    private scroll(parent: Node, name: string, bounds: RectData, contentHeight: number): ScrollView {
        const [, , width, height] = bounds;
        const node = this.art!.box(parent, name, bounds);
        node.addComponent(Mask).type = Mask.Type.GRAPHICS_RECT;
        const scroll = node.addComponent(ScrollView);
        scroll.horizontal = false;
        scroll.elastic = false;
        const content = this.art!.box(node, 'Content', [0, 0, width, Math.max(height, contentHeight)]);
        content.getComponent(UITransform)!.setAnchorPoint(0, 1);
        content.setPosition(-width / 2, height / 2);
        scroll.content = content;
        return scroll;
    }

    private sourceButton(parent: Node, page: string, source: string, name: string, action: () => void,
        rect = this.art!.rect(page, source), image = this.art!.control(page, source).image!): void {
        const sprite = this.art!.sprite(parent, name, rect, image);
        this.bind(sprite.node, action, sprite, image, this.art!.control(page, source).pressed);
    }

    private iconButton(parent: Node, name: string, rect: RectData, image: string, action?: () => void): void {
        const sprite = this.art!.sprite(parent, name, rect, image);
        if (action) this.bind(sprite.node, action);
        else sprite.color = new Color(127, 127, 127);
    }

    private textButton(parent: Node, name: string, rect: RectData, value: string, action: () => void): void {
        const node = this.art!.box(parent, name, rect);
        const graphics = node.addComponent(Graphics);
        graphics.fillColor = PANEL_TINT;
        graphics.roundRect(-rect[2] / 2, -rect[3] / 2, rect[2], rect[3], 6);
        graphics.fill();
        this.art!.caption(node, 'Caption', [480 - rect[2] / 2, 320 - rect[3] / 2, rect[2], rect[3]], value, 20);
        this.bind(node, action);
    }

    private bind(node: Node, action: () => void, sprite?: Sprite, normal?: string, pressed?: string,
        ends?: readonly [number, number]): Button {
        const button = node.addComponent(Button);
        button.transition = Button.Transition.NONE;
        if (sprite && pressed && normal) {
            node.on(Node.EventType.TOUCH_START, () => this.art!.setPicture(sprite, pressed, ends));
            const restore = () => this.art!.setPicture(sprite, normal, ends);
            node.on(Node.EventType.TOUCH_END, restore);
            node.on(Node.EventType.TOUCH_CANCEL, restore);
        }
        node.on(Button.EventType.CLICK, action);
        return button;
    }

    private titleImage(parent: Node, rect: RectData, url: string): void {
        const owner = this.root!;
        const node = this.art!.box(parent, 'TitleImage', rect);
        assetManager.loadRemote<ImageAsset>(url, { cacheAsset: false }, (error, image) => {
            if (error || this.root !== owner || !isValid(node, true)) return;
            const texture = new Texture2D();
            texture.image = image;
            const frame = new SpriteFrame();
            const w = Math.min(image.width, image.height * rect[2] / rect[3]);
            const h = Math.min(image.height, image.width * rect[3] / rect[2]);
            frame.reset({ texture, rect: new CocosRect((image.width - w) / 2, (image.height - h) / 2, w, h) });
            const sprite = node.addComponent(Sprite);
            sprite.sizeMode = Sprite.SizeMode.CUSTOM;
            sprite.spriteFrame = frame;
            node.once(Node.EventType.NODE_DESTROYED, () => { frame.destroy(); texture.destroy(); });
        });
    }
}
