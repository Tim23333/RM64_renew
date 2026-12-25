import {
    _decorator, assetManager, Button, Color, Component, Graphics, ImageAsset, isValid,
    Label, Layers, Mask, native, Node, Rect, ScrollView, Sprite, SpriteFrame, Texture2D, UITransform, Vec2, view,
} from 'cc';
import { DEBUG } from 'cc/env';
import { loadPageResources, OriginalPage } from './OriginalPage';
import type { RectData } from './OriginalPage';
import { createViewport, NO_INSETS } from '../shell/ShellLayout';
import type { Viewport } from '../shell/ShellLayout';
import { ClassicEntryView } from './pages/classic-entry-view';
import type { EntryRole } from './pages/round-session';
import { PapaRibbon } from './PapaRibbon';
import { PapaEffects, papaResultStars } from './PapaEffects';
import type { PapaHitFeedback } from './PapaEffects';
import { ClassicEffectsArt } from './pages/classic-effects';
import type { ClassicMotionLayout } from './pages/classic-effects';
import { papaRecordMessage, papaResultPresentation } from './PapaResultPresentation';
import type { PapaRecordState, PapaResult as Result } from './PapaResultPresentation';

const { ccclass } = _decorator;
const java = 'com/cocos/game/Rm64Papa';
const importer = 'com/cocos/game/Rm64LibraryImport';
const levels = ['简单', '普通', '困难'];
const CATALOG_DIFFICULTIES = ['简单', '一般', '困难'];
const CATALOG_DIFFICULTY_COLORS = [new Color(120,236,27), new Color(255,210,0), new Color(240,0,34)];
const LEVEL_BAND_ENDS = [4, 6, 7, 9, 10, 12, 15, 65535];
const ROW_HEIGHT = 139;
const GOLD = new Color(255, 215, 144);
const RESULT_DIGITS = [28, 29, 30, 31, 32, 33, 34, 48, 35, 36] as const;
const FEEDBACK_FRAMES = [50, 54, 51, 53] as const;
const LINK_FRAMES = [17, 122, 119, 120] as const;
const LINK_UV = [0,0, 0,1, 1,0, 0,1, 1,1, 1,0] as const;

type Chart = {
    id: string;
    title: string;
    artist: string;
    difficulty: number;
    rating: number;
    cover?: string;
    available: boolean;
};

type Detail = {
    seconds: number;
    notes: number;
    judgements: number;
    history: { runs: number; best: number | null };
};

type PapaCall = (owner: string, method: string, signature: string, ...args: (boolean | number | string)[]) => unknown;

type Frame = {
    phase: number;
    stage: number;
    score: number;
    life: number;
    combo: number;
    stars: number;
    countdown: number;
    withdraw: number;
    round: string;
    updated: number;
    offsetMs: number;
    feedback: Feedback[];
    events: [type: number, a: number, b: number, c: number][];
    entry?: { role: EntryRole; items: [] };
    notice?: number;
    recordState?: PapaRecordState;
    restartRecordState?: Frame['recordState'];
    result?: Result;
    hud: { life: number; capacity: number; score: number; stars: number; starPoints: number; progress?: number };
};

type Placement = { mode: number; frame: number; x: number; y: number; scale: number;
    alpha: number; rotation: number; pivotX: number; pivotY: number };
type Mesh = { mode: number; frame: number; vertices: number[] };
type Note = { id: number; kind: number; head: Placement; approach?: Placement; arrow?: Placement;
    outer?: Placement; body?: Mesh; secondary?: Mesh; link?: { alpha: number; x: number; y: number;
        scale: number; vertices: number[] } };
type Feedback = PapaHitFeedback & { raw: number; grade: number; comboBefore: number };
type FeedbackActor = { grade: Feedback; at: number; label: Sprite; digits: Sprite[] };
type NoteActors = { root: Node; head?: Sprite; marker?: Sprite; arrow?: Sprite; outer?: Sprite;
    body?: PapaRibbon; secondary?: PapaRibbon; link?: PapaRibbon };
type Opening =
    | { kind: 'items'; role: EntryRole }
    | { kind: 'role'; mask: Node; actor: Node; motion: 'in' | 'hold' | 'out'; elapsed: number };

@ccclass('Rm64PapaVerification')
export class PapaVerification extends Component {
    exitToModes?: () => void;
    fromSharedModes = false;
    viewport?: () => Viewport;
    private readonly call: PapaCall = (owner, method, signature, ...args) =>
        native.reflection.callStaticMethod(owner, method, signature, ...args);
    private page!: Node;
    private noteLayer!: Node;
    private noteSprites = new Map<number, NoteActors>();
    private feedbackLayer!: Node;
    private feedbackSprites = new Map<number, FeedbackActor>();
    private hud!: Label;
    private lifeCells: Sprite[] = [];
    private starCells: Sprite[] = [];
    private middle!: Label;
    private running = false;
    private automatic = false;
    private elapsed = 0;
    private cadence = 0;
    private frame!: Frame;
    private pausePage?: Node;
    private offsetLabel?: Label;
    private offsetError?: Label;
    private charts: Chart[] = [];
    private selected!: Chart;
    private listOffset = 0;
    private layout!: OriginalPage;
    private source!: OriginalPage;
    private levelArt?: OriginalPage;
    private effectArt?: ClassicEffectsArt<ClassicMotionLayout>;
    private effects?: PapaEffects;
    private resultMotion?: { paint: (ageUs: number) => void; ageUs: number };
    private entry?: ClassicEntryView;
    private menuExtra = 0;
    private menuHome: RectData = [0, 0, 86, 89];
    private menuHeader: RectData = [0, 0, 960, 96];
    private catalogMotion?: { ageUs: number; clips: { paint: (ageUs: number) => void }[] };
    private importLabel?: Label;
    private pendingStart?: { automatic: boolean; drawn: boolean; previousRound?: string };
    private opening?: Opening;
    private restartRequested = false;
    private backAction?: () => void;
    private resultOverlay?: Node;

    private stopped = false;

    async start(): Promise<void> {
        this.reset('', () => this.returnToModes());
        try {
            const entry = this.entry = new ClassicEntryView(this.node);
            const [layout, source, effects, levelArt] = await loadPageResources(own => Promise.all([
                own(OriginalPage.open(), page => page.close()),
                own(OriginalPage.open('papa-pages'), page => page.close()),
                own(ClassicEffectsArt.load<ClassicMotionLayout>('papa-effects'), art => art.dispose()),
                own(OriginalPage.open('song-level-digits'), page => page.close()),
                own(entry.load(), () => {
                    if (this.entry === entry) {
                        this.entry = undefined;
                        entry.dispose();
                    }
                }),
            ]));
            if (this.stopped || !isValid(this.node, true)) {
                layout.close();
                source.close();
                effects.dispose();
                levelArt.close();
                return;
            }
            this.layout = layout;
            this.source = source;
            this.effectArt = effects;
            this.levelArt = levelArt;
            if (this.fromSharedModes) this.loadCatalog();
            else this.modes();
        } catch (error) {
            if (this.stopped || !isValid(this.node, true)) return;
            this.reset('模式资源加载失败');
            this.label(this.page, String(error), 0, 0, 900, 20);
            console.error('[RM64_PAPA_ASSETS_FAILED]', error);
        }
    }

