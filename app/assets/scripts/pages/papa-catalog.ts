import { Color, Label, Mask, Node, ScrollView, UITransform, Vec2 } from 'cc';
import { DEBUG } from 'cc/env';
import type { RectData } from '../OriginalPage';
import type { Chart, PapaPort } from './papa-port';
import type { libraryPort } from './platform-port';
import { GOLD, PapaPage } from './papa-page';

const levels = ['简单', '普通', '困难'];
const CATALOG_DIFFICULTIES = ['简单', '一般', '困难'];
const CATALOG_DIFFICULTY_COLORS = [new Color(120,236,27), new Color(255,210,0), new Color(240,0,34)];
const LEVEL_BAND_ENDS = [4, 6, 7, 9, 10, 12, 15, 65535];
const ROW_HEIGHT = 139;

/** Preserve selection and scroll offset when returning from a round. */
export class PapaCatalog {
    private charts: Chart[] = [];
    private selected!: Chart;
    phase: 'loading' | 'modes' | 'catalog' | 'detail' | 'history' | 'arena' | 'error' = 'loading';

    get chartId(): string | undefined {
        return this.phase === 'detail' || this.phase === 'history' ? this.selected.id : undefined;
    }

    selectChart(id: string): boolean {
        const index = this.charts.findIndex(chart => chart.id === id);
        if (this.phase !== 'catalog' || index < 0) return false;
        this.listOffset = index * ROW_HEIGHT;
        this.selected = this.charts[index];
        this.detail();
        return true;
    }

    autoStart(): void {
        if (DEBUG && this.phase === 'detail' && this.selected.available) this.start(this.selected, true);
    }
    private listOffset = 0;
    private catalogMotion?: { ageUs: number; clips: { paint: (ageUs: number) => void }[] };
    private importLabel?: Label;

    constructor(private readonly ui: PapaPage, private readonly port: PapaPort,
        private readonly library: ReturnType<typeof libraryPort>, private readonly fromSharedModes: boolean,
        private readonly exitToModes: (() => void) | undefined,
        private readonly start: (chart: Chart, automatic: boolean) => void) {}

    private begin(back?: () => void): void {
        this.catalogMotion = undefined;
        this.importLabel = undefined;
        this.ui.reset('', back);
    }

    handleBack(): boolean { return this.ui.back(); }

    update(dt: number): void {
        if (this.catalogMotion) {
            const motion = this.catalogMotion;
            motion.ageUs += dt * 1_000_000;
            for (const clip of motion.clips) clip.paint(motion.ageUs);
        }
        if (this.importLabel) {
            const { state, detail: message } = this.library.status();
            const text = state === 'importing' ? '正在导入曲库…' :
                state === 'failed' ? `导入失败 · ${message}` : state === 'ready' ? message : '选择模式开始游戏';
            if (this.importLabel.string !== text) this.importLabel.string = text;
        }
    }

    modes(): void {
        this.phase = 'modes';
        this.begin();
        const page = 'SelectMode';
        const view = this.ui.layout;
        for (const name of ['FixedWindow1', 'Picture5', 'Picture11', 'Picture12', 'btnBack', 'Picture2']) {
            const sprite = view.picture(this.ui.page, page, name);
            if (name === 'btnBack') view.hit(sprite.node, () => this.exitToModes?.());
        }
        for (let i = 0; i < 6; i++) {
            const card = view.picture(this.ui.page, page, `PictureMode${i}`);
            if (i === 3) view.hit(card.node, () => this.loadCatalog());
            else card.color = new Color(153, 153, 153);
        }
        view.caption(this.ui.page, 'Title', [270, 39, 420, 54], '选择您要玩的模式', 33);
        const pick = view.caption(this.ui.page, 'Import', [765, 43, 169, 47], '导入曲库', 26);
        view.hit(pick.node, () => this.library.pick());
        this.importLabel = view.caption(this.ui.page, 'ImportStatus', [32, 594, 896, 45], '', 21);
        console.info('[RM64_PAPA_PAGE] modes');
    }

    loadCatalog(): void {
        try {
            this.charts = this.port.catalog();
            this.select();
        } catch (error) {
            this.phase = 'error';
            this.catalogMotion = undefined;
            this.importLabel = undefined;
            this.ui.failure(error, () => this.returnToModes());
        }
    }

