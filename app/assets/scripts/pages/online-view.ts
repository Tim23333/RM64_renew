import { assetManager, BlockInputEvents, Button, Color, EditBox, Graphics, ImageAsset, Label, Mask,
    Node, Rect, ScrollView, Sprite, SpriteFrame, Texture2D, UITransform, Vec2 } from 'cc';
import type { Viewport } from '../../shell/ShellLayout';
import { loadPageResources, OriginalPage } from '../OriginalPage';
import type { RectData } from '../OriginalPage';
import { ClassicDetailView } from './classic-detail-view';
import { mountRankPage, rankTime } from './classic-history-view';
import { ClassicEffectsArt } from './classic-effects';
import type { ClassicMotionLayout } from './classic-effects';
import { projectOnline, projectOnlineCatalog } from './online-layout';
import type { OnlineCanvas, OnlineCatalogCanvas } from './online-layout';
import { RECORDS_LIMIT, VARIANT_LIMIT } from './online-route';
import type { OnlineRoute } from './online-route';
import { ONLINE_DIFFICULTIES, samePartition, supportedChart } from './online-port';
import type { OnlineChart, OnlineCover, OnlineDifficulty, OnlineFailure, OnlineQueuedRun } from './online-port';
import type { ClassicEffectOptions, ClassicRoundPort, ClassicSpeed, OnlineClassicEntry } from './round-session';

const INK = new Color(240, 247, 255);
const DIM = new Color(174, 198, 224);
const GOLD = new Color(255, 220, 160);
const DIFFICULTY: Record<OnlineDifficulty, string> = { ez: '简单', nm: '一般', hd: '困难', mx: 'MX', sp: 'SP' };
const KEYS = [4, 5, 6] as const;
const QUEUE_LABEL: Record<OnlineQueuedRun['state'], string> = {
    pending: '等待上传', submitting: '正在上传', unknown: '待核对', confirming: '正在核对', blocked: '已阻止',
    conflict: '成绩冲突', confirmed: '服务器已确认', deleted: '服务端已删除',
};
const QUEUE_REASON: Readonly<Record<string, string>> = {
    role_not_allowed: '此角色成绩不可上传', role_identity_mismatch: '角色或等级与服务端不一致',
    product_not_admitted: '当前安装未获上传准入', scoring_policy_unsupported: '服务端不接受此计分策略',
    chart_identity_mismatch: '谱面身份已变化', song_identity_mismatch: '歌曲版本已变化',
    invalid_result_time: '成绩时间不符合服务规则', invalid_result: '成绩格式不符合服务规则',
    result_response_unknown: '提交回执未收到', owner_changed: '账号会话已改变',
    process_interrupted: '上次进程中断', result_not_found: '服务端确认尚无记录', run_id_conflict: '同一局的成绩正文冲突',
};
const LEVEL_BAND_ENDS = [4, 6, 7, 9, 10, 12, 15, 65535];
type Skin = 'button' | 'variant-row';
interface RankMotion extends ClassicMotionLayout { readonly digits: readonly string[] }
type FilterMenu = 'level' | 'tags' | 'category';
type Preferences = Pick<ClassicRoundPort, 'settings' | 'setSpeed' | 'classicOptions' | 'setClassicOptions'>;
type MountNavigation = (parent: Node, viewport: Viewport, compact?: { height: number; left: number }) => void;

function chartLabel(chart: OnlineChart): string {
    return `${chart.keys}KEY · ${DIFFICULTY[chart.difficulty as OnlineDifficulty] ?? '未知难度'}` +
        (chart.rating === undefined ? '' : ` · Lv.${chart.rating}`);
}

function inside(width: number, height: number, [x, y, w, h]: RectData): RectData {
    return [480 - width / 2 + x, 320 - height / 2 + y, w, h];
}

/** Cocos shows account and song state. OnlinePort owns authentication, network requests and authorized image references. */
export class OnlineView {
    private root?: Node;
    private stage!: Node;
    private design!: OnlineCanvas;
    private search?: EditBox;
    private editing = false;
    private searchOpen = false;
    private accountOpen = false;
    private filterMenu?: FilterMenu;
    private filterEditors: EditBox[] = [];
    private tagDraft = new Set<string>();
    private preferenceError = '';
    private render!: () => void;
    private searchOwner?: { route: OnlineRoute; epoch: number; query: OnlineRoute['query'] };
    private catalogOwner?: { viewport: Viewport; route: OnlineRoute; state: OnlineRoute['state']; controls: string };
    private catalogResults?: Node;
    private updateDifficulty?: () => void;
    private textures: Array<{ texture: Texture2D; frame: SpriteFrame }> = [];
    private readonly coverRequests = new Set<() => void>();

    private constructor(private readonly parent: Node, private readonly art: OriginalPage,
        private readonly selectionArt: OriginalPage, private readonly levelArt: OriginalPage,
        private readonly detailView: ClassicDetailView,
        private readonly rankSkin: OriginalPage,
        private readonly rankFooter: OriginalPage,
        private readonly rankMotion: ClassicEffectsArt<RankMotion>,
        private readonly mountNavigation: MountNavigation,
        private readonly preferences?: Preferences,
        private readonly startClassic?: (entry: OnlineClassicEntry) => void) {}

    static async create(parent: Node, mountNavigation: MountNavigation,
        preferences?: Preferences, startClassic?: (entry: OnlineClassicEntry) => void): Promise<OnlineView> {
        const detailView = new ClassicDetailView(parent);
        const [art, selectionArt, levelArt, rankSkin, rankFooter, rankMotion] = await loadPageResources(own => Promise.all([
            own(OriginalPage.open('online-glass/shared'), page => page.close()),
            own(OriginalPage.open('selection'), page => page.close()),
            own(OriginalPage.open('song-level-digits'), page => page.close()),
            own(OriginalPage.open('classic-rank9'), page => page.close()),
            own(OriginalPage.open('classic-result'), page => page.close()),
            own(ClassicEffectsArt.load<RankMotion>('classic-result-motion'), effect => effect.dispose()),
            own(detailView.load(), () => detailView.dispose()),
        ]));
        return new OnlineView(parent, art, selectionArt, levelArt, detailView, rankSkin, rankFooter, rankMotion,
            mountNavigation, preferences, startClassic);
    }