    shutdown(): void {
        if (this.stopped) return;
        this.stopped = true;
        this.closeRound();
    }

    onDestroy(): void {
        this.shutdown();
        this.layout?.close();
        this.source?.close();
        this.levelArt?.close();
        this.effectArt?.dispose();
        this.entry?.dispose();
        this.entry = undefined;
    }

    handleBack(): boolean {
        if (this.resultOverlay) {
            this.dismissResultOverlay();
            return true;
        }
        if (this.running) {
            if (this.opening) {
                this.closeRound();
                this.detail();
                return true;
            }
            if (!this.frame.withdraw) {
                if (this.frame.phase === 3) this.control(3); // Continue.
                else if (this.frame.phase === 2) this.control(2); // Pause.
                else if (this.frame.phase === 1) this.control(7); // Pause during an entry or resume countdown.
            }
            return true;
        }
        if (!this.backAction) return false;
        this.backAction();
        return true;
    }

    private modes(): void {
        this.reset('');
        const page = 'SelectMode';
        const view = this.layout;
        for (const name of ['FixedWindow1', 'Picture5', 'Picture11', 'Picture12', 'btnBack', 'Picture2']) {
            const sprite = view.picture(this.page, page, name);
            if (name === 'btnBack') view.hit(sprite.node, () => this.exitToModes?.());
        }
        for (let i = 0; i < 6; i++) {
            const card = view.picture(this.page, page, `PictureMode${i}`);
            if (i === 3) view.hit(card.node, () => this.loadCatalog());
            else card.color = new Color(153, 153, 153);
        }
        view.caption(this.page, 'Title', [270, 39, 420, 54], '选择您要玩的模式', 33);
        const pick = view.caption(this.page, 'Import', [765, 43, 169, 47], '导入曲库', 26);
        view.hit(pick.node, () => this.call(importer, 'pick', '()V'));
        this.importLabel = view.caption(this.page, 'ImportStatus', [32, 594, 896, 45], '', 21);
        console.info('[RM64_PAPA_PAGE] modes');
    }

    private response<T>(raw: string): T {
        const decoded = JSON.parse(raw) as { value: T; error?: string };
        if (decoded.error) throw new Error(decoded.error);
        return decoded.value;
    }

    private loadCatalog(): void {
        try {
            this.charts = this.response<Chart[]>(this.call(java, 'catalog',
                '()Ljava/lang/String;') as string);
            this.select();
        } catch (error) {
            this.failure(error, () => this.returnToModes());
        }
    }

    private select(recordMessage?: string): void {
        const back = () => this.returnToModes();
        this.reset('', back);
        const art = this.source;
        const page = 'PaPaSelectSong';
        const shift = -this.menuExtra / 2;
        const left = ([x,y,w,h]: RectData): RectData => [x+shift,y,w,h];
        const right = ([x,y,w,h]: RectData): RectData => [x-shift,y,w,h];
        const background = this.effectArt!.clip(this.page, 'Key', [-480,-320]);
        const [edgeX, edgeY, edgeWidth] = this.menuHeader;
        const [,, capWidth, capHeight] = art.rect(page, 'picBG_L');
        const [,,, stripHeight] = art.rect(page, 'picBG_C');
        art.sprite(this.page, 'PapaTopBarLeft', [edgeX,edgeY,capWidth,capHeight-edgeY],
            art.control(page, 'picBG_L').image!);
        this.slice(art.sprite(this.page, 'PapaTopBar', [edgeX+capWidth,edgeY,edgeWidth-capWidth,stripHeight-edgeY],
            art.control(page, 'picBG_C').image!), [276,0,0,0]);
        const home = art.control(page, 'btnBack');
        const homeRect = left(home.rect);
        this.slice(this.atlasButton(art,this.page,'PapaHome',homeRect,home.image!,back,home.pressed), [78,0,0,0]);
        art.caption(this.page,'PapaHomeCaption',[homeRect[0]+65,3,132,64],'返回上层',home.font!).isBold = true;

        const board = art.control(page,'btnRank');
        const [bx,by,bw,bh] = board.rect;
        this.atlasButton(art,this.page,'PapaArenaRank',right(board.rect),
            board.image!,() => this.arenaRank(),board.pressed);
        art.caption(this.page,'PapaArenaCaption',right([bx+53,by,bw-64,bh]),'擂台排行',board.font!);
        const rank = art.control(page,'picRankIcon');
        art.sprite(this.page,'PapaArenaIcon',right(rank.rect),rank.image!);

        const champion = art.control(page, 'pnlChampion');
        const self = art.control(page, 'pnlSelf');
        this.slice(art.sprite(this.page,'PapaChampionPanel',left(champion.rect),champion.image!), [15,0,15,1]);
        this.slice(art.sprite(this.page,'PapaSelfRankPanel',left(self.rect),self.image!), [0,50,0,0]);
        for (const name of ['picChampionTitle', 'picIcon', 'picVertBar']) {
            const slot = art.control(page, name);
            art.sprite(this.page, name, left(slot.rect), slot.image!);
        }
        const divider = this.effectArt!.clip(this.page, 'colour_light01', [-480+shift,-320]);
        this.catalogMotion = { ageUs: 0, clips: [background, divider] };
        const [x,y,w,h] = art.rect(page,'lstSong');
        const listHeight = recordMessage ? h - 36 : h;
        const bounds: RectData = [x + shift,y,w + this.menuExtra,listHeight];
        if (this.charts.length) {
            const list = this.list(this.page, 'PapaSongList', bounds, this.charts.length * ROW_HEIGHT);
            const [,, nativeRowWidth] = art.rect('PaPaSongRow','lstitemPaPaSelectSong');
            const mounted = new Map<number, Node>();
            const refresh = () => {
                this.listOffset = Math.max(0, list.getScrollOffset().y);
                const first = Math.max(0, Math.floor(this.listOffset / ROW_HEIGHT) - 2);
                const last = Math.min(this.charts.length,
                    Math.ceil((this.listOffset + listHeight) / ROW_HEIGHT) + 2);
                for (const [index,node] of mounted) {
                    if (index >= first && index < last) continue;
                    node.removeFromParent();
                    node.destroy();
                    mounted.delete(index);
                }
                for (let index = first; index < last; index++) {
                    if (!mounted.has(index)) mounted.set(index,this.songRow(list,nativeRowWidth+this.menuExtra,this.charts[index],index));
                }
            };
            list.scrollToOffset(new Vec2(0,this.listOffset),0);
            refresh();
            list.node.on(ScrollView.EventType.SCROLLING,refresh);
        } else {
            this.source.caption(this.page,'PapaCatalogStatus',[bounds[0],y + 115,bounds[2],55],
                '曲库暂无星动谱面',25);
        }
        if (recordMessage) art.caption(this.page,'PapaSaveError',[bounds[0],y+listHeight+2,bounds[2],31],recordMessage,20);
        console.info(`[RM64_PAPA_PAGE] select charts=${this.charts.length} selected=${this.selected?.id ?? ''}`);
    }

