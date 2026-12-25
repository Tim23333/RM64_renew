import { assetManager, BlockInputEvents, Button, Color, Graphics, ImageAsset, isValid, Label, Mask, Node, Rect,
    ScrollView, Sprite, SpriteFrame, Texture2D, UITransform, Vec2 } from 'cc';
import type { Viewport } from '../../shell/ShellLayout';
import type { RectData } from '../OriginalPage';
import type { OriginalPage } from '../OriginalPage';
import { DIFFICULTIES } from './classic-route';
import type { ClassicRoute } from './classic-route';

const LIST: RectData = [278, 96, 671, 525];
const ROW_HEIGHT = 105;
const OUTCOME = ['完成', '失败', '退出'] as const;

type RankRow = { id: string | number; name: string; score: number; time: string; status: string; rank: number | null };
type RankPage = {
    prefix: 'History' | 'OnlineRank';
    song: string;
    artist: string;
    keys: number;
    difficulty: string;
    cover?: (accept: (url: string) => void) => void | (() => void);
    title: string;
    summary: string;
    error?: string;
    empty?: string;
    rows: readonly RankRow[];
    controls: readonly { id: string; label: string; selected?: boolean; action?: () => void }[];
    retry?: () => void;
    back: () => void;
    scroll: number;
    onScroll: (offset: number) => void;
    more: () => void;
};

function putFrame(art: OriginalPage, parent: Node, name: string, rect: RectData, frame: SpriteFrame): Sprite {
    const sprite = art.box(parent, name, rect).addComponent(Sprite);
    sprite.sizeMode = Sprite.SizeMode.CUSTOM;
    sprite.spriteFrame = frame;
    return sprite;
}

function rankSkin(skin: OriginalPage, sprite: Sprite, key: string): void {
    skin.setPicture(sprite, key);
    const [left, top, right, bottom] = skin.rect('Slice', key);
    if (!left && !top && !right && !bottom) return;
    const frame = sprite.spriteFrame!;
    frame.insetLeft = left;
    frame.insetTop = top;
    frame.insetRight = right;
    frame.insetBottom = bottom;
    sprite.type = Sprite.Type.SLICED;
}

function sliced(skin: OriginalPage, parent: Node, name: string, rect: RectData, key: string): Sprite {
    const sprite = skin.sprite(parent, name, rect, key);
    // Sliced sprite caps are in 3× atlas pixels; the local geometry stays in logical units.
    sprite.node.getComponent(UITransform)!.setContentSize(rect[2] * 3, rect[3] * 3);
    sprite.node.setScale(1 / 3, 1 / 3);
    rankSkin(skin, sprite, key);
    return sprite;
}