    present(viewport: Viewport, route: OnlineRoute): void {
        const catalog = route.page === 'catalog' ? projectOnlineCatalog(viewport) : undefined;
        const { difficulty, ...filters } = route.query;
        const controls = JSON.stringify(filters);
        const owner = this.catalogOwner;
        if (catalog && !this.filterMenu && !this.accountOpen && owner?.viewport === viewport && owner.route === route &&
            owner.state === route.state && owner.controls === controls) {
            this.searchOwner = { route, epoch: route.state.auth.epoch, query: route.query };
            this.updateDifficulty!();
            this.renderCatalogResults(route, catalog.design);
            return;
        }
        const prior = this.searchOwner;
        const draft = this.search && route.page === 'catalog' && prior?.route === route &&
            prior.epoch === route.state.auth.epoch && prior.query === route.query ? this.search.string : route.query.q;
        this.hide();
        if (route.page === 'closed') return;
        this.render = () => this.present(viewport, route);
        if (route.page !== 'catalog') {
            this.filterMenu = undefined;
            this.accountOpen = false;
        }
        if (route.page === 'signin') this.searchOpen = false;
        if (route.page === 'rank') {
            this.rank(viewport, route);
            return;
        }
        const { canvas } = viewport;
        const { design, scale, x, y } = catalog ?? projectOnline(viewport);
        this.design = design;
        const root = this.art.box(this.parent, 'OnlineRoot', inside(canvas.width, canvas.height, [0, 0, canvas.width, canvas.height]));
        this.root = root;
        root.addComponent(BlockInputEvents);
        if (route.page === 'detail') {
            this.detail(viewport, route, root);
            if (route.variantPage === undefined) return;
        } else {
            this.fill(root, canvas.width, canvas.height, new Color(16, 11, 35));
            const coverScale = Math.max(canvas.width / 960, canvas.height / 640);
            const w = 960 * coverScale, h = 640 * coverScale;
            this.selectionArt.sprite(root, 'OnlineBackground', [480 - w / 2, 320 - h / 2, w, h],
                'NewCommon_2:2');
            if (catalog) {
                const tint = this.art.box(root, 'OnlineCatalogTint',
                    inside(canvas.width, canvas.height, [0, 0, canvas.width, canvas.height]));
                this.fill(tint, canvas.width, canvas.height, new Color(8, 18, 43, 124));
            }
            const navigation = this.art.box(root, 'OnlineNavigation', [0, 0, 960, 640]);
            this.mountNavigation(navigation, viewport, catalog?.navigation);
        }
        const stage = this.art.box(root, 'OnlineStage', [0, 0, 960, 640]);
        this.stage = stage;
        stage.setScale(scale, scale);
        stage.setPosition(x + design.width * scale / 2 - canvas.width / 2, canvas.height / 2 - y - design.height * scale / 2);
        if (route.page === 'signin') this.signin(route);
        else if (route.page === 'history' || route.page === 'outbox') this.records(route);
        else if (catalog) {
            this.catalog(route, draft, catalog.design);
            if (!this.filterMenu && !this.accountOpen) this.catalogOwner = { viewport, route, state: route.state, controls };
        }
        else if (route.page === 'detail') {
            const width = canvas.width / scale, top = design.body[1];
            const height = (canvas.height - y) / scale - top;
            const shade = this.art.box(stage, 'OnlineVariantShade', this.at([-x / scale, top, width, height]));
            this.fill(shade, width, height, new Color(10, 16, 34, 215));
            shade.addComponent(BlockInputEvents);
            this.variants(route);
            return;
        }
        this.header(route, catalog?.design);
        if (this.filterMenu && catalog) this.drawFilters(route, [-x / scale, design.body[1],
            canvas.width / scale, (canvas.height - y) / scale - design.body[1]]);
    }

    /** Android dismisses its credential IME first; the Cocos search editor has the same back order. */
    back(route: OnlineRoute): void {
        if (this.editing) this.search?.blur();
        else if (this.filterEditors.some(editor => editor.isFocused())) this.filterEditors.forEach(editor => editor.blur());
        else if (this.filterMenu) { this.filterMenu = undefined; this.render(); }
        else if (this.accountOpen) { this.accountOpen = false; this.render(); }
        else route.back();
    }

    dispose(): void {
        this.hide();
        this.art.close();
        this.selectionArt.close();
        this.levelArt.close();
        this.rankFooter.close();
        this.rankMotion.dispose();
        this.rankSkin.close();
        this.detailView.dispose();
    }

    hide(): void {
        this.detailView.hide();
        this.clearCatalogResults();
        this.catalogOwner = undefined;
        this.updateDifficulty = undefined;
        this.search?.blur();
        this.search = undefined;
        this.searchOwner = undefined;
        this.editing = false;
        this.filterEditors.forEach(editor => editor.blur());
        this.filterEditors = [];
        this.root?.removeFromParent();
        this.root?.destroy();
        this.root = undefined;
    }

    private clearCatalogResults(): void {
        for (const cancel of this.coverRequests) cancel();
        this.coverRequests.clear();
        this.catalogResults?.removeFromParent();
        this.catalogResults?.destroy();
        this.catalogResults = undefined;
        for (const { frame, texture } of this.textures) {
            frame.destroy();
            texture.destroy();
        }
        this.textures = [];
    }

    private at(rect: RectData): RectData { return inside(this.design.width, this.design.height, rect); }
    private font(phone: number): number { return Math.round(phone * (this.design.height === 1200 ? 1 : 1.3)); }

    private header(route: OnlineRoute, catalog?: OnlineCatalogCanvas): void {
        const stage = this.stage;
        const d = this.design;
        const page = route.page;
        const titles = { signin: '联网登录', catalog: '在线曲库', detail: '歌曲详情', rank: '全球排行',
            history: '在线历史', outbox: '待上传' };
        if (page !== 'closed') {
            const title = this.text(stage, 'OnlineTitle', this.at(d.title), titles[page], this.font(45));
            title.isBold = !!catalog;
        }
        const phase = route.state.auth.phase;
        if (catalog && (phase === 'authenticated' || phase === 'refreshing')) {
            const name = route.state.auth.displayName || route.state.auth.username;
            if (name) this.button(stage, 'OnlineAccountButton', this.at(catalog.account), name + '  ▾', () => {
                this.accountOpen = !this.accountOpen;
                this.render();
            });
            if (this.accountOpen) {
                const [x, y, w, h] = catalog.account;
                const ready = !route.busy && phase === 'authenticated';
                this.button(stage, 'OnlineHistoryEntry', this.at([x, y + h + 8, w, h]), '在线历史',
                    () => route.showRecords('history'), ready && route.state.authenticatedCaps.history === true);
                this.button(stage, 'OnlineOutboxEntry', this.at([x, y + 2 * (h + 8), w, h]), '待上传',
                    () => route.showRecords('outbox'), ready);
                this.button(stage, 'OnlineLogout', this.at([x, y + 3 * (h + 8), w, h]), '退出登录',
                    () => { this.accountOpen = false; void route.logout(); }, ready);
            }
        }
    }