    private songRow(list: ScrollView, width: number, chart: Chart, index: number): Node {
        const art = this.source;
        const page = 'PaPaSongRow';
        const row = art.box(list.content!, `PapaChart:${chart.id}`, [480,320+index*ROW_HEIGHT,width,ROW_HEIGHT]);
        const selected = chart.id === this.selected?.id;
        const control = art.control(page,'btnSelection');
        const background = this.atlasButton(art,row,'PapaChartHit',[480-width/2,320-ROW_HEIGHT/2,width,ROW_HEIGHT],
            selected ? control.pressed! : control.image!, () => {
                this.listOffset = Math.max(0,list.getScrollOffset().y);
                this.selected = chart;
                this.detail();
            },control.pressed);
        this.slice(background,[60,0,198,0]);
        const place = ([x,y,w,h]: RectData): RectData => [480-width/2+x,320-ROW_HEIGHT/2+y,w,h];
        const cover = place(art.rect(page,'picSongCoverThumb'));
        const jacket = art.control(page,'picSongCoverThumbBG');
        art.sprite(row,'PapaCoverBacking',place(jacket.rect),jacket.image!).color = Color.BLACK;
        this.coverRect(row,chart.cover,cover,'PapaCover');
        const line = (name: string, slot: string, value: string, color: Color) => {
            const model = art.control(page, slot);
            const [x,y,w,h] = model.rect;
            const label = art.caption(row,name,place([x,y,w+(slot === 'lblSongName' ? this.menuExtra : 0),h]),value,model.font!);
            label.overflow = Label.Overflow.CLAMP;
            label.horizontalAlign = Label.HorizontalAlign.LEFT;
            label.color = color;
            label.isBold = true;
        };
        line('PapaSongName','lblSongName',chart.title,new Color(255,200,118));
        line('PapaArtist','lblArtist',chart.artist,new Color(124,94,18));
        const rating = art.control(page,'picLevelBG');
        art.sprite(row,'PapaRatingSkin',place(rating.rect),rating.image!);
        this.songLevel(row,place(art.rect(page,'mpicLevel')),chart.rating);
        const badge = art.rect(page,'mpicDifficultyBG');
        art.sprite(row,'PapaDifficultySkin',place(badge),`PaPaSelectSong:${3+chart.difficulty}`);
        art.caption(row,'PapaChartDifficulty',place(badge),CATALOG_DIFFICULTIES[chart.difficulty],
            art.control(page,'lblDifficulty').font!).color = CATALOG_DIFFICULTY_COLORS[chart.difficulty];
        if (!chart.available) art.caption(row,'PapaUnavailable',place([192,105,140,24]),'媒体缺失',17);
        return row;
    }

    private songLevel(row: Node, [x,y,w,h]: RectData, rating: number): void {
        const value = String(rating);
        const band = LEVEL_BAND_ENDS.findIndex(end => rating <= end);
        const glyphW = h * .75, step = glyphW * .82;
        const start = x + (w - glyphW - (value.length - 1) * step) / 2;
        for (let i = 0; i < value.length; i++) {
            this.levelArt!.sprite(row,`PapaRating:${i}`,[start+i*step,y,glyphW,h],`${band}:${value[i]}`);
        }
    }

    private detail(): void {
        const chart = this.selected;
        this.reset('', () => this.select());
        this.header('歌曲详情', () => this.select());
        const source = 'PaPaMusicInfo';
        const art = this.source;
        for (const name of ['Picture7','Picture12','Picture11','Picture10','Picture9','Picture8','Picture6','Picture5',
            'Picture4','Picture22','Picture23','Picture24','Picture21','Picture20','Picture19','PicLevelBG']) {
            art.picture(this.page,source,name);
        }
        art.picture(this.page,source,'Picture27');
        this.coverRect(this.page,chart.cover,art.rect(source,'Picture27'),'PaPaDetailCover');
        art.text(this.page,source,'LabelSongName',chart.title).color=GOLD;
        art.text(this.page,source,'LabelSingerName',chart.artist);
        art.text(this.page,source,'LabelDiff',`星动${levels[chart.difficulty]}`);
        art.caption(this.page,'PapaDetailRating',art.rect(source,'PicLevelBG'),`Lv.${chart.rating}`,23);
        try {
            if (!chart.available) throw new Error('本地谱面或音轨文件缺失');
            const detail = this.readDetail();
            const duration = `${Math.floor(detail.seconds / 60)}:${String(detail.seconds % 60).padStart(2, '0')}`;
            art.text(this.page,source,'LabelSongTime',`时间 ${duration}`);
            art.text(this.page,source,'LabelNote',`音符 ${detail.notes}`);
            const best = detail.history.best === null ? '暂无完曲' : `最高 ${detail.history.best} 分`;
            art.caption(this.page,'PapaDetailHistory',[58,463,440,76],`本机成绩 · ${detail.history.runs} 次 · ${best}`,25);
            const start=art.control(source,'BtnStart');
            this.atlasButton(art,this.page,'PapaStart',start.rect,start.image!,() => this.prepare(false),start.pressed);
            if (DEBUG && !this.fromSharedModes) {
                this.textButton(this.page,'PapaAuto',[570,582,248,44],'自动演奏',() => this.prepare(true));
            }
            const more=art.control(source,'BtnMoreRank');
            this.atlasButton(art,this.page,'PapaHistory',more.rect,more.image!,
                () => this.recordPage(() => this.detail()),more.pressed);
            art.text(this.page,source,'LabelMoreRank','本机成绩');
        } catch (error) {
            art.caption(this.page,'PapaDetailError',[86,451,785,82],String(error),24);
        }
        console.info(`[RM64_PAPA_PAGE] detail chart=${chart.id} difficulty=${chart.difficulty}`);
    }

    private returnToModes(): void {
        if (!this.fromSharedModes) { this.modes(); return; }
        this.backAction = undefined;
        this.exitToModes?.();
    }

    private items(role: EntryRole): void {
        this.opening = { kind: 'items', role };
        const accept = () => {
            if (this.opening?.kind !== 'items') return;
            this.entry!.hide();
            if (role.id) this.showRole(role);
            else this.opening = undefined;
        };
        this.entry!.mount(this.surfaceViewport(), { ...this.selected, keys: 0 },
            { kind: 'items', role: role.id ? role : undefined, items: [], itemIds: [], error: papaRecordMessage(this.frame.restartRecordState) ?? '本局无可用道具' },
            { confirm: accept, skip: accept, back: () => this.handleBack() });
        console.info('[RM64_PAPA_PAGE] items');
    }