    select(recordMessage?: string): void {
        this.phase = 'catalog';
        const back = () => this.returnToModes();
        this.begin(back);
        const art = this.ui.source;
        const page = 'PaPaSelectSong';
        const shift = -this.ui.menuExtra / 2;
        const left = ([x,y,w,h]: RectData): RectData => [x+shift,y,w,h];
        const right = ([x,y,w,h]: RectData): RectData => [x-shift,y,w,h];
        const background = this.ui.effectArt.clip(this.ui.page, 'Key', [-480,-320]);
        const [edgeX, edgeY, edgeWidth] = this.ui.menuHeader;
        const [,, capWidth, capHeight] = art.rect(page, 'picBG_L');
        const [,,, stripHeight] = art.rect(page, 'picBG_C');
        art.sprite(this.ui.page, 'PapaTopBarLeft', [edgeX,edgeY,capWidth,capHeight-edgeY],
            art.control(page, 'picBG_L').image!);
        this.ui.slice(art.sprite(this.ui.page, 'PapaTopBar', [edgeX+capWidth,edgeY,edgeWidth-capWidth,stripHeight-edgeY],
            art.control(page, 'picBG_C').image!), [276,0,0,0]);
        const home = art.control(page, 'btnBack');
        const homeRect = left(home.rect);
        this.ui.slice(this.ui.atlasButton(art,this.ui.page,'PapaHome',homeRect,home.image!,back,home.pressed), [78,0,0,0]);
        art.caption(this.ui.page,'PapaHomeCaption',[homeRect[0]+65,3,132,64],'返回上层',home.font!).isBold = true;

        const board = art.control(page,'btnRank');
        const [bx,by,bw,bh] = board.rect;
        this.ui.atlasButton(art,this.ui.page,'PapaArenaRank',right(board.rect),
            board.image!,() => this.arenaRank(),board.pressed);
        art.caption(this.ui.page,'PapaArenaCaption',right([bx+53,by,bw-64,bh]),'擂台排行',board.font!);
        const rank = art.control(page,'picRankIcon');
        art.sprite(this.ui.page,'PapaArenaIcon',right(rank.rect),rank.image!);

        const champion = art.control(page, 'pnlChampion');
        const self = art.control(page, 'pnlSelf');
        this.ui.slice(art.sprite(this.ui.page,'PapaChampionPanel',left(champion.rect),champion.image!), [15,0,15,1]);
        this.ui.slice(art.sprite(this.ui.page,'PapaSelfRankPanel',left(self.rect),self.image!), [0,50,0,0]);
        for (const name of ['picChampionTitle', 'picIcon', 'picVertBar']) {
            const slot = art.control(page, name);
            art.sprite(this.ui.page, name, left(slot.rect), slot.image!);
        }
        const divider = this.ui.effectArt.clip(this.ui.page, 'colour_light01', [-480+shift,-320]);
        this.catalogMotion = { ageUs: 0, clips: [background, divider] };
        const [x,y,w,h] = art.rect(page,'lstSong');
        const listHeight = recordMessage ? h - 36 : h;
        const bounds: RectData = [x + shift,y,w + this.ui.menuExtra,listHeight];
        if (this.charts.length) {
            const list = this.list(this.ui.page, 'PapaSongList', bounds, this.charts.length * ROW_HEIGHT);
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
                    if (!mounted.has(index)) mounted.set(index,this.songRow(list,nativeRowWidth+this.ui.menuExtra,this.charts[index],index));
                }
            };
            list.scrollToOffset(new Vec2(0,this.listOffset),0);
            refresh();
            list.node.on(ScrollView.EventType.SCROLLING,refresh);
        } else {
            this.ui.source.caption(this.ui.page,'PapaCatalogStatus',[bounds[0],y + 115,bounds[2],55],
                '曲库暂无星动谱面',25);
        }
        if (recordMessage) art.caption(this.ui.page,'PapaSaveError',[bounds[0],y+listHeight+2,bounds[2],31],recordMessage,20);
        console.info(`[RM64_PAPA_PAGE] select charts=${this.charts.length} selected=${this.selected?.id ?? ''}`);
    }

    private songRow(list: ScrollView, width: number, chart: Chart, index: number): Node {
        const art = this.ui.source;
        const page = 'PaPaSongRow';
        const row = art.box(list.content!, `PapaChart:${chart.id}`, [480,320+index*ROW_HEIGHT,width,ROW_HEIGHT]);
        const selected = chart.id === this.selected?.id;
        const control = art.control(page,'btnSelection');
        const background = this.ui.atlasButton(art,row,'PapaChartHit',[480-width/2,320-ROW_HEIGHT/2,width,ROW_HEIGHT],
            selected ? control.pressed! : control.image!, () => {
                this.listOffset = Math.max(0,list.getScrollOffset().y);
                this.selected = chart;
                this.detail();
            },control.pressed);
        this.ui.slice(background,[60,0,198,0]);
        const place = ([x,y,w,h]: RectData): RectData => [480-width/2+x,320-ROW_HEIGHT/2+y,w,h];
        const cover = place(art.rect(page,'picSongCoverThumb'));
        const jacket = art.control(page,'picSongCoverThumbBG');
        art.sprite(row,'PapaCoverBacking',place(jacket.rect),jacket.image!).color = Color.BLACK;
        this.ui.coverRect(row,chart.cover,cover,'PapaCover');
        const line = (name: string, slot: string, value: string, color: Color) => {
            const model = art.control(page, slot);
            const [x,y,w,h] = model.rect;
            const label = art.caption(row,name,place([x,y,w+(slot === 'lblSongName' ? this.ui.menuExtra : 0),h]),value,model.font!);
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
            this.ui.levelArt.sprite(row,`PapaRating:${i}`,[start+i*step,y,glyphW,h],`${band}:${value[i]}`);
        }
    }

    detail(): void {
        this.phase = 'detail';
        const chart = this.selected;
        this.begin(() => this.select());
        this.ui.header('歌曲详情', () => this.select());
        const source = 'PaPaMusicInfo';
        const art = this.ui.source;
        for (const name of ['Picture7','Picture12','Picture11','Picture10','Picture9','Picture8','Picture6','Picture5',
            'Picture4','Picture22','Picture23','Picture24','Picture21','Picture20','Picture19','PicLevelBG']) {
            art.picture(this.ui.page,source,name);
        }
        art.picture(this.ui.page,source,'Picture27');
        this.ui.coverRect(this.ui.page,chart.cover,art.rect(source,'Picture27'),'PaPaDetailCover');
        art.text(this.ui.page,source,'LabelSongName',chart.title).color=GOLD;
        art.text(this.ui.page,source,'LabelSingerName',chart.artist);
        art.text(this.ui.page,source,'LabelDiff',`星动${levels[chart.difficulty]}`);
        art.caption(this.ui.page,'PapaDetailRating',art.rect(source,'PicLevelBG'),`Lv.${chart.rating}`,23);
        try {
            if (!chart.available) throw new Error('本地谱面或音轨文件缺失');
            const detail = this.port.detail(chart.id);
            const duration = `${Math.floor(detail.seconds / 60)}:${String(detail.seconds % 60).padStart(2, '0')}`;
            art.text(this.ui.page,source,'LabelSongTime',`时间 ${duration}`);
            art.text(this.ui.page,source,'LabelNote',`音符 ${detail.notes}`);
            const best = detail.history.best === null ? '暂无完曲' : `最高 ${detail.history.best} 分`;
            art.caption(this.ui.page,'PapaDetailHistory',[58,463,440,76],`本机成绩 · ${detail.history.runs} 次 · ${best}`,25);
            const start=art.control(source,'BtnStart');
            this.ui.atlasButton(art,this.ui.page,'PapaStart',start.rect,start.image!,() => this.start(chart, false),start.pressed);
            if (DEBUG && !this.fromSharedModes) {
                this.ui.textButton(this.ui.page,'PapaAuto',[570,582,248,44],'自动演奏',() => this.start(chart, true));
            }
            const more=art.control(source,'BtnMoreRank');
            this.ui.atlasButton(art,this.ui.page,'PapaHistory',more.rect,more.image!,
                () => {
                    this.phase = 'history';
                    this.ui.recordPage(chart, this.port, () => this.detail());
                },more.pressed);
            art.text(this.ui.page,source,'LabelMoreRank','本机成绩');
        } catch (error) {
            art.caption(this.ui.page,'PapaDetailError',[86,451,785,82],String(error),24);
        }
        console.info(`[RM64_PAPA_PAGE] detail chart=${chart.id} difficulty=${chart.difficulty}`);
    }

    returnToModes(): void {
        if (!this.fromSharedModes) { this.modes(); return; }
        this.ui.backAction = undefined;
        this.exitToModes?.();
    }

    private arenaRank(): void {
        this.phase = 'arena';
        this.begin(() => this.select());
        this.ui.header('擂台排行',() => this.select());
        this.ui.source.caption(this.ui.page,'PapaArenaUnavailable',[180,269,600,58],'本地模式暂未接入擂台排行',26);
        console.info('[RM64_PAPA_PAGE] arena');
    }

    private list(parent: Node, name: string, bounds: RectData, contents: number): ScrollView {
        const [, , width, height] = bounds;
        const surface=this.ui.source.box(parent,name,bounds);
        surface.addComponent(Mask).type=Mask.Type.GRAPHICS_RECT;
        const scroll=surface.addComponent(ScrollView);
        scroll.horizontal=false;
        scroll.elastic=false;
        const content=this.ui.source.box(surface,'Rows',[0,0,width,Math.max(height,contents)]);
        content.getComponent(UITransform)!.setAnchorPoint(0,1);
        content.setPosition(-width/2,height/2);
        scroll.content=content;
        return scroll;
    }
}