    private signin(route: OnlineRoute): void {
        const rect = this.design.signinPanel;
        const [x, y, w, h] = rect;
        const title = this.font(45);
        this.window('OnlineSigninPanel', rect);
        const phase = route.state.auth.phase;
        const refreshing = phase === 'refreshing';
        const error = route.error ?? route.state.error;
        const message = error?.message ?? (refreshing ? '正在恢复联网会话…' :
            phase === 'signing-in' || route.busy ? '正在打开联网登录…' :
            phase === 'expired' ? '登录已失效，请重新登录' : '登录后查看在线曲库');
        this.text(this.stage, 'OnlineSigninStatus', this.at([x + w * .11, y + h * .18, w * .78, h * .33]),
            message, title, error ? GOLD : INK, true);
        if (!route.busy && !refreshing && phase !== 'signing-in') {
            this.button(this.stage, 'OnlineLogin', this.at([x + w * .335, y + h * .63, w * .33, h * .20]),
                route.canRetry ? '重试' : '登录', route.canRetry ? () => route.retry() : () => void route.login());
        }
    }

    private sourceButton(art: OriginalPage, parent: Node, name: string, rect: RectData, normal: string, pressed: string,
        action: () => void, enabled = true, selected = false): void {
        const sprite = art.sprite(parent, name, rect, selected ? pressed : normal);
        if (!enabled) sprite.color = new Color(145, 157, 180);
        this.press(sprite.node, action, enabled, down => art.setPicture(sprite, down || selected ? pressed : normal));
    }

    private speedWheel(d: OnlineCatalogCanvas): void {
        let speed: ClassicSpeed | undefined;
        try { speed = this.preferences?.settings().speed; }
        catch { this.preferenceError = '读取调速设置失败'; }
        const wheel = speed === undefined ? undefined : this.selectionArt.sprite(this.stage, 'OnlineSpeedWheel',
            this.at(d.speedWheel), 'SelectSong:' + (30 + speed));
        const [x, y, w] = d.speedWheel;
        const status = this.text(this.stage, 'OnlinePreferencesError', this.at([x + w * .03, y + 5, w, this.font(46)]),
            this.preferenceError, this.font(24), GOLD);
        this.sourceButton(this.selectionArt, this.stage, 'OnlineSpeed', this.at(d.speedButton), 'NewCommon_4:62', 'NewCommon_4:63',
            () => {
                if (speed === undefined || !wheel) return;
                try {
                    speed = this.preferences!.setSpeed(speed === 4 ? 1 : (speed + 1) as ClassicSpeed).speed;
                    this.selectionArt.setPicture(wheel, 'SelectSong:' + (30 + speed));
                    this.preferenceError = '';
                }
                catch { this.preferenceError = '保存调速设置失败'; }
                status.string = this.preferenceError;
            }, speed !== undefined);
    }

    private edit(parent: Node, name: string, rect: RectData, value: string, hint: string, numeric = false): EditBox {
        this.skinSprite(parent, name + 'Frame', rect, 'search-normal');
        const input = this.art.box(parent, name, rect);
        // EditBox preloads its own labels if the node is already active.
        input.active = false;
        const editor = input.addComponent(EditBox);
        const [, , w, h] = rect, edge = this.font(14);
        const inner = inside(w, h, [edge, 0, w - 2 * edge, h]);
        const text = editor.textLabel = this.text(input, name + 'Text', inner, '', this.font(26));
        const placeholder = editor.placeholderLabel = this.text(input, name + 'Hint', inner, '', this.font(26), DIM);
        editor.inputMode = numeric ? EditBox.InputMode.NUMERIC : EditBox.InputMode.SINGLE_LINE;
        editor.returnType = EditBox.KeyboardReturnType.SEARCH;
        editor.maxLength = numeric ? 5 : 128;
        editor.placeholder = hint;
        editor.string = value;
        input.active = true;
        // Preloading lays out the engine's top-left labels. Restore the padded, centered bounds.
        for (const label of [text, placeholder]) {
            label.node.getComponent(UITransform)!.setContentSize(inner[2], inner[3]);
            label.node.setPosition(0, 0);
        }
        return editor;
    }

    private catalogToolbar(route: OnlineRoute, draft: string, readable: boolean, d: OnlineCatalogCanvas): void {
        const stage = this.stage;
        const caps = route.state.authenticatedCaps;
        KEYS.forEach((keys, index) => this.button(stage, `OnlineKeys:${keys}`, this.at(d.keys[index]), `${keys}K`,
            () => route.selectKeys(keys), readable && (caps.slots?.some(slot => slot.keys === keys) ?? true),
            route.query.keys === keys));
        const expanded = this.searchOpen || !!route.query.q;
        const editor = this.edit(stage, 'OnlineSearchInput', this.at(expanded ? d.searchExpanded : d.search),
            draft, '搜索歌名、作者或谱师');
        editor.enabled = readable;
        this.search = editor;
        this.searchOwner = { route, epoch: route.state.auth.epoch, query: route.query };
        editor.node.on(EditBox.EventType.EDITING_DID_BEGAN, () => { this.editing = true; });
        editor.node.on(EditBox.EventType.EDITING_DID_ENDED, () => { this.editing = false; });
        const search = () => { editor.blur(); route.filter({ ...route.query, q: editor.string }); };
        editor.node.on(EditBox.EventType.EDITING_RETURN, search);
        if (expanded) {
            this.button(stage, 'OnlineSearch', this.at(d.searchAction), '搜索', search, readable);
            this.button(stage, 'OnlineSearchClose', this.at(d.searchClose), '×', () => {
                this.searchOpen = false;
                this.catalogOwner = undefined;
                editor.string = '';
                if (route.query.q) route.filter({ ...route.query, q: '' });
                else this.render();
            });
        } else this.sourceButton(this.selectionArt, stage, 'OnlineSearchToggle', this.at(d.searchToggle), 'search', 'search', () => {
            if (editor.string.trim()) { search(); return; }
            this.searchOpen = true;
            this.catalogOwner = undefined;
            this.render();
            this.search?.focus();
        }, readable);
        const { ratingMin, ratingMax, tagIds, category } = route.query;
        const hasRange = ratingMin !== undefined || ratingMax !== undefined;
        const captions = [hasRange ? `等级 ${ratingMin ?? 0}–${ratingMax ?? '∞'}` : '等级 ▾',
            tagIds?.length ? `标签 ${tagIds.length} ▾` : '标签 ▾', category ? '联网收藏 ▾' : '分类 ▾'];
        (['level', 'tags', 'category'] as const).forEach((mode, i) => {
            this.button(stage, `OnlineFilter:${mode}`, this.at(d.filters[i]), captions[i], () => {
                this.filterMenu = mode;
                if (mode === 'tags') {
                    this.tagDraft = new Set(route.query.tagIds);
                    if (!route.tags) { route.readTags(); return; }
                }
                this.render();
            }, readable && (mode !== 'tags' || !!caps.tags) && (mode !== 'category' || !!caps.favorites) &&
                (mode !== 'level' || !!caps.rating),
            [hasRange, !!tagIds?.length, !!category][i]);
        });
    }