    private showRole(role: EntryRole): void {
        const art = this.source;
        const source = 'PaPaRoleIntro';
        const mask = art.sprite(this.page,'PapaRoleMask',[0,0,960,640],art.control(source,'picMask').image!).node;
        art.hit(mask,() => {});
        const panel = art.control(source,'Panel1');
        const rect = (name: string): RectData => {
            const [x,y,w,h] = art.rect(source,name);
            return [x-panel.rect[0]+480-panel.rect[2]/2,y-panel.rect[1]+320-panel.rect[3]/2,w,h];
        };
        const actor = this.slice(art.sprite(mask,'PapaRoleActor',[-800,236,543,150],panel.image!),
            [91,0,93,0]).node;
        this.entry!.mountGameplayPortrait(actor,role,rect('Picture36'));
        art.caption(actor,'PapaRoleName',rect('Label7'),role.name,art.control(source,'Label7').font!).color = GOLD;
        const desc=art.control(source,'Panel2');
        art.sprite(actor,'PapaRoleLevelPlate',rect('Panel2'),desc.image!);
        art.caption(actor,'PapaRoleLevel',rect('Panel2'),`Lv.${role.level}`,23);
        this.opening = { kind: 'role', mask, actor, motion: 'in', elapsed: 0 };
        console.info(`[RM64_PAPA_PAGE] role id=${role.id}`);
    }

    private animateRole(ms: number): void {
        const role = this.opening;
        if (role?.kind !== 'role' || role.motion === 'hold') return;
        role.elapsed = Math.min(500, role.elapsed + ms);
        const fraction = role.elapsed / 500;
        const x = role.motion === 'in' ? -800 + 1044 * fraction : 244 - 1044 * fraction;
        role.actor.setPosition(x + 543 / 2 - 480, 320 - 236 - 150 / 2);
        if (fraction < 1) return;
        if (role.motion === 'in') {
            role.motion = 'hold';
            this.control(9);
        } else {
            role.mask.removeFromParent();
            role.mask.destroy();
            this.opening = undefined;
            console.info('[RM64_PAPA_PAGE] role dismissed');
        }
    }

    private prepare(automatic: boolean, previousRound?: string): void {
        const back = () => { this.closeRound(); this.detail(); };
        this.reset('', back);
        this.header('星动加载', back);
        const source = 'PaPaLoading';
        for (const name of ['Picture1','Picture7','Picture9']) this.source.picture(this.page,source,name);
        this.source.caption(this.page,'PapaLoadingTitle',[180,235,600,62],this.selected.title,36).color=GOLD;
        this.source.caption(this.page,'PapaLoadingStatus',[180,380,600,52],'正在准备谱面与音轨…',26);
        this.pendingStart = { automatic, drawn: false, previousRound };
        console.info('[RM64_PAPA_PAGE] loading');
    }

    private play(auto: boolean, previousRound?: string): void {
        this.reset('',undefined,true);
        this.restartRequested = false;
        const screen = this.surfaceViewport().canvas;
        this.coverRect(this.page,this.selected.cover,[0,0,960,640],'PapaGameplayCover',screen.width/screen.height);
        this.noteLayer = this.child(this.page,'PapaNoteHeads',0,0,960,640);
        this.noteSprites.clear();
        this.feedbackSprites.clear();
        this.feedbackLayer = this.child(this.page,'PapaFeedback',0,0,960,640);
        const layout = this.layout;
        const page = 'PaPaGaming';
        layout.picture(this.page, page, 'TopBG');
        this.lifeCells = Array.from({ length: 23 }, (_, i) => layout.picture(this.page, page, `PicLife${i}`));
        this.starCells = Array.from({ length: 5 }, (_, i) => layout.picture(this.page, page, `PicStar${i}`));
        this.hud = layout.caption(this.page, 'Score', [760, 12, 109, 53], '0', 33);
        this.hud.color = new Color(255, 208, 113);
        this.middle = this.label(this.page, '', 0, 0, 640, 72);
        layout.button(this.page, page, 'BtnPause', () => {
            if (this.frame.phase === 2) this.control(2);
        }, 'PaPaGaming:49');
        const starCenters = this.starCells.map((_, i) => {
            const [x, y, w, h] = layout.rect(page, `PicStar${i}`);
            return [x + w / 2, y + h / 2] as const;
        });
        this.effects = new PapaEffects(this.effectArt!, this.feedbackLayer, this.page, starCenters);
        this.automatic = auto;
        this.elapsed = 0;
        this.cadence = 0;
        try {
            const response = previousRound === undefined
                ? this.call(java, 'start', '(Ljava/lang/String;Z)Ljava/lang/String;', this.selected.id, auto)
                : this.call(java, 'startRestart', '(Ljava/lang/String;ZLjava/lang/String;)Ljava/lang/String;',
                    this.selected.id, auto, previousRound);
            this.frame = this.response<Frame>(response as string);
            this.effects.setStars(this.frame.hud.stars, this.frame.hud.starPoints, false);
            this.running = true;
            this.items(this.frame.entry!.role);
        } catch (error) {
            this.failure(error, () => this.detail());
        }
    }

    update(dt: number): void {
        if (this.stopped) return;
        if (this.catalogMotion) {
            const motion = this.catalogMotion;
            motion.ageUs += dt * 1_000_000;
            for (const clip of motion.clips) clip.paint(motion.ageUs);
        }
        if (this.resultMotion) {
            this.resultMotion.ageUs += dt * 1_000_000;
            this.resultMotion.paint(this.resultMotion.ageUs);
            if (this.resultMotion.ageUs >= 2_340_000) this.resultMotion = undefined;
        }
        if (this.pendingStart) {
            if (!this.pendingStart.drawn) { this.pendingStart.drawn = true; return; }
            this.play(this.pendingStart.automatic, this.pendingStart.previousRound);
            return;
        }
        if (this.importLabel) {
            const status = this.call(importer, 'status', '()Ljava/lang/String;') as string;
            const [state, message] = status.split('\n', 2);
            const text = state === 'importing' ? '正在导入曲库…' :
                state === 'failed' ? `导入失败 · ${message}` : state === 'ready' ? message : '选择模式开始游戏';
            if (this.importLabel.string !== text) this.importLabel.string = text;
        }
        if (!this.running) return;
        try {
            this.elapsed += dt * 1000;
            if (this.automatic) {
                // The original auto producer admits heads inside a 9 ms window.
                // Step it independently of rendering so dense charts cannot skip that window.
                let tick = this.cadence % 3 === 0 ? 9 : 8;
                while (this.elapsed >= tick && this.running) {
                    this.elapsed -= tick;
                    this.tick(tick);
                    tick = ++this.cadence % 3 === 0 ? 9 : 8;
                }
            } else {
                const tick = Math.floor(this.elapsed);
                this.elapsed -= tick;
                this.tick(tick);
            }
            if (this.running) this.paint();
        } catch (error) {
            this.failure(error);
        }
    }