export function rankTime(epochMs: number): string {
    const date = new Date(epochMs);
    const pad = (value: number) => String(value).padStart(2, '0');
    return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ` +
        `${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`;
}

function rankButton(art: OriginalPage, skin: OriginalPage, page: Node, name: string, rect: RectData,
    kind: 'tab' | 'compact', caption: string, action?: () => void, selected = false): void {
    const normal = `rank9-${kind}-${selected ? 'selected' : action ? 'normal' : 'disabled'}`;
    const sprite = skin.sprite(page, name, rect, normal);
    const button = sprite.node.addComponent(Button);
    button.interactable = !!action;
    button.transition = Button.Transition.NONE;
    if (action) {
        sprite.node.on(Node.EventType.TOUCH_START, () => skin.setPicture(sprite, `rank9-${kind}-pressed`));
        const restore = () => skin.setPicture(sprite, normal);
        sprite.node.on(Node.EventType.TOUCH_END, restore);
        sprite.node.on(Node.EventType.TOUCH_CANCEL, restore);
        sprite.node.on(Button.EventType.CLICK, action);
    }
    art.caption(page, `${name}Caption`, rect, caption, kind === 'tab' ? 32 : 24);
}

function mountHeader(art: OriginalPage, skin: OriginalPage, root: Node, page: Node, model: RankPage,
    left: number, right: number, top: number, safeLeft: number, safeWidth: number): void {
    const prefix = model.prefix;
    const chrome = art.box(page, `${prefix}HeaderArt`, [left, top, right - left, 101 - top]);
    const width = right - left;
    const height = 101 - top;
    const at = ([x, y, w, h]: RectData): RectData =>
        [480 - width / 2 + x - left, 320 - height / 2 + y - top, w, h];
    const songX = safeLeft + safeWidth - 500;
    const edge = Math.max(0, safeLeft - left);
    const gap = songX - safeLeft - 460;
    if (top < 0) skin.sprite(chrome, `${prefix}TopBleed`, at([left, top, width, -top]), 'rank9-rail-top');
    if (edge > 0) skin.sprite(chrome, `${prefix}LeftBleed`, at([left, 0, edge, 101]), 'rank9-left-edge');
    skin.sprite(chrome, `${prefix}HeaderLeft`, at([safeLeft, 0, 460, 101]), 'rank9-head-left');
    if (gap > 0) skin.sprite(chrome, `${prefix}HeaderRail`, at([safeLeft + 460, 0, gap, 101]), 'rank9-head-rail');
    const tail = right - songX - 500;
    if (tail > 0) skin.sprite(chrome, `${prefix}RightBleed`, at([songX + 500, 0, tail, 101]), 'rank9-song-edge');
    const cover = art.box(chrome, `${prefix}Cover`, at([songX + 9, 30, 137, 55]));
    const mask = cover.addComponent(Mask);
    mask.type = Mask.Type.GRAPHICS_STENCIL;
    const stencil = cover.getComponent(Graphics)!;
    stencil.roundRect(-68.5, -27.5, 137, 55, 27.5);
    stencil.fill();
    if (model.cover) {
        const cancel = model.cover(url => {
            assetManager.loadRemote<ImageAsset>(url, { cacheAsset: false }, (error, image) => {
                if (error || !root.parent || !isValid(root, true)) return;
                const w = Math.min(image.width, image.height * 137 / 55);
                const h = Math.min(image.height, image.width * 55 / 137);
                const texture = new Texture2D();
                texture.image = image;
                const frame = new SpriteFrame();
                frame.reset({ texture, rect: new Rect((image.width - w) / 2, (image.height - h) / 2, w, h) });
                putFrame(art, cover, `${prefix}SongCover`, [411.5, 292.5, 137, 55], frame);
                cover.once(Node.EventType.NODE_DESTROYED, () => { frame.destroy(); texture.destroy(); });
            });
        });
        if (cancel) cover.once(Node.EventType.NODE_DESTROYED, cancel);
    }
    skin.sprite(chrome, `${prefix}HeaderSong`, at([songX, 0, 500, 101]), 'rank9-head-song');
    const song = art.caption(chrome, `${prefix}Song`, at([songX + 157, 26, 325, 29]), model.song, 27);
    song.horizontalAlign = Label.HorizontalAlign.LEFT;
    song.isBold = true;
    const artist = art.caption(chrome, `${prefix}Artist`, at([songX + 157, 62, 126, 24]), model.artist, 19);
    artist.horizontalAlign = Label.HorizontalAlign.LEFT;
    skin.sprite(chrome, `${prefix}KeyChip`, at([songX + 285, 55, 99, 38]), 'rank9-key-chip');
    skin.sprite(chrome, `${prefix}DifficultyChip`, at([songX + 385, 54, 101, 36]), 'rank9-difficulty-chip');
    art.caption(chrome, `${prefix}Keys`, at([songX + 285, 55, 99, 38]), `${model.keys}KEY`, 19);
    art.caption(chrome, `${prefix}Difficulty`, at([songX + 385, 54, 101, 36]), model.difficulty, 19);
}

export function mountClassicHistory(art: OriginalPage, skin: OriginalPage,
    digitFrame: (digit: number) => SpriteFrame, footerArt: OriginalPage,
    parent: Node, viewport: Viewport, route: ClassicRoute, back: () => void, refresh: () => void): Node {
    const history = route.history!;
    const { data } = history;
    const detail = route.detail!;
    return mountRankPage(art, skin, digitFrame, footerArt, parent, viewport, {
        prefix: 'History', title: '本地成绩',
        song: detail.title, artist: detail.artist, keys: detail.keys, difficulty: DIFFICULTIES[detail.difficulty] ?? '',
        cover: detail.titleImage ? accept => accept(detail.titleImage!) : undefined,
        summary: data && data.total > 0 ?
            `共${data.total}次游玩 · ${data.best === null ? '暂无完成成绩' : `最高${data.best}分`}` : '',
        error: history.error ? `读取个人成绩失败：${history.error}` : undefined,
        empty: data?.total === 0 ? '暂无此谱面的个人成绩' : undefined,
        controls: ([['score', '成绩排名'], ['time', '游玩记录']] as const).map(([sort, label]) => ({
            id: `HistorySort:${sort}`, label, selected: history.sort === sort,
            action: () => {
                if (route.history !== history || sort === history.sort) return;
                route.sortHistory(sort);
                refresh();
            },
        })),
        retry: history.error ? () => { route.reloadHistory(); refresh(); } : undefined,
        rows: data?.items.map(entry => ({ id: entry.runId, score: entry.score, rank: entry.rank,
            name: entry.roleId === 0 ? '未使用角色' : `${entry.roleName || `角色 ${entry.roleId}`} · Lv.${entry.roleLevel}`,
            time: rankTime(entry.playedAt), status: OUTCOME[entry.outcome],
        })) ?? [],
        back, scroll: history.scroll,
        onScroll: offset => { if (route.history === history) history.scroll = offset; },
        more: () => { if (route.history === history && route.nextHistoryPage()) refresh(); },
    });
}

export function mountRankPage(art: OriginalPage, skin: OriginalPage,
    digitFrame: (digit: number) => SpriteFrame, footerArt: OriginalPage,
    parent: Node, viewport: Viewport, model: RankPage): Node {
    const { prefix } = model;
    const { canvas, safe } = viewport;
    const root = art.box(parent, prefix === 'History' ? 'ClassicHistory' : 'OnlineRank', [480 - canvas.width / 2, 320 - canvas.height / 2,
        canvas.width, canvas.height]);
    root.addComponent(Mask).type = Mask.Type.GRAPHICS_RECT;
    root.addComponent(BlockInputEvents);
    const cover = Math.max(canvas.width / 960, canvas.height / 640);
    art.sprite(root, `${prefix}Background`, [480 - 480 * cover, 320 - 320 * cover, 960 * cover, 640 * cover],
        'NewCommon_2:2');
    const page = art.box(root, `${prefix}Stage`, [0, 0, 960, 640]);
    const scale = Math.min(safe.width / 960, safe.height / 640);
    page.setScale(scale, scale);
    page.setPosition(safe.x + safe.width / 2 - canvas.width / 2, canvas.height / 2 - safe.y - safe.height / 2);
    const safeWidth = safe.width / scale;
    const safeLeft = 480 - safeWidth / 2;
    const extra = safeWidth - 960;
    const at = ([x, y, w, h]: RectData): RectData => [safeLeft + x, y, w, h];
    const bleed = safeLeft - safe.x / scale;
    const right = bleed + canvas.width / scale;
    const top = (640 - canvas.height / scale) / 2 + page.position.y / scale;
    const bottom = top + canvas.height / scale;
    const chrome = art.box(page, `${prefix}Chrome`, [0, 0, 960, 640]);
    footerArt.sprite(chrome, `${prefix}Footer`, [bleed, 593, right - bleed, bottom - 593], 'NewCommon_4:1');
    const [dividerX] = at([258, 49, 62, 602]);
    skin.sprite(chrome, `${prefix}Divider`, [dividerX, 49, 62, 602], 'rank9-divider');
    mountHeader(art, skin, root, page, model, bleed, right, top, safeLeft, safeWidth);
    const button = (name: string, rect: RectData, label: string, action: () => void,
        normal = 'NewCommon_2:8', pressed = 'NewCommon_1:0', enabled = true) => {
        const sprite = art.sprite(page, name, rect, normal);
        const control = sprite.node.addComponent(Button);
        control.transition = Button.Transition.NONE;
        control.interactable = enabled;
        sprite.node.on(Node.EventType.TOUCH_START, () => { if (control.interactable) art.setPicture(sprite, pressed); });
        const restore = () => art.setPicture(sprite, normal);
        sprite.node.on(Node.EventType.TOUCH_END, restore);
        sprite.node.on(Node.EventType.TOUCH_CANCEL, restore);
        sprite.node.on(Button.EventType.CLICK, action);
        if (label) art.caption(page, `${name}Caption`, rect, label, 27);
    };
    button(`${prefix}Back`, [safeLeft + 12, 0, 79, 71], '', model.back, 'NewCommon_2:4', 'NewCommon_2:5');
    for (const [index, control] of model.controls.entries()) {
        rankButton(art, skin, page, control.id, at([36, 127 + 111 * index, 242, 103]),
            'tab', control.label, control.action, control.selected);
    }
    const status = art.box(page, `${prefix}StatusBar`, [0, 0, 960, 640]);
    status.setSiblingIndex(chrome.getSiblingIndex() + 1);
    sliced(skin, status, `${prefix}LeftFooter`, at([39, 545, 618, 95]), 'rank9-left-footer');
    art.caption(status, `${prefix}Title`, at([151, 573, 93, 28]), model.title, 20);
    const message = model.error ?? model.empty ?? model.summary;
    if (message) {
        const name = model.error ? 'Error' : model.empty ? 'Empty' : 'Summary';
        const label = art.caption(status, prefix + name, at([245, 573, model.rows.length ? 166 : 620, 31]), message, 20);
        label.horizontalAlign = Label.HorizontalAlign.LEFT;
        if (model.error) label.color = new Color(255, 174, 139);
    }
    if (model.retry && model.error) rankButton(art, skin, page, `${prefix}Retry`, at([42, 359, 195, 44]),
        'compact', '重新读取', model.retry);
    if (!model.rows.length) return root;

    const listRect = at([LIST[0], LIST[1], LIST[2] + extra, LIST[3]]);
    const [, , width, height] = listRect;
    const list = art.box(page, `${prefix}List`, listRect);
    // Preserve the list's last row and keep the tabs above their shared hit area.
    list.setSiblingIndex(status.getSiblingIndex() + 1);
    list.addComponent(Mask).type = Mask.Type.GRAPHICS_RECT;
    const scroll = list.addComponent(ScrollView);
    scroll.horizontal = false;
    scroll.elastic = false;
    const content = art.box(list, `${prefix}Rows`, [0, 0, width, Math.max(height, model.rows.length * ROW_HEIGHT)]);
    content.getComponent(UITransform)!.setAnchorPoint(0, 1);
    content.setPosition(-width / 2, height / 2);
    scroll.content = content;
    model.rows.forEach((entry, index) => drawRow(art, skin, digitFrame, content, prefix, entry, index, width));
    scroll.scrollToOffset(new Vec2(0, model.scroll), 0);
    list.on(ScrollView.EventType.SCROLLING, () => {
        model.onScroll(Math.max(0, scroll.getScrollOffset().y));
    });
    list.on(ScrollView.EventType.SCROLL_ENDED, () => {
        const offset = Math.max(0, scroll.getScrollOffset().y);
        const end = scroll.getMaxScrollOffset().y;
        model.onScroll(offset);
        if (end > 0 && offset >= end - 0.5) model.more();
    });
    return root;
}

function drawRow(art: OriginalPage, skin: OriginalPage,
    digitFrame: (digit: number) => SpriteFrame, parent: Node,
    prefix: RankPage['prefix'], entry: RankRow, index: number, width: number): void {
    const row = art.box(parent, `${prefix}Row:${entry.id}`, [480, 320 + index * ROW_HEIGHT, width, ROW_HEIGHT]);
    const extra = width - LIST[2];
    const withinRow = ([x, y, w, h]: RectData): RectData =>
        [x + (960 - width) / 2, y + (640 - ROW_HEIGHT) / 2, w, h];
    const background = sliced(skin, row, `${prefix}RowArt`, withinRow([0, 0, width, ROW_HEIGHT]), 'rank9-row-normal');
    row.on(Node.EventType.TOUCH_START, () => rankSkin(skin, background, 'rank9-row-pressed'));
    const restore = () => rankSkin(skin, background, 'rank9-row-normal');
    row.on(Node.EventType.TOUCH_END, restore);
    row.on(Node.EventType.TOUCH_CANCEL, restore);
    const field = (name: string, rect: RectData, label: string, size: number) => {
        const text = art.caption(row, prefix + name, withinRow(rect), label, size);
        text.horizontalAlign = Label.HorizontalAlign.LEFT;
        return text;
    };
    field(prefix === 'History' ? 'Role' : 'Name', [136, 9, 236 + extra, 26], entry.name, 24).color = new Color(255, 200, 118);
    field('ScoreCaption', [136, 39, 52, 30], '积分', 23);
    field('Score', [190, 39, 166 + extra, 25], String(entry.score), 23);
    field('Time', [136, 73, 250 + extra, 22], entry.time, 20).color = new Color(192, 192, 192);
    const rank = entry.rank;
    const longRank = rank !== null && rank >= 10000;
    field('Outcome', [392 + extra, 73, 144, 22], longRank ? `第 ${rank} 名` : entry.status, 20).color = new Color(192, 192, 192);
    field('Rank', [377 + extra, 30, 54, 35], rank === null ? '—' : '排名', 24).color = new Color(255, 205, 121);
    if (rank === null || longRank) return;
    for (const [column, digit] of Array.from(String(rank).padStart(4, '0'), Number).entries()) {
        putFrame(art, row, `${prefix}RankDigit:${column}`, withinRow([433 + extra + 25 * column, 31, 30, 36]), digitFrame(digit));
    }
}