    private drawFilters(route: OnlineRoute, shadeRect: RectData): void {
        const stage = this.stage, mode = this.filterMenu!;
        const shade = this.art.box(stage, 'OnlineFilterShade', this.at(shadeRect));
        this.fill(shade, shadeRect[2], shadeRect[3], new Color(9, 15, 32, 227));
        shade.addComponent(BlockInputEvents);
        const [x, y, w, h] = this.design.signinPanel;
        this.window('OnlineFilterPanel', [x, y, w, h]);
        this.text(stage, 'OnlineFilterTitle', this.at([x, y + h * .025, w, h * .13]),
            { level: '等级筛选', tags: '标签筛选', category: '歌曲分类' }[mode], this.font(38), GOLD, true);
        const actionY = y + h * .82;
        const action = (name: string, caption: string, index: number, apply: () => void, enabled = true) =>
            this.button(stage, name, this.at([x + w * (.075 + .30 * index), actionY, w * .25, h * .12]), caption, apply, enabled);
        const close = () => { this.filterMenu = undefined; this.render(); };
        const apply = (query: OnlineRoute['query']) => { this.filterMenu = undefined; route.filter(query); this.render(); };
        action('OnlineFilterCancel', '取消', 1, close);
        if (mode === 'category') {
            [undefined, 'favorites' as const].forEach((category, i) => this.button(stage, `OnlineCategory:${i}`, this.at([
                x + w * (.12 + i * .4), y + h * .35, w * .36, h * .17,
            ]), i === 0 ? '全部' : '联网收藏', () => apply({ ...route.query, category }), true, route.query.category === category));
        } else if (mode === 'level') {
            const boxes = [route.query.ratingMin, route.query.ratingMax].map((value, i) => this.edit(stage,
                i ? 'OnlineMaxRating' : 'OnlineMinRating', this.at([x + w * (.11 + i * .4), y + h * .26, w * .37, h * .16]),
                value?.toString() ?? '', i ? '最高等级' : '最低等级', true));
            this.filterEditors = boxes;
            const note = this.text(stage, 'OnlineLevelHelp', this.at([x + w * .08, y + h * .48, w * .84, h * .16]),
                '留空表示该边不限', this.font(28), DIM, true);
            action('OnlineResetLevels', '重置', 0, () => boxes.forEach(box => { box.string = ''; }));
            action('OnlineApplyLevels', '应用筛选', 2, () => {
                const raw = boxes.map(box => box.string.trim());
                const [ratingMin, ratingMax] = raw.map(value => value ? Number(value) : undefined);
                if (raw.some(value => value && (!/^\d+$/.test(value) || Number(value) > 65535)) ||
                    ratingMin !== undefined && ratingMax !== undefined && ratingMin > ratingMax) {
                    note.string = '请输入 0–65535，且最低等级不能大于最高等级';
                    return;
                }
                apply({ ...route.query, ratingMin, ratingMax });
            });
        } else {
            const note = this.text(stage, 'OnlineTagFilterHelp', this.at([x, y + h * .66, w, h * .13]),
                route.loadingTags ? '正在读取标签…' : route.error?.message ?? '', this.font(25), DIM, true);
            if (!route.tags) {
                if (route.canRetry) action('OnlineRetryTags', '重试', 2, () => route.readTags());
                return;
            }
            const items = route.tags;
            const rowH = this.font(62);
            const search = this.edit(stage, 'OnlineTagSearch', this.at([x + w * .07, y + h * .16, w * .86, h * .13]), '', '搜索标签');
            this.filterEditors = [search];
            const [tagX, tagY, tagW, tagH]: RectData = [x + w * .07, y + h * .32, w * .86, h * .33];
            const list = this.scroll(stage, 'OnlineTagList', this.at([tagX, tagY, tagW, tagH]),
                Math.ceil(items.length / 3) * rowH);
            const renderTags = () => {
                const content = list.content!;
                for (const child of [...content.children]) { child.removeFromParent(); child.destroy(); }
                const cellW = (tagW - this.font(18)) / 3;
                const query = search.string.normalize('NFKC').trim().toLowerCase();
                const filtered = items.filter(({ label }) => label.normalize('NFKC').toLowerCase().includes(query));
                content.getComponent(UITransform)!.height = Math.max(tagH, Math.ceil(filtered.length / 3) * rowH);
                filtered.forEach(({ id, label }, i) => {
                    const row = this.row(content, `TagRow:${id}`, Math.floor(i / 3), tagW, rowH);
                    const rect = inside(tagW, rowH, [(i % 3) * cellW, 0, cellW - this.font(8), rowH - this.font(6)]);
                    this.button(row, `OnlineTag:${id}`, rect, label, () => {
                        if (this.tagDraft.has(id)) this.tagDraft.delete(id);
                        else if (this.tagDraft.size < 20) this.tagDraft.add(id);
                        renderTags();
                    }, true, this.tagDraft.has(id));
                });
                note.string = `同时满足所选标签 · 已选 ${this.tagDraft.size}/20`;
            };
            renderTags();
            search.node.on(EditBox.EventType.TEXT_CHANGED, () => { list.scrollToTop(0); renderTags(); });
            action('OnlineResetTags', '清空选择', 0, () => { this.tagDraft.clear(); renderTags(); });
            action('OnlineApplyTags', '应用筛选', 2, () => apply({ ...route.query, tagIds: Array.from(this.tagDraft) }));
        }
    }

    private catalogPagination(d: OnlineCatalogCanvas, offset: number, total: number, limit: number, hasMore: boolean,
        jump: (offset: number) => void, enabled: boolean, parent: Node): void {
        const [x, , w] = d.catalogList;
        const [, y, , h] = d.refresh;
        const center = x + w / 2, arrow = h * 1.08;
        const labelW = this.font(370);
        this.text(parent, 'OnlineCatalogPage', this.at([center - labelW / 2, y, labelW, h]),
            `第 ${Math.floor(offset / limit) + 1}/${Math.max(1, Math.ceil(total / limit))} 页 · 共 ${total} 首`, this.font(28), INK, true);
        this.sourceButton(this.selectionArt, parent, 'OnlineCatalogPrevious', this.at([center - labelW / 2 - arrow, y, arrow, h]),
            'prev', 'prev', () => jump(offset - limit), enabled && offset > 0);
        this.sourceButton(this.selectionArt, parent, 'OnlineCatalogNext', this.at([center + labelW / 2, y, arrow, h]),
            'next', 'next', () => jump(offset + limit), enabled && hasMore);
    }

    private songLevel(row: Node, badge: RectData, rating?: number): void {
        this.selectionArt.sprite(row, 'OnlineLevelBadge', badge, 'SelectSong:3');
        const [x, y, w, h] = badge;
        if (rating === undefined || !Number.isInteger(rating) || rating < 1 || rating > 65535) {
            this.text(row, 'OnlineSongChart', badge, '—', Math.round(h * .53), DIM, true);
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
            this.levelArt.sprite(row, `OnlineLevelDigit:${i}`, [start + step * i, glyphY, glyphW, glyphH],
                `${band}:${digits[i]}`);
        }
    }