    private tick(ms: number): void {
        const gate = this.opening?.kind === 'items' ? 4 : this.opening?.kind === 'role' ? 8 : 0;
        const opening = this.opening;
        const roleWasMoving = opening?.kind === 'role' && opening.motion !== 'hold';
        this.effects?.advance(ms);
        this.accept(this.call(java,'tickWithPresentation','(II)Ljava/lang/String;',ms,gate) as string);
        if (this.opening === opening && roleWasMoving) this.animateRole(ms);
    }

    private control(action: number): void {
        try {
            this.accept(this.call(java, 'control',
                '(I)Ljava/lang/String;', action) as string);
        } catch (error) {
            this.failure(error);
        }
    }

    private restart(): void {
        try {
            this.restartRequested = true;
            this.accept(this.call(java, 'restart', '()Ljava/lang/String;') as string);
        } catch (error) {
            this.restartRequested = false;
            this.failure(error);
        }
    }

    private accept(json: string): void {
        this.frame = JSON.parse(json) as Frame;
        if (this.frame.result) {
            const result = this.frame.result;
            if (result.outcome === 2 && this.restartRequested) {
                // restart() already releases playback and retains the old record.
                this.running = false;
                this.prepare(this.automatic, this.frame.round);
            } else {
                this.closeRound();
                const message = papaRecordMessage(this.frame.recordState);
                if (result.outcome === 2) this.select(message);
                else this.result(result, message);
            }
            return;
        }
        this.effects?.setStars(this.frame.hud.stars, this.frame.hud.starPoints, true);
        if (this.frame.notice !== undefined) this.effects?.setNotice(this.frame.notice === 1);
        if (this.frame.updated) for (const feedback of this.frame.feedback) {
            this.effects?.hit(feedback, this.frame.stage);
            this.showFeedback(feedback);
        }
        if (this.opening?.kind === 'role' && this.opening.motion === 'hold' &&
            this.frame.events.some(([type]) => type === 20)) {
            this.opening.motion = 'out';
            this.opening.elapsed = 0;
        }
        this.middle.string = this.frame.countdown >= 0 && !this.frame.withdraw ?
            String(this.frame.countdown + 1) : '';
        if (this.frame.phase === 3 && !this.pausePage) this.pause();
        if (this.frame.phase !== 3 && this.pausePage) {
            this.pausePage.removeFromParent();
            this.pausePage.destroy();
            this.pausePage = undefined;
            this.offsetLabel = this.offsetError = undefined;
        }
    }

    private paint(): void {
        const f = this.frame;
        const hp = f.hud.capacity > 0 ? f.hud.life / f.hud.capacity : 0;
        this.hud.string = String(f.hud.score);
        this.lifeCells.forEach((cell, i) => { cell.node.active = i < Math.floor(hp * this.lifeCells.length); });
        this.starCells.forEach((cell, i) => this.layout.setPicture(cell, i < f.hud.stars ? 'PaPaGaming:46' : 'PaPaGaming:47'));
        const presentation = JSON.parse(this.call(java,'presentation','()Ljava/lang/String;') as string) as
            { round: string; stage: number; notes: Note[] };
        if (presentation.round !== f.round || presentation.stage !== f.stage) {
            throw new Error('星动绘制快照与当前局不一致');
        }
        const active = new Set<number>();
        for (const note of presentation.notes) {
            active.add(note.id);
            let actor = this.noteSprites.get(note.id);
            if (!actor) {
                actor = { root: this.child(this.noteLayer,`PapaNote:${note.id}`,0,0,960,640) };
                this.noteSprites.set(note.id,actor);
            }
            this.mesh(actor,'body',note.body,1);
            this.mesh(actor,'secondary',note.secondary,2);
            this.actorSprite(actor,'head',note.head);
            this.actorSprite(actor,'marker',note.approach);
            this.actorSprite(actor,'arrow',note.arrow);
            this.actorSprite(actor,'outer',note.outer);
            if (note.link && note.link.alpha > 0) {
                const { x,y,scale,alpha,vertices } = note.link;
                const projected: number[]=[];
                for (let i=0;i<vertices.length;i+=2) {
                    // The core link mesh has already converted its offsets to screen axes.
                    projected.push(x+vertices[i]*scale,y+vertices[i+1]*scale,LINK_UV[i],LINK_UV[i+1]);
                }
                this.mesh(actor,'link',{mode:66,frame:LINK_FRAMES[note.kind-1],vertices:projected},0,alpha);
            } else this.mesh(actor,'link',undefined,0);
        }
        for (const [id,actor] of this.noteSprites) {
            if (active.has(id)) continue;
            actor.root.removeFromParent();
            actor.root.destroy();
            this.noteSprites.delete(id);
        }
        this.paintFeedback(f.stage);
        this.effects?.paint(f.stage);
    }

    private spriteKey({mode,frame}: {mode: number; frame: number}): string {
        if (mode === 66) return `PaPaGaming:${frame}`;
        if (mode === 67) return `PaPaGamingTail:${frame}`;
        throw new Error(`未知的星动图集 ${mode}`);
    }

    private mesh(note: NoteActors, layer: 'body'|'secondary'|'link', shape: Mesh | undefined,
        index: number, alpha = 255): void {
        let sprite = note[layer];
        if (!shape?.vertices.length) {
            if (sprite) sprite.node.active=false;
            return;
        }
        if (!sprite) {
            sprite=this.child(note.root,`Papa${layer}`,0,0,960,640).addComponent(PapaRibbon);
            sprite.node.setSiblingIndex(index);
            note[layer]=sprite;
        }
        sprite.node.active=true;
        sprite.color=new Color(255,255,255,alpha);
        this.source.setPicture(sprite,this.spriteKey(shape));
        sprite.setVertices(shape.vertices,shape.mode===67);
    }

    private actorSprite(note: NoteActors, part: 'head'|'marker'|'arrow'|'outer', pose: Placement | undefined): void {
        if (!pose) {
            const actor=note[part];
            if (actor) actor.node.active=false;
            return;
        }
        const key=this.spriteKey(pose);
        const sprite=note[part] ?? (note[part]=this.source.sprite(note.root,`Papa${part}`,[0,0,1,1],key));
        sprite.node.active=pose.alpha>0;
        this.source.setPicture(sprite,key);
        const {rotation,pivotX,pivotY}=pose;
        const radians=rotation*Math.PI/180;
        const dx=pose.x-pivotX,dy=pose.y-pivotY;
        const x=pivotX+Math.cos(radians)*dx-Math.sin(radians)*dy;
        const y=pivotY+Math.sin(radians)*dx+Math.cos(radians)*dy;
        this.placeSprite(sprite,x,y,pose.scale,pose.alpha);
        sprite.node.angle=-rotation;
    }

    private placeSprite(sprite: Sprite, x: number, y: number, scale: number, alpha: number): void {
        const {width,height}=sprite.spriteFrame!.rect;
        sprite.node.setPosition(x-480,320-y);
        sprite.node.getComponent(UITransform)!.setContentSize(width*scale,height*scale);
        sprite.color=new Color(255,255,255,alpha);
    }

    private showFeedback(grade: Feedback): void {
        const key=`PaPaGaming:${FEEDBACK_FRAMES[grade.grade]}`;
        const previous=this.feedbackSprites.get(grade.noteId);
        const label=previous?.label ?? this.source.sprite(this.feedbackLayer,`PapaGrade:${grade.noteId}`,[0,0,1,1],key);
        this.source.setPicture(label,key);
        const digits=previous?.digits ?? [];
        const combo=grade.grade < 3 ? String(grade.comboBefore+1).slice(-4) : '';
        for (let index=0; index<combo.length; index++) {
            const image=`PaPaGaming:${(grade.grade===2 ? 19 : 29)+Number(combo[index])}`;
            if (!digits[index]) digits[index]=this.source.sprite(this.feedbackLayer,
                `PapaCombo:${grade.noteId}:${index}`,[0,0,1,1],image);
            this.source.setPicture(digits[index],image);
        }
        digits.forEach((sprite,index)=>{sprite.node.active=index<combo.length;});
        this.feedbackSprites.set(grade.noteId,{grade,label,digits,at:this.frame.stage});
    }

    private paintFeedback(stage: number): void {
        for (const [id,{grade,label,digits,at}] of this.feedbackSprites) {
            const age=stage-at;
            if (age>600) {
                for (const sprite of [label,...digits]) {
                    sprite.node.removeFromParent();
                    sprite.node.destroy();
                }
                this.feedbackSprites.delete(id);
                continue;
            }
            const scale=.9*Math.sin(Math.min(350,Math.max(0,age))*Math.PI/700);
            const alpha=age<350?255:Math.floor((600-age)*255/250);
            const height=label.spriteFrame!.rect.height*scale;
            this.placeSprite(label,grade.x,Math.trunc(grade.y-height/2-80)+height/2,scale,alpha);
            const count=digits.filter(sprite=>sprite.node.active).length;
            for (let i=0;i<count;i++) {
                const width=54*scale,h=59*scale;
                const x=Math.trunc(grade.x-(count%2?width/2:0)+(i-Math.floor(count/2))*width);
                this.placeSprite(digits[i],x+width/2,Math.trunc(grade.y-h/2-80)+h/2,scale,alpha);
            }
        }
    }

    private pause(): void {
        const layout = this.layout;
        const page = 'PaPaGamePause';
        const node = layout.shade(this.node, new Color(0, 0, 0, 135));
        node.setScale(this.page.scale);
        this.pausePage = node;
        for (const i of [11, 3, 4, 5, 6, 7, 8, 9, 10, 1, 2]) layout.picture(node, page, `Picture${i}`);
        layout.button(node, page, 'Button1', () => this.control(3), 'NewCommon_1:0');
        layout.button(node, page, 'Button3', () => this.restart(), 'NewCommon_1:0');
        layout.button(node, page, 'Button2', () => this.control(4), 'NewCommon_1:0');
        for (const name of ['Label1', 'Label2', 'Label3']) layout.text(node, page, name);
        layout.picture(node, page, 'Picture12');
        this.delayWindow(node);
        console.info('[RM64_PAPA_PAGE] pause');
    }

    private delayWindow(node: Node): void {
        const art=this.source;
        this.panel(art.box(node,'PapaOldFooterMask',[329,488,314,43]),314,43,new Color(24,18,19));
        for (const [name,key,rect] of [
            ['PapaDelayCenter','PauseCoverBody',[350,470,272,121]],
            ['PapaDelayLeft','PauseCoverLeft',[331,470,19,121]],
            ['PapaDelayRight','PauseCoverBody',[622,470,18,121]],
        ] as [string,string,RectData][]) art.sprite(node,name,rect,key);
        art.sprite(node,'PapaOffsetValueBackground',[360,505,75,23],'PauseDelayBackground');
        this.atlasButton(art,node,'PapaOffsetUp',[440,465,108,73],'PauseDelayPlus',
            ()=>this.adjustOffset(10),'PauseDelayPlusPressed');
        this.atlasButton(art,node,'PapaOffsetDown',[520,465,108,73],'PauseDelayMinus',
            ()=>this.adjustOffset(-10),'PauseDelayMinusPressed');
        art.caption(node,'PapaOffsetTitle',[340,470,114,30],'延迟调整',18).isBold=true;
        this.offsetLabel=art.caption(node,'PapaOffset',[355,502,80,30],this.offsetText(),18);
        this.offsetLabel.isBold=true;
        this.offsetLabel.color=new Color(255,130,0);
        this.offsetError=art.caption(node,'PapaOffsetError',[335,538,300,30],'调整延迟，使音符与音乐同步',18);
        this.offsetError.color=new Color(130,130,130);
        for (const [name,key,rect] of [
            ['PapaDelayFooter','PauseFooter',[329,568,314,43]],
            ['PapaDelayFooterTop','PauseFooterTop',[349,591,274,18]],
            ['PapaDelayFooterLeft','PauseFooterLeft',[332,591,18,18]],
            ['PapaDelayFooterRight','PauseFooterRight',[622,591,18,18]],
        ] as [string,string,RectData][]) art.sprite(node,name,rect,key);
    }

    private offsetText(): string {
        const value=this.frame.offsetMs;
        return `${value>=0?'+':''}${value}ms`;
    }

    private adjustOffset(delta: -10|10): void {
        try {
            this.frame = this.response<Frame>(this.call(java,'adjustPausedOffset','(I)Ljava/lang/String;',delta) as string);
            this.offsetLabel!.string=this.offsetText();
            this.offsetError!.string='调整延迟，使音符与音乐同步';
        } catch(error) {
            this.offsetError!.string=String(error);
        }
    }