    private catalog(route: OnlineRoute, draft: string, d: OnlineCatalogCanvas): void {
        const stage = this.stage;
        const readable = route.state.auth.phase === 'authenticated';
        for (const [name, rect, color] of [
            ['OnlineToolbarRule', d.toolbarRule, new Color(136, 184, 235, 75)],
            ['OnlinePaginationShelf', d.footerShelf, new Color(10, 20, 44, 160)],
        ] as const) this.fill(this.art.box(stage, name, this.at(rect)), rect[2], rect[3], color);
        this.selectionArt.sprite(stage, 'OnlineSidebarRail', this.at(d.rail), 'NewCommon_2:13');
        this.speedWheel(d);
        this.catalogToolbar(route, draft, readable, d);
        const buttons = ONLINE_DIFFICULTIES.map((difficulty, index) => {
            const enabled = readable && route.supportsSlot(route.query.keys, difficulty);
            const rect = this.at(d.difficulties[index]);
            const button = this.selectionArt.sprite(stage, `OnlineDifficulty:${difficulty}`, rect, 'NewCommon_2:8');
            if (!enabled) button.color = new Color(145, 157, 180);
            const label = this.text(stage, `OnlineDifficultyCaption:${difficulty}`, rect, difficulty.toUpperCase(),
                this.font(38), INK, true);
            const paint = (down = false) => {
                const selected = route.query.difficulty === difficulty;
                this.selectionArt.setPicture(button, down || selected ? 'NewCommon_1:0' : 'NewCommon_2:8');
                label.color = selected ? GOLD : enabled ? INK : DIM;
            };
            this.press(button.node, () => route.filter({ ...route.query, difficulty }), enabled, paint);
            return paint;
        });
        this.updateDifficulty = () => buttons.forEach(paint => paint());
        this.updateDifficulty();
        this.renderCatalogResults(route, d);
    }

    private renderCatalogResults(route: OnlineRoute, d: OnlineCatalogCanvas): void {
        this.clearCatalogResults();
        const stage = this.art.box(this.stage, 'OnlineCatalogResults', [0, 0, 960, 640]);
        this.catalogResults = stage;
        const snapshot = route.catalog;
        const readable = route.state.auth.phase === 'authenticated';
        this.button(stage, 'OnlineRefresh', this.at(d.refresh), '刷新', () => route.refreshCatalog(), readable && !route.busy);
        this.status(route, d.catalogStatus, snapshot?.total === 0 ? route.query.category === 'favorites' ? '此分类下暂无联网收藏' : '当前筛选暂无歌曲' : '',
            snapshot?.items.length ? undefined : d.catalogList, stage);
        if (!snapshot?.items.length) {
            this.catalogPagination(d, 0, 0, 1, false, () => {}, false, stage);
            return;
        }

        const [, , listWidth, h] = d.catalogList;
        const w = listWidth - this.font(22);
        const list = this.scroll(stage, 'OnlineCatalogList', this.at(d.catalogList), snapshot.items.length * d.rowHeight);
        const availableCovers = new Map<number, () => () => void>();
        const activeCovers = new Map<number, () => void>();
        const pitch = d.rowHeight, cellHeight = pitch - d.rowGap;
        const iconH = cellHeight * .64, iconW = cellHeight * 1.52;
        const coverX = cellHeight * .68;
        const xTitle = coverX + iconW + this.font(19);
        snapshot.items.forEach((song, index) => {
            const row = this.row(list.content!, `OnlineSong:${song.songId}`, index, w, pitch, cellHeight);
            const local = (r: RectData) => inside(w, cellHeight, r);
            const selected = song.songId === route.selectedSongId;
            const normal = 'NewCommon_2:14', pressed = 'NewCommon_1:3';
            const sprite = this.selectionArt.sprite(row, 'OnlineSongCell', local([0, 0, w, cellHeight]), selected ? pressed : normal);
            // Only the middle of the source strip stretches. Its two ends scale with row height.
            const stretch = (frame: string) => {
                this.selectionArt.setPicture(sprite, frame);
                sprite.spriteFrame!.insetLeft = 122;
                sprite.spriteFrame!.insetRight = 259;
            };
            const scale = cellHeight / 135;
            sprite.type = Sprite.Type.SLICED;
            sprite.node.getComponent(UITransform)!.setContentSize(w / scale, 135);
            sprite.node.setScale(scale, scale, 1);
            stretch(selected ? pressed : normal);
            const box = local([coverX, (cellHeight - iconH) / 2, iconW, iconH]);
            this.coverPlaceholder(row, 'OnlineRowCover', box, false);
            this.selectionArt.sprite(row, 'OnlineCoverEdge', local([
                coverX - 3, (cellHeight - iconH) / 2 - 3, iconW + 6, iconH + 6,
            ]), 'NewCommon_4:51');
            const coverKey = song.coverKey;
            if (coverKey) availableCovers.set(index, () =>
                this.requestCover(route, coverKey, result => {
                    activeCovers.delete(index);
                    availableCovers.delete(index);
                    if ('error' in result) this.coverFailed(row, 'OnlineRowCover', result.error);
                    else this.loadCover(row, 'OnlineRowCover', box, result.cover);
                }));
            const badgeW = cellHeight * 1.13, badgeX = w - badgeW - cellHeight * .30;
            const infoW = badgeX - xTitle - cellHeight * .69;
            const title = this.text(row, `OnlineSongTitle:${song.songId}`, local([xTitle, cellHeight * .12, infoW, cellHeight * .40]),
                song.title, Math.round(cellHeight * .285));
            title.isBold = true;
            this.text(row, 'OnlineSongArtist', local([xTitle, cellHeight * .52, infoW, cellHeight * .32]),
                [song.artist || '作者未填写', song.selection.creator && '谱面 ' + song.selection.creator,
                    song.chartCount && song.chartCount > 1 && song.chartCount + ' 份'].filter(Boolean).join(' · '),
                Math.round(cellHeight * .188), DIM);
            if (song.favorite) this.text(row, 'OnlineFavoriteMark', local([badgeX - cellHeight * .65, 0, cellHeight * .38, cellHeight]),
                '★', this.font(37), GOLD, true);
            this.songLevel(row, local([badgeX, cellHeight * .27, badgeW, cellHeight * .46]), song.selection.rating);
            this.press(row, () => route.select(song), readable && !route.loadingTags,
                down => stretch(down || selected ? pressed : normal));
        });
        const visible = () => {
            if (this.catalogResults !== stage || route.page !== 'catalog' || route.catalog !== snapshot) return;
            const scroll = Math.max(0, list.getScrollOffset().y);
            route.listScroll = scroll;
            const first = Math.floor(scroll / pitch), last = Math.min(Math.ceil((scroll + h) / pitch), snapshot.items.length);
            for (const [index, cancel] of activeCovers) {
                if (index >= first && index < last) continue;
                cancel();
                activeCovers.delete(index);
            }
            if (!readable || route.busy) return;
            for (let i = first; i < last; ++i) {
                const request = availableCovers.get(i);
                if (request && !activeCovers.has(i)) activeCovers.set(i, request());
            }
        };
        list.scrollToOffset(new Vec2(0, route.listScroll), 0);
        visible();
        list.node.on(ScrollView.EventType.SCROLLING, visible);
        this.catalogPagination(d, snapshot.offset, snapshot.total, snapshot.limit, snapshot.hasMore,
            offset => route.catalogPage(offset), !route.busy && readable, stage);
    }