    private result(r: Result, recordMessage?: string, animate = true): void {
        this.reset('', () => this.select());
        const layout = this.layout;
        const presentation = papaResultPresentation(this.selected, r);
        const retry = () => this.prepare(this.automatic);
        if (r.outcome === 0) {
            const page = 'PaPaSummarize';
            for (const name of ['Picture36', 'Picture28', 'Picture17', 'Picture18',
                'Picture13', 'Picture14', 'Picture15', 'Picture16']) {
                layout.picture(this.page, page, name);
            }
            this.coverRect(this.page, this.selected.cover, layout.rect(page, 'Picture22'), '曲绘');
            layout.text(this.page, page, 'Label1', this.selected.title).horizontalAlign = Label.HorizontalAlign.LEFT;
            layout.text(this.page, page, 'Label2', this.selected.artist).horizontalAlign = Label.HorizontalAlign.LEFT;
            layout.text(this.page, page, 'Label14', presentation.mode);
            for (const name of ['Picture8', 'Picture9', 'Picture10', 'Picture11', 'Picture45']) {
                layout.picture(this.page, page, name);
            }
            const paint = papaResultStars(this.effectArt!, this.page, presentation.stars.filter(Boolean).length);
            paint(animate ? 0 : 2_340_000);
            if (animate) this.resultMotion = { paint, ageUs: 0 };
            if (presentation.badge) layout.picture(this.page, page, presentation.badge);
            const score = presentation.score;
            const scale = Math.min(1, 258 / (49 + 48 * (score.length - 1)));
            const x = 583 - (49 + 48 * (score.length - 1)) * scale / 2;
            for (let i = 0; i < score.length; ++i) {
                layout.sprite(this.page, `PapaResultDigit:${i}`, [x + 48 * scale * i, 308 - 25.5 * scale,
                    49 * scale, 51 * scale], `NewCommon_2:${RESULT_DIGITS[Number(score[i])]}`);
            }
            try {
                const best = this.readDetail().history.best;
                if (best !== null) {
                    for (const name of ['bgframe1', 'bgframe2', 'bgframe3']) layout.picture(this.page, page, name);
                    layout.text(this.page, page, 'Label15', '历史最高');
                    layout.text(this.page, page, 'Label9', String(best));
                }
            } catch (error) {
                console.warn('[RM64_PAPA_RESULT_HISTORY]', String(error));
            }
            for (const [name, value] of Object.entries(presentation.labels)) layout.text(this.page, page, name, value);
            layout.button(this.page, page, 'Button2', () => this.select(), 'NewCommon_1:0');
            layout.button(this.page, page, 'btnOnceMore', retry, 'NewCommon_1:0');
            const recordCard = (title: string, body: string) => {
                const overlay = layout.shade(this.page, new Color(8, 12, 23, 243));
                this.resultOverlay = overlay;
                layout.caption(overlay, 'Heading', [200, 112, 560, 62], title, 35);
                layout.caption(overlay, 'Body', [120, 240, 720, 115], body, 28);
                const back = layout.caption(overlay, 'Back', [340, 470, 280, 80], '返回结算', 31);
                layout.hit(back.node, () => this.dismissResultOverlay());
            };
            layout.button(this.page, page, 'Button1', () =>
                this.recordPage(() => this.result(r,recordMessage,false)), 'NewCommon_1:0');
            layout.button(this.page, page, 'Button3', () => recordCard('成绩预览',
                presentation.preview));
            layout.text(this.page, page, 'Label8', '再玩一次');
            layout.text(this.page, page, 'Label11', '换首歌曲');
            layout.text(this.page, page, 'Label16', '查看排行榜');
            layout.text(this.page, page, 'Label7', '成绩预览');
            if (presentation.roleEffects) {
                const role = layout.caption(this.page, 'RoleEffects', [25, 181, 195, 74],
                    presentation.roleEffects.replace('    ', '\n'), 19);
                role.enableWrapText = true;
                role.horizontalAlign = Label.HorizontalAlign.LEFT;
            }
        } else {
            const page = 'PaPaGameOver';
            layout.caption(this.page, 'GameOver', [87, 159, 786, 142], 'GAME OVER', 78);
            layout.picture(this.page, page, 'Picture4');
            layout.text(this.page, page, 'Label5', presentation.difficulty);
            layout.text(this.page, page, 'Label4', presentation.hitPercent);
            layout.text(this.page, page, 'Label1', '不要灰心，再接再厉哦！再来一次吧！');
            layout.button(this.page, page, 'BtnReturn', () => this.select(), 'NewCommon_1:0');
            layout.button(this.page, page, 'BtnRetry', retry, 'NewCommon_1:0');
            layout.picture(this.page, page, 'EnergyIcon');
            for (const name of ['Label2', 'Label3']) layout.text(this.page, page, name);
        }
        if (recordMessage) layout.caption(this.page, 'SaveError', [210, 93, 540, 42], recordMessage, 22);
        console.info(`[RM64_PAPA_PAGE] result outcome=${r.outcome} score=${r.recordScore} stars=${r.stars}`);
    }

    private readDetail(): Detail {
        return this.response<Detail>(this.call(java,'detail','(Ljava/lang/String;)Ljava/lang/String;',this.selected.id) as string);
    }

    private arenaRank(): void {
        this.reset('',() => this.select());
        this.header('擂台排行',() => this.select());
        this.source.caption(this.page,'PapaArenaUnavailable',[180,269,600,58],'本地模式暂未接入擂台排行',26);
        console.info('[RM64_PAPA_PAGE] arena');
    }

    private recordPage(back: () => void): void {
        this.reset('',back);
        this.header('本机成绩',back);
        const source = 'PaPaRank', art = this.source;
        const pane = art.control(source,'pnlWindow');
        const panel=this.slice(art.picture(this.page,source,'pnlWindow'),[27,28,28,29]);
        panel.node.setPosition(panel.node.position.x,panel.node.position.y-62);
        art.caption(this.page,'PapaRankSong',[pane.rect[0]+32,156,pane.rect[2]-64,70],this.selected.title,36).color=GOLD;
        try {
            const { history } = this.readDetail();
            art.caption(this.page,'PapaRecordCount',[166,262,628,54],`本机游玩 ${history.runs} 次`,28);
            art.caption(this.page,'PapaRecordBest',[166,334,628,65],
                history.best === null ? '暂无完曲成绩' : `最高 ${history.best} 分`,33).color=GOLD;
        } catch (error) {
            art.caption(this.page,'PapaRecordError',[150,265,660,60],String(error),22);
        }
        console.info('[RM64_PAPA_PAGE] records');
    }

    private failure(error: unknown, back = () => this.select()): void {
        this.closeRound();
        this.reset('', back);
        if (this.source) this.header('星动加载失败',back);
        this.label(this.page, String(error), 0, 0, 900, 21);
        this.textButton(this.page,'PapaErrorBack',[290,410,380,58],'返回',back);
        console.error('[RM64_PAPA_ERROR]', error);
    }

    private closeRound(): void {
        const ownsNative = this.running || this.pendingStart?.previousRound !== undefined;
        this.pendingStart = undefined;
        this.opening = undefined;
        this.running = false;
        if (ownsNative) this.call(java,'close','()V');
    }

    private dismissResultOverlay(): void {
        this.resultOverlay!.removeFromParent();
        this.resultOverlay!.destroy();
        this.resultOverlay = undefined;
    }

    private reset(title: string, backAction?: () => void, gameplay = false): void {
        if (this.page) {
            this.page.removeFromParent();
            this.page.destroy();
        }
        if (this.pausePage) {
            this.pausePage.removeFromParent();
            this.pausePage.destroy();
            this.pausePage = undefined;
        }
        this.entry?.hide();
        this.opening = undefined;
        this.pendingStart = undefined;
        this.importLabel = undefined;
        this.catalogMotion = undefined;
        this.resultOverlay = undefined;
        this.effects = undefined;
        this.resultMotion = undefined;
        this.backAction = backAction;
        this.page = this.child(this.node, 'PaPa', 0, 0, 960, 640);
        if (gameplay) {
            // Native touch fills the surface and projects each axis to PaPa's 960×640 board.
            this.page.setScale(view.getScaleX() / view.getScaleY(), 1, 1);
            this.panel(this.page, 960, 640, new Color(18, 25, 39));
        } else {
            const {canvas,safe,profile} = this.surfaceViewport();
            const scale = Math.min(safe.width/960,safe.height/640);
            const centerX=safe.x+safe.width/2,centerY=safe.y+safe.height/2;
            this.page.setScale(scale,scale,1);
            this.page.setPosition(centerX-canvas.width/2,canvas.height/2-centerY);
            this.menuExtra = profile==='phone' ? Math.max(0,safe.width/scale-960) : 0;
            this.menuHome = [480 + (safe.x-centerX)/scale,320 + (safe.y-centerY)/scale,86,89];
            this.menuHeader = [480-centerX/scale,320-centerY/scale,canvas.width/scale,safe.y/scale+96];
            const cover = Math.max(canvas.width/(960*scale),canvas.height/(640*scale));
            const bounds:RectData=[480+(canvas.width/2-centerX)/scale-480*cover,
                320+(canvas.height/2-centerY)/scale-320*cover,960*cover,640*cover];
            if (this.source) this.source.sprite(this.page,'PapaBackground',bounds,'NewCommon_2:2');
            else this.panel(this.page,960,640,new Color(18,25,39));
        }
        if (title) this.label(this.page, title, 0, 229, 880, 55);
    }

    private surfaceViewport(): Viewport {
        const frame = view.getFrameSize();
        const viewport = this.viewport?.() ?? createViewport(frame.width,frame.height,NO_INSETS);
        const surface = (r: Viewport['safe']) => ({x:r.x*.8,y:r.y*.8,width:r.width*.8,height:r.height*.8});
        return {...viewport,scale:viewport.scale/.8,canvas:surface(viewport.canvas),safe:surface(viewport.safe)};
    }

    private header(title: string, back: () => void): void {
        const art=this.source;
        art.sprite(this.page,'PapaTopBar',this.menuHeader,'NewCommon_4:27');
        this.atlasButton(art,this.page,'PapaHome',this.menuHome,'NewCommon_4:25',back,'NewCommon_4:24');
        for (const [x,w,frame] of [[365,38,0],[403,154,1],[557,37,2]]) {
            art.sprite(this.page,`PapaTitlePlate:${frame}`,[x,15,w,40],`RoleMainUI:${frame}`);
        }
        art.caption(this.page,'PapaHeading',[390,16,180,34],title,26).isBold=true;
    }

    private list(parent: Node, name: string, bounds: RectData, contents: number): ScrollView {
        const [, , width, height] = bounds;
        const surface=this.source.box(parent,name,bounds);
        surface.addComponent(Mask).type=Mask.Type.GRAPHICS_RECT;
        const scroll=surface.addComponent(ScrollView);
        scroll.horizontal=false;
        scroll.elastic=false;
        const content=this.source.box(surface,'Rows',[0,0,width,Math.max(height,contents)]);
        content.getComponent(UITransform)!.setAnchorPoint(0,1);
        content.setPosition(-width/2,height/2);
        scroll.content=content;
        return scroll;
    }

    private atlasButton(art: OriginalPage, parent: Node, name: string, rect: RectData, image: string,
        action: () => void, pressed?: string): Sprite {
        const sprite=art.sprite(parent,name,rect,image);
        const button=sprite.node.addComponent(Button);
        button.transition=Button.Transition.NONE;
        if (pressed && pressed!==image) {
            const set=(key:string) => {
                const {insetLeft,insetTop,insetRight,insetBottom}=sprite.spriteFrame!;
                art.setPicture(sprite,key);
                if (sprite.type===Sprite.Type.SLICED) this.slice(sprite,[insetLeft,insetTop,insetRight,insetBottom]);
            };
            sprite.node.on(Node.EventType.TOUCH_START,()=>set(pressed));
            sprite.node.on(Node.EventType.TOUCH_CANCEL,()=>set(image));
            sprite.node.on(Node.EventType.TOUCH_END,()=>set(image));
        }
        sprite.node.on(Button.EventType.CLICK,action);
        return sprite;
    }

    private slice(sprite: Sprite, [left,top,right,bottom]: RectData): Sprite {
        sprite.type=Sprite.Type.SLICED;
        const frame=sprite.spriteFrame!;
        frame.insetLeft=left;
        frame.insetTop=top;
        frame.insetRight=right;
        frame.insetBottom=bottom;
        return sprite;
    }

    private textButton(parent: Node,name: string,rect: RectData,text: string,action: () => void): void {
        this.atlasButton(this.source,parent,name,rect,'NewCommon_2:7',action);
        this.source.caption(parent,name+'Label',rect,text,24);
    }

    private child(parent: Node, name: string, x: number, y: number, w: number, h: number): Node {
        const node = new Node(name);
        node.layer = Layers.Enum.UI_2D;
        parent.addChild(node);
        node.setPosition(x, y);
        node.addComponent(UITransform).setContentSize(w, h);
        return node;
    }

    private panel(node: Node, w: number, h: number, fill: Color): void {
        const g = node.addComponent(Graphics);
        g.fillColor = fill;
        g.rect(-w / 2, -h / 2, w, h);
        g.fill();
    }

    private label(parent: Node, text: string, x: number, y: number, w: number, size: number): Label {
        const l = this.child(parent, text || 'Text', x, y, w, size + 20).addComponent(Label);
        l.string = text;
        l.fontFamily = 'sans-serif';
        l.fontSize = size;
        l.lineHeight = size + 8;
        l.horizontalAlign = Label.HorizontalAlign.CENTER;
        l.verticalAlign = Label.VerticalAlign.CENTER;
        l.color = new Color(235, 244, 255);
        return l;
    }

    private coverRect(parent: Node, path: string | undefined, rect: RectData, name: string,
        aspect = rect[2] / rect[3]): void {
        if (!path) return;
        const node = this.source.box(parent,name,rect);
        assetManager.loadRemote<ImageAsset>(path, { cacheAsset: false }, (error, image) => {
            if (error) {
                console.warn('[RM64_PAPA_COVER_LOAD]', error.message);
                return;
            }
            if (!isValid(node,true) || !node.activeInHierarchy) return;
            const texture = new Texture2D();
            texture.image = image;
            const frame = new SpriteFrame();
            const width=Math.min(image.width,image.height*aspect),height=Math.min(image.height,image.width/aspect);
            frame.reset({texture,rect:new Rect((image.width-width)/2,(image.height-height)/2,width,height)});
            const sprite = node.addComponent(Sprite);
            sprite.sizeMode = Sprite.SizeMode.CUSTOM;
            sprite.spriteFrame = frame;
            node.once(Node.EventType.NODE_DESTROYED, () => {
                frame.destroy();
                texture.destroy();
            });
            console.info('[RM64_PAPA_COVER_READY]');
        });
    }

}