    private detail(viewport: Viewport, route: OnlineRoute, parent: Node): void {
        const detail = route.detail!;
        const { song, selection: chart } = detail;
        const coverKey = song.coverKey;
        let options: ClassicEffectOptions | undefined;
        let optionsError: string | undefined;
        try { options = this.preferences?.classicOptions(); }
        catch { optionsError = '读取特殊效果设置失败'; }
        this.detailView.present(viewport, {
            title: song.title,
            artist: song.artist,
            keys: chart.keys,
            difficulty: DIFFICULTY[chart.difficulty as OnlineDifficulty],
            durationUs: chart.durationMs === undefined ? undefined : chart.durationMs * 1_000,
            noteCount: chart.noteCount,
            rating: chart.rating,
            officialRating: /^official-table:[1-9][0-9]{0,9}$/.test(chart.ratingSource ?? ''),
            history: { creator: chart.creator },
            cover: coverKey ? accept => route.requestCover(coverKey, result => {
                if ('error' in result) accept({ error: result.error.code === 'asset_not_found' ?
                    '服务器曲绘不可用' : '题图读取失败' });
                else accept({ url: result.cover });
            }) : undefined,
            favorite: route.state.authenticatedCaps.favorites ? {
                selected: !!song.favorite,
                action: route.busy ? undefined : () => route.toggleFavorite(),
            } : undefined,
            variants: { count: detail.charts.length, action: route.busy ? undefined : () => route.chooseVariant(0) },
            status: route.error?.message ?? (route.canStartClassic ? '' :
                ['mx', 'sp'].includes(chart.difficulty) ? 'MX/SP 暂不支持演奏，可继续浏览和查看排行榜' :
                '当前会话、键型或格式暂不支持开局'),
        }, {
            current: () => route.page === 'detail' && route.detail === detail && route.variantPage === undefined,
            start: this.startClassic && route.canStartClassic ? () => {
                const entry = route.freezeClassicEntry();
                if (entry) this.startClassic!(entry);
            } : undefined,
            back: () => this.back(route),
            history: route.state.authenticatedCaps.rank && route.state.auth.phase === 'authenticated' ?
                () => route.showRank() : undefined,
            readOptions: () => options,
            optionsError: () => optionsError,
            options: next => {
                try {
                    options = this.preferences!.setClassicOptions(next);
                    optionsError = undefined;
                } catch { optionsError = '保存特殊效果设置失败'; }
            },
        }, parent);
    }

    private variants(route: OnlineRoute): void {
        const d = this.design;
        const { charts, selection } = route.detail!;
        const page = route.variantPage!;
        const offset = page * VARIANT_LIMIT;
        const modal = this.art.box(this.stage, 'OnlineVariantModal', this.at([0, 0, d.width, d.height]));
        this.skinSprite(modal, 'OnlineVariantPanel', this.at(d.variantPanel), 'modal');
        this.text(modal, 'OnlineVariantTitle', this.at(d.variantTitle), '选择谱面', this.font(38), INK, true);
        const entries = charts.slice(offset, offset + VARIANT_LIMIT);
        const [, , listWidth] = d.variantList;
        const w = listWidth - this.font(22);
        const pitch = d.variantRowHeight;
        const list = this.scroll(modal, 'OnlineVariantList', this.at(d.variantList), entries.length * pitch);
        entries.forEach((chart, index) => {
            const row = this.row(list.content!, `OnlineVariant:${chart.chartId}`, index, w, pitch);
            const caption = (chart.isDefault ? '默认 · ' : '') + chartLabel(chart) + (chart.creator ? ` · ${chart.creator}` : '');
            this.button(row, `OnlinePick:${chart.chartId}`, inside(w, pitch, [0, 0, w, pitch - this.font(9)]),
                caption, () => route.selectVariant(chart), true, samePartition(chart, selection), 'variant-row');
        });
        const [fx, , fw] = d.variantList;
        const [, fy, , fh] = d.footer;
        this.pagination('OnlineVariant', [fx, fy, fw, fh], offset, charts.length, VARIANT_LIMIT,
            offset + VARIANT_LIMIT < charts.length, next => route.chooseVariant(next / VARIANT_LIMIT), true, modal);
    }

    private records(route: OnlineRoute): void {
        const history = route.page === 'history';
        const snapshot = history ? route.history : route.outbox;
        const items = snapshot?.items ?? [];
        const [x, y, width] = this.design.body;
        const [, footerY, , footerHeight] = this.design.footer;
        const pad = this.font(24), toolbar = this.font(62), top = y + pad;
        const bodyX = x + pad, bodyWidth = width - pad * 2;
        const rowY = top + toolbar * 2 + pad;
        const tabWidth = Math.min(bodyWidth / 5, this.font(260));
        const authenticated = route.state.auth.phase === 'authenticated';
        const ready = authenticated && !route.busy;
        this.window('OnlineRecordsPanel', this.design.body);
        this.button(this.stage, 'OnlineRecordsHistoryTab', this.at([bodyX, top, tabWidth, toolbar]), '在线历史',
            () => route.showRecords('history'), authenticated && route.state.authenticatedCaps.history === true, history);
        this.button(this.stage, 'OnlineRecordsOutboxTab', this.at([bodyX + tabWidth + pad / 2, top, tabWidth, toolbar]), '待上传',
            () => route.showRecords('outbox'), authenticated, !history);
        this.button(this.stage, 'OnlineRecordsRefresh', this.at([bodyX + bodyWidth - tabWidth, top, tabWidth, toolbar]),
            '刷新', () => route.refreshRecords(), ready);
        const message = !snapshot || items.length ? route.recordsNotice :
            route.recordsNotice || (history ? '暂无在线成绩' : '当前账号没有待上传成绩');
        this.status(route, [bodyX, top + toolbar, bodyWidth, toolbar], message);

        const pitch = this.font(108);
        const list = this.scroll(this.stage, 'OnlineRecordsList',
            this.at([bodyX, rowY, bodyWidth, footerY - rowY - pad / 2]), items.length * pitch);
        for (const [index, item] of items.entries()) {
            const row = this.row(list.content!, 'OnlineRecord:' + item.runId, index, bodyWidth, pitch);
            const pending = 'state' in item ? item : undefined;
            const name = 'title' in item ? item.title : '曲目 ' + item.songId.slice(0, 8);
            const box = (left: number, top: number, width: number, height: number) => inside(bodyWidth, pitch,
                [bodyWidth * left, top * pitch, bodyWidth * width, height * pitch]);
            this.skinSprite(row, 'OnlineRecordBackground', box(0, .04, .987, .9), 'variant-row-normal');
            this.text(row, 'OnlineRecordTitle', box(.02, .08, .38, .39), name, this.font(31));
            this.text(row, 'OnlineRecordPlayedAt', box(.02, .51, .38, .34), rankTime(Date.parse(item.playedAt)), this.font(23), DIM);
            const outcome = item.outcome === 'completed' ? '完成' : item.outcome === 'failed' ? '失败' : '退出';
            const difficulty = DIFFICULTY[item.difficulty as OnlineDifficulty] ?? item.difficulty;
            this.text(row, 'OnlineRecordChart', box(.40, .16, .20, .26), `${item.keys}K · ${difficulty} · ${outcome}`, this.font(24), DIM);
            this.text(row, 'OnlineRecordScore', box(.40, .47, .20, .35), String(item.score), this.font(35), GOLD);
            if (pending) {
                this.text(row, 'OnlineRecordState', box(.60, .13, .22, .30), QUEUE_LABEL[pending.state], this.font(26));
                const knownReason = QUEUE_REASON[pending.errorCode];
                const reason = typeof knownReason === 'string' ? knownReason : pending.errorCode;
                this.text(row, 'OnlineRecordReason', box(.60, .49, .23, .29),
                    reason || `上传尝试 ${pending.attempts} 次`, this.font(22), DIM);
                if (pending.canRetry) this.button(row, 'OnlineRecordRetry:' + item.runId, box(.85, .22, .117, .53),
                    pending.state === 'unknown' ? '核对并重试' : '上传', () => route.retryQueued(pending), ready);
            }
        }
        const footer = this.design.footer;
        if (history) {
            const page = route.history;
            this.pagination('OnlineHistory', footer, page?.offset ?? 0, page?.total ?? 0, RECORDS_LIMIT,
                !!page && page.offset + page.limit < page.total, offset => route.historyPage(offset), ready && !!page);
        } else {
            const buttonWidth = Math.min(tabWidth, bodyWidth / 5);
            this.button(this.stage, 'OnlineOutboxPrevious', this.at([bodyX, footerY, buttonWidth, footerHeight]), '上页',
                () => route.stepOutbox(false), ready && route.outboxPageNumber > 1);
            this.text(this.stage, 'OnlineOutboxPage', this.at([bodyX + buttonWidth, footerY, bodyWidth - 2 * buttonWidth, footerHeight]),
                `第 ${route.outboxPageNumber} 页`, this.font(29), INK, true);
            this.button(this.stage, 'OnlineOutboxNext', this.at([bodyX + bodyWidth - buttonWidth, footerY, buttonWidth, footerHeight]),
                '下页', () => route.stepOutbox(true), ready && route.outbox?.hasMore === true);
        }
    }

    private rank(viewport: Viewport, route: OnlineRoute): void {
        const detail = route.detail!;
        const snapshot = route.rank;
        const { rankMotion: motion } = this;
        const refreshing = route.state.auth.phase === 'refreshing';
        const coverKey = detail.song.coverKey;
        this.root = mountRankPage(this.selectionArt, this.rankSkin, digit => motion.frame(motion.model.digits[digit]),
            this.rankFooter, this.parent, viewport, {
            prefix: 'OnlineRank', title: '全球排行', song: detail.song.title, artist: detail.song.artist, keys: detail.selection.keys,
            difficulty: DIFFICULTY[detail.selection.difficulty as OnlineDifficulty] ?? detail.selection.difficulty,
            cover: coverKey ? accept => route.requestCover(coverKey, result => { if ('cover' in result) accept(result.cover); }) : undefined,
            summary: refreshing ? '正在恢复联网会话…' : route.busy ? '正在读取全球排行…' : '',
            error: route.error?.message, empty: !route.busy && snapshot?.total === 0 ? '此谱面暂无全球排行成绩' : undefined,
            controls: [
                { id: 'OnlineRankGlobal', label: '全球排行', selected: true },
                { id: 'OnlineRankRefresh', label: '刷新排行',
                    action: route.busy || refreshing ? undefined : () => route.refreshRank() },
            ],
            retry: route.canRetry ? () => route.retry() : undefined,
            rows: snapshot?.items.map(entry => ({ id: entry.rank, name: entry.displayName, score: entry.score,
                rank: entry.rank, status: entry.roleName ?? '', time: entry.playedAt ? rankTime(Date.parse(entry.playedAt)) : '—',
            })) ?? [],
            back: () => this.back(route),
            scroll: route.rankScroll,
            onScroll: offset => { if (route.page === 'rank') route.rankScroll = offset; },
            more: () => { route.nextRankPage(); },
        });
    }

    private status(route: OnlineRoute, rect: RectData, empty: string, body?: RectData, parent = this.stage): void {
        const message = route.error?.message ?? (route.state.auth.phase === 'refreshing' ? '正在恢复联网会话…' :
            route.busy ? '正在读取…' : [route.notice && route.page === 'catalog' ? route.notice : '', empty].filter(Boolean).join(' · '));
        if (!message) return;
        if (body) {
            const [bx, by, bw, bh] = body;
            const h = this.font(54), y = by + (bh - h) / 2;
            this.text(parent, 'OnlineStatus', this.at([bx + 22, y, bw - 44, h]),
                message, this.font(34), route.error ? GOLD : DIM, true);
            const retryW = this.font(166);
            if (route.canRetry) this.button(parent, 'OnlineRetry', this.at([bx + (bw - retryW) / 2, y + h + 8, retryW, h]),
                '重试', () => route.retry());
            return;
        }
        const [x, y, w, h] = rect;
        const retryW = this.font(166);
        const statusW = route.canRetry ? w - retryW - 16 : w;
        this.text(parent, 'OnlineStatus', this.at([x + 12, y, statusW - 24, h]),
            message, this.font(27), route.error ? GOLD : DIM);
        if (route.canRetry) this.button(parent, 'OnlineRetry', this.at([x + w - retryW, y + 4, retryW, h - 8]),
            '重试', () => route.retry());
    }

    private pagination(name: string, [x, y, w, h]: RectData, offset: number, total: number, limit: number, hasMore: boolean,
        jump: (offset: number) => void, enabled: boolean, parent = this.stage): void {
        const width = Math.min(w * .22, this.font(186));
        this.button(parent, `${name}Previous`, this.at([x, y, width, h]), '上页', () => jump(offset - limit), enabled && offset > 0);
        this.text(parent, `${name}Page`, this.at([x + width + 20, y, w - 2 * width - 40, h]),
            `第 ${Math.floor(offset / limit) + 1}/${Math.max(1, Math.ceil(total / limit))} 页 · 共 ${total} 条`, this.font(29), INK, true);
        this.button(parent, `${name}Next`, this.at([x + w - width, y, width, h]), '下页',
            () => jump(offset + limit), enabled && hasMore);
    }

    private requestCover(route: OnlineRoute, key: string, accept: (result: OnlineCover | { error: OnlineFailure }) => void): () => void {
        const owner = this.root;
        const stop = route.requestCover(key, result => {
            this.coverRequests.delete(cancel);
            if (this.root === owner) accept(result);
        });
        const cancel = () => {
            this.coverRequests.delete(cancel);
            stop();
        };
        this.coverRequests.add(cancel);
        return cancel;
    }

    private coverFailed(parent: Node, name: string, error?: OnlineFailure): void {
        parent.getChildByName(name + 'Status')!.getComponent(Label)!.string =
            error?.code === 'asset_not_found' ? '服务器曲绘不可用' : '曲绘读取失败';
        this.setSkin(parent.getChildByName(name + 'Placeholder')!.getComponent(Sprite)!, 'icon-warning');
    }

    private coverPlaceholder(parent: Node, name: string, rect: RectData, pending: boolean): void {
        this.skinSprite(parent, name + 'Frame', rect, 'cover-slot');
        const [x, y, w, h] = rect;
        const icon = Math.min(w, h) * .54;
        this.skinSprite(parent, name + 'Placeholder', [x + (w - icon) / 2, y + .43 * h - icon / 2, icon, icon],
            pending ? 'icon-spinner' : 'icon-cover');
        const label = this.text(parent, name + 'Status', [x, y + h * .61, w, h * .26],
            pending ? '曲绘读取中' : '暂无曲绘', this.font(13), DIM, true);
        label.node.active = false;
    }

    private loadCover(parent: Node, name: string, rect: RectData, url: string): void {
        const owner = this.catalogResults;
        const label = parent.getChildByName(name + 'Status')!.getComponent(Label)!;
        const placeholder = parent.getChildByName(name + 'Placeholder')!.getComponent(Sprite)!;
        assetManager.loadRemote<ImageAsset>(url, { cacheAsset: false }, (error, image) => {
            if (this.catalogResults !== owner) return;
            if (error) {
                this.coverFailed(parent, name);
                return;
            }
            const texture = new Texture2D();
            texture.image = image;
            const [, , width, height] = rect;
            const w = Math.min(image.width, image.height * width / height);
            const h = Math.min(image.height, image.width * height / width);
            const frame = new SpriteFrame();
            frame.reset({ texture, rect: new Rect((image.width - w) / 2, (image.height - h) / 2, w, h) });
            const sprite = this.art.box(parent, name, rect).addComponent(Sprite);
            sprite.sizeMode = Sprite.SizeMode.CUSTOM;
            sprite.spriteFrame = frame;
            label.node.active = false;
            placeholder.node.active = false;
            this.textures.push({ texture, frame });
        });
    }

    private scroll(parent: Node, name: string, rect: RectData, contentHeight: number): ScrollView {
        const [x, y, width, height] = rect;
        const node = this.art.box(parent, name, rect);
        node.addComponent(Mask).type = Mask.Type.GRAPHICS_RECT;
        const scroll = node.addComponent(ScrollView);
        scroll.horizontal = false;
        scroll.elastic = false;
        const content = this.art.box(node, 'OnlineScrollContent', [0, 0, width, Math.max(height, contentHeight)]);
        content.getComponent(UITransform)!.setAnchorPoint(0, 1);
        content.setPosition(-width / 2, height / 2);
        scroll.content = content;
        if (contentHeight > height) {
            const trackW = this.font(13), trackX = x + width - trackW - 2;
            const thumbH = Math.max(this.font(52), height * height / contentHeight);
            const track = this.skinSprite(parent, name + 'ScrollTrack', [trackX, y, trackW, height], 'scroll-track');
            const thumb = this.skinSprite(parent, name + 'ScrollThumb', [trackX, y, trackW, thumbH], 'scroll-thumb');
            const update = () => {
                const ratio = Math.min(1, Math.max(0, scroll.getScrollOffset().y / (contentHeight - height)));
                thumb.node.setPosition(track.node.position.x, track.node.position.y + (height - thumbH) * (.5 - ratio));
            };
            node.on(ScrollView.EventType.SCROLLING, update);
            update();
        }
        return scroll;
    }

    private row(parent: Node, name: string, index: number, width: number, pitch: number, height = pitch): Node {
        return this.art.box(parent, name, [480, 320 + index * pitch, width, height]);
    }

    private window(name: string, rect: RectData): void {
        this.skinSprite(this.stage, name, this.at(rect), 'window');
    }

    private skinSprite(parent: Node, name: string, rect: RectData, key: string): Sprite {
        const sprite = this.art.sprite(parent, name, rect, key);
        this.setSkin(sprite, key);
        return sprite;
    }

    private setSkin(sprite: Sprite, key: string): void {
        this.art.setPicture(sprite, key);
        const [left, top, right, bottom] = this.art.rect('Slice', key);
        if (!left && !top && !right && !bottom) return;
        const frame = sprite.spriteFrame!;
        frame.insetLeft = left;
        frame.insetTop = top;
        frame.insetRight = right;
        frame.insetBottom = bottom;
        sprite.type = Sprite.Type.SLICED;
    }

    private fill(node: Node, w: number, h: number, color: Color): void {
        const graphics = node.addComponent(Graphics);
        graphics.fillColor = color;
        graphics.rect(-w / 2, -h / 2, w, h);
        graphics.fill();
    }

    private text(parent: Node, name: string, rect: RectData, value: string, size: number, tint = INK, centered = false): Label {
        const label = this.art.caption(parent, name, rect, value, size);
        label.color = tint;
        label.horizontalAlign = centered ? Label.HorizontalAlign.CENTER : Label.HorizontalAlign.LEFT;
        return label;
    }

    private button(parent: Node, name: string, rect: RectData, title: string, action: () => void,
        enabled = true, selected = false, skin: Skin = 'button'): void {
        const normal = !enabled ? 'disabled' : selected ? 'selected' : 'normal';
        const pressed = selected ? 'selected-pressed' : 'pressed';
        const sprite = this.skinSprite(parent, name, rect, skin + '-' + normal);
        this.text(parent, `${name}Caption`, rect, title, this.font(32), enabled ? INK : DIM, true);
        this.press(sprite.node, action, enabled, down => this.setSkin(sprite, skin + '-' + (down ? pressed : normal)));
    }

    private press(node: Node, action: () => void, enabled: boolean, skin: (pressed: boolean) => void): void {
        const button = node.addComponent(Button);
        button.interactable = enabled;
        button.transition = Button.Transition.NONE;
        if (!enabled) return;
        node.on(Node.EventType.TOUCH_START, () => skin(true));
        node.on(Node.EventType.TOUCH_END, () => skin(false));
        node.on(Node.EventType.TOUCH_CANCEL, () => skin(false));
        node.on(Button.EventType.CLICK, action);
    }
}
