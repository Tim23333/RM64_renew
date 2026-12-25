import { RoundSession } from './round-session';
import { ONLINE_DIFFICULTIES } from './online-port';
import type {
    BoardBounds, ClassicChart, ClassicDetail, ClassicEffectOptions, ClassicHistoryPage, ClassicHistorySort,
    ClassicOptions, ClassicRoundPort,
    ClassicSettings, OnlineClassicEntry, ResultCue, RoundPacket,
} from './round-session';
import type { EntryPresentation } from './classic-entry-view';

const RESUME_COUNTDOWN_MS = 3000;
// Fixed 1.8.4 Classic events 11–13: 500 ms enter, 3000 ms dialogue, 500 ms exit.
const ROLE_INTRO_US = 4_000_000;
const ROLELESS_OPENING_US = 1_000_000;
// Final visible interval ends after tick 90 of the ending animation.
export const FULL_COMBO_MS = 2730;
export type ClassicFinish = { readonly kind: 'all-combo' | 'all-perfect'; readonly elapsedMs: number };
export const SCORE_REVEAL_MS = 1800;
export const SCORE_ROLL_STEP_MS = 40;
export const DIFFICULTIES = ['简单', '一般', '困难', 'MX', 'SP'] as const;
export const CLASSIC_PAGE_SIZE = 100;
export const CLASSIC_ROW_HEIGHT = 135;
export const CLASSIC_LIST_HEIGHT = 480;
export type ClassicKeys = 4 | 5 | 6;
export type ClassicPage = 'catalog' | 'detail' | 'round';
export interface ClassicHistory {
    readonly sort: ClassicHistorySort;
    readonly data?: ClassicHistoryPage;
    readonly error?: string;
    scroll: number;
}
export interface ClassicFilters {
    filters: readonly { id: string; title: string; songIds: readonly string[] }[];
}
export interface ClassicCatalogSong {
    readonly display: ClassicChart;
    readonly charts: ReadonlyMap<number, ClassicChart>;
}

const NEXT_SPEED = { 1: 2, 2: 3, 3: 4, 4: 1 } as const;

const searchKey = (value: string) => value.normalize('NFKC').trim().toLowerCase();

/** Owns the navigation context. RoundSession owns the current native receipt and countdown. */
export class ClassicRoute {
    page: ClassicPage = 'catalog';
    detail: ClassicDetail | undefined;
    listPage = 0;
    listScroll = 0;
    difficulty = 0;
    selectedSongId?: string;
    query = '';
    filters?: ClassicFilters;
    filterId = 'all';
    error: string | undefined;
    settings: ClassicSettings | undefined;
    settingsError: string | undefined;
    options: ClassicOptions | undefined;
    optionsError: string | undefined;
    judgeOffsetError: string | undefined;
    history: ClassicHistory | undefined;
    readonly session: RoundSession;
    private onlineReturn?: 'detail' | 'catalog' | 'rank';
    private online?: { entry: OnlineClassicEntry; current: () => boolean };
    private loadingDrawn = 0;
    private completedLoadingDrawn = 0;
    private entryDraft?: { roundId: number; itemIds: number[] };
    private entryFailure?: string;
    private entryAccepted = 0;
    private entrance?: { roundId: number; elapsedUs: number };
    private ending?: { generation: number; kind: ClassicFinish['kind']; elapsedMs: number };
    private board: BoardBounds | undefined;
    private songs: readonly ClassicCatalogSong[] = [];
    private matchingSongs: readonly ClassicCatalogSong[] = [];
    private searchSongId?: string;
    private priorQuery = '';
    private resultCues?: { roundId: number; generation: number; lastTickMs: number; settled: boolean; silent: boolean };

    constructor(readonly keys: ClassicKeys, private readonly port: ClassicRoundPort) {
        this.session = new RoundSession(port);
    }

    get isPk(): boolean { return this.online?.entry.pkMatchId !== undefined; }

    beginOnline(entry: OnlineClassicEntry, detail: ClassicDetail, current: () => boolean): void {
        if (entry.keys !== this.keys || !ONLINE_DIFFICULTIES.includes(entry.difficulty) ||
                detail.id !== entry.chartId || detail.revision !== entry.chartRevision) {
            throw new Error('在线开局与所选谱面身份不一致');
        }
        this.online = { entry: Object.freeze({ ...entry }), current };
        this.detail = detail;
        this.page = 'detail';
        this.beginEntry();
    }

    load(): void {
        this.execute(() => {
            const bySong = new Map<string, { display: ClassicChart; charts: Map<number, ClassicChart> }>();
            for (const chart of this.port.catalog(this.keys)) {
                let song = bySong.get(chart.song);
                if (!song) {
                    song = { display: chart, charts: new Map() };
                    bySong.set(chart.song, song);
                }
                if (!song.charts.has(chart.difficulty)) song.charts.set(chart.difficulty, chart);
            }
            this.songs = Array.from(bySong.values());
            this.applyFilter();
        });
    }

    refreshSettings(): void {
        this.readSettings(() => this.port.settings());
    }

    cycleSpeed(): void {
        const current = this.settings;
        if (!current || this.page !== 'catalog') return;
        this.readSettings(() => this.port.setSpeed(NEXT_SPEED[current.speed]));
    }

    private readSettings(read: () => ClassicSettings): void {
        try {
            this.settings = read();
            this.settingsError = undefined;
        } catch (error) {
            this.settingsError = error instanceof Error ? error.message : String(error);
        }
    }

    get hasSongs(): boolean { return this.songs.length > 0; }
    get listCount(): number { return this.matchingSongs.length; }

    get listPages(): number { return Math.ceil(this.listCount / CLASSIC_PAGE_SIZE); }

    get pageSongs(): readonly ClassicCatalogSong[] {
        const start = this.listPage * CLASSIC_PAGE_SIZE;
        return this.matchingSongs.slice(start, start + CLASSIC_PAGE_SIZE);
    }

    setDifficulty(value: number): void {
        this.difficulty = value;
    }

    setFilters(data?: ClassicFilters): void {
        this.filters = data;
        if (this.filterId !== 'all' && !data?.filters.some(row => row.id === this.filterId)) this.setFilter('all');
        else this.applyFilter();
    }

    setFilter(id: string): void {
        if (this.filterId === id) return;
        this.filterId = id;
        this.listPage = 0;
        this.listScroll = 0;
        this.searchSongId = undefined;
        this.applyFilter();
    }

    turnPage(page: number): void {
        if (page < 0 || page >= this.listPages || page === this.listPage) return;
        this.listPage = page;
        this.listScroll = 0;
    }

    setListScroll(offset: number): void {
        const rows = Math.min(CLASSIC_PAGE_SIZE, this.listCount - this.listPage * CLASSIC_PAGE_SIZE);
        const upper = Math.max(0, rows * CLASSIC_ROW_HEIGHT - CLASSIC_LIST_HEIGHT);
        this.listScroll = Math.min(upper, Math.max(0, offset));
    }

    findNext(query: string): 'found' | 'empty' | 'missing' {
        this.query = query;
        const key = searchKey(query);
        if (key !== this.priorQuery) {
            this.searchSongId = undefined;
            this.priorQuery = key;
        }
        if (!key) return 'empty';
        const matching = this.matchingSongs;
        const cursor = this.searchSongId === undefined ? -1 :
            matching.findIndex(song => song.display.song === this.searchSongId);
        for (let n = 1; n <= matching.length; ++n) {
            const index = (cursor + n) % matching.length;
            const { display: chart, charts } = matching[index];
            if (!charts.has(this.difficulty) || !searchKey(chart.title).includes(key)) continue;
            this.searchSongId = chart.song;
            this.listPage = Math.floor(index / CLASSIC_PAGE_SIZE);
            this.setListScroll((index % CLASSIC_PAGE_SIZE) * CLASSIC_ROW_HEIGHT);
            this.selectedSongId = chart.song;
            return 'found';
        }
        return 'missing';
    }

    private applyFilter(): void {
        const filter = this.filterId === 'all' ? undefined : this.filters?.filters.find(row => row.id === this.filterId);
        const songIds = filter && new Set(filter.songIds);
        this.matchingSongs = songIds ? this.songs.filter(song => songIds.has(song.display.song)) : this.songs;
        this.listPage = Math.min(this.listPage, Math.max(0, this.listPages - 1));
        this.setListScroll(this.listScroll);
    }

    get packet(): RoundPacket | undefined { return this.session.current; }

    selectById(id: string): boolean {
        if (this.page !== 'catalog' || this.online || this.error) return false;
        const song = this.songs.find(row => Array.from(row.charts.values()).some(chart => chart.id === id));
        const chart = song && Array.from(song.charts.values()).find(item => item.id === id);
        if (!song || !chart) return false;
        if (!this.matchingSongs.includes(song)) this.setFilter('all');
        const index = this.matchingSongs.indexOf(song);
        this.setDifficulty(chart.difficulty);
        this.turnPage(Math.floor(index / CLASSIC_PAGE_SIZE));
        this.setListScroll(index % CLASSIC_PAGE_SIZE * CLASSIC_ROW_HEIGHT);
        this.select(chart);
        return !this.error && this.detail?.id === id;
    }

    select(chart: ClassicChart): void {
        this.execute(() => {
            this.detail = this.port.detail(chart.id);
            this.selectedSongId = chart.song;
            this.page = 'detail';
        });
        if (this.page === 'detail' && !this.error) {
            this.options = undefined;
            this.readOptions(() => this.port.classicOptions());
        }
    }

    setOptions(options: ClassicEffectOptions): void {
        if (this.page !== 'detail') return;
        this.readOptions(() => this.port.setClassicOptions(options));
    }

    setJudgeOffset(valueMs: number): void {
        const packet = this.packet;
        if (this.page !== 'round' || packet?.state !== 'paused' || this.session.countdownAction) return;
        try {
            if (this.session.setJudgeOffset(valueMs) === packet) {
                throw new Error('延迟设置回执已失效');
            }
            this.judgeOffsetError = undefined;
        } catch (error) {
            this.judgeOffsetError = error instanceof Error ? error.message : String(error);
        }
    }

    private readOptions(read: () => ClassicOptions): void {
        try {
            this.options = read();
            this.optionsError = undefined;
        } catch (error) {
            this.optionsError = error instanceof Error ? error.message : String(error);
        }
    }

    beginEntry(): void {
        if (this.page !== 'detail' || !this.detail?.available) return;
        this.execute(() => this.prepareRound());
    }

    loadingPresented(roundId: number): void {
        const packet = this.packet;
        if (this.page !== 'round' || packet?.roundId !== roundId) return;
        if (packet.state === 'loading') this.loadingDrawn = roundId;
        if (packet.state === 'entry' && packet.loading?.phase === 'complete') this.completedLoadingDrawn = roundId;
    }

    get entryPresentation(): EntryPresentation | undefined {
        if (this.page !== 'round') return;
        const packet = this.packet;
        if (this.error || !packet || packet.state === 'failed' || packet.state === 'quit') {
            return { kind: 'failed', message: this.error || packet?.error || '本局准备已结束' };
        }
        if (packet.state === 'loading' || (this.isPk && !packet.entry && packet.state === 'confirming')) {
            return { kind: 'loading', progress: packet.loading };
        }
        if (packet.state === 'entry' && packet.loading?.phase === 'complete' && this.completedLoadingDrawn !== packet.roundId) {
            return { kind: 'loading', progress: packet.loading };
        }
        if ((packet.state === 'entry' || packet.state === 'confirming') && packet.entry &&
                this.entryDraft?.roundId === packet.roundId) {
            return { kind: 'items', role: packet.entry.role, items: packet.entry.items, wallet: packet.entry.wallet,
                itemIds: this.entryDraft.itemIds, busy: packet.state === 'confirming' || packet.entryPurchasePending,
                closeCancelsRound: !!packet.pkItems, paid: !!packet.entryPurchases, error: this.entryFailure || packet.entryError };
        }
        if (packet.state === 'ready' && packet.selectedRole && this.entryAccepted === packet.roundId) {
            const elapsedUs = this.entrance?.elapsedUs ?? 0;
            if (elapsedUs < ROLE_INTRO_US) {
                return { kind: 'role', role: packet.selectedRole, elapsedUs, durationUs: ROLE_INTRO_US };
            }
        }
    }

    toggleEntryItem(itemId: number): void {
        const draft = this.activeEntryDraft();
        const item = this.packet?.entry?.items.find(row => row.id === itemId);
        if (!draft || !item?.enabled || item.count <= 0) return;
        draft.itemIds = draft.itemIds.includes(itemId) ? draft.itemIds.filter(id => id !== itemId) : [...draft.itemIds, itemId];
        this.entryFailure = undefined;
    }

    purchaseEntryItem(buyId: number): void {
        if (!this.packet?.entryPurchases || !this.activeEntryDraft()) return;
        this.execute(() => this.session.purchaseEntryItem(buyId));
    }

    confirmEntry(useItems = true): void {
        const draft = this.activeEntryDraft();
        if (!draft) return;
        try {
            const previous = this.packet;
            const receipt = this.session.confirmEntry({
                itemIds: useItems && !this.packet?.entryPurchases ? [...draft.itemIds] : [],
                usePurchasedItems: useItems,
            });
            if (receipt === previous) throw new Error('开局确认回执已失效');
            this.entryAccepted = receipt.state === 'confirming' || receipt.state === 'ready' ? receipt.roundId : 0;
            this.entryFailure = undefined;
        } catch (error) {
            this.entryFailure = error instanceof Error ? error.message : String(error);
        }
    }

    private activeEntryDraft() {
        const packet = this.packet;
        return this.page === 'round' && packet?.state === 'entry' && !packet.entryPurchasePending && packet.entry &&
            (packet.loading?.phase !== 'complete' || this.completedLoadingDrawn === packet.roundId) &&
            this.entryDraft?.roundId === packet.roundId ? this.entryDraft : undefined;
    }

    update(elapsedMs: number, board: BoardBounds): void {
        const state = this.packet?.state;
        if (this.page !== 'round' || state === 'failed' || state === 'quit' || this.error) return;
        if (state === 'result' && this.packet?.recordState !== 'saving') return;
        if (state === 'loading' && this.loadingDrawn !== this.packet!.roundId) return;
        this.execute(() => {
            const boardChanged = !this.board || board.left !== this.board.left || board.top !== this.board.top ||
                board.right !== this.board.right || board.bottom !== this.board.bottom ||
                board.pause.left !== this.board.pause.left || board.pause.top !== this.board.pause.top ||
                board.pause.right !== this.board.pause.right || board.pause.bottom !== this.board.pause.bottom ||
                board.st.left !== this.board.st.left || board.st.top !== this.board.st.top ||
                board.st.right !== this.board.st.right || board.st.bottom !== this.board.st.bottom;
            if (this.session.countdownAction) {
                if (boardChanged) {
                    this.session.setBoard(board);
                    this.board = board;
                }
                this.session.updateCountdown(elapsedMs);
                return;
            }
            const packet = this.session.poll();
            if (packet.state === 'entry') {
                if (!packet.entry) throw new Error('道具页未收到局前数据');
                this.entryAccepted = 0;
                if (this.entryDraft?.roundId !== packet.roundId) {
                    this.entryDraft = { roundId: packet.roundId, itemIds: [] };
                }
                return;
            }
            if (packet.state === 'ready' && this.awaitingEntrance(packet, elapsedMs)) return;
            if (packet.state === 'playing' && boardChanged) {
                this.session.command('pause');
                return;
            }
            if ((packet.state === 'ready' || packet.state === 'paused') && boardChanged) {
                this.session.setBoard(board);
                this.board = board;
            }
            if (packet.state === 'ready') {
                this.session.command('start');
            }
            if (packet.core?.ending !== 1) this.ending = undefined;
            else if (packet.state === 'playing') {
                const { generation, stats: { grades } } = packet.core;
                if (this.ending?.generation !== generation) {
                    const allPerfect = grades[4] === 0 && grades[5] === 0 && grades.slice(0, 4).some(grade => grade > 0);
                    this.ending = { generation, kind: allPerfect ? 'all-perfect' : 'all-combo', elapsedMs: 0 };
                } else {
                    this.ending.elapsedMs += elapsedMs;
                    if (this.ending.elapsedMs >= FULL_COMBO_MS) this.session.command('fullCombo');
                }
            }
        });
    }

    get finishPresentation(): ClassicFinish | undefined {
        const core = this.packet?.core;
        return core?.ending === 1 && this.ending?.generation === core.generation ? this.ending : undefined;
    }

    private awaitingEntrance(packet: RoundPacket, elapsedMs: number): boolean {
        if (this.isPk && !packet.pkItems) return false;
        if (this.entryAccepted !== packet.roundId) throw new Error('本局尚未确认道具与角色');
        const durationUs = packet.selectedRole ? ROLE_INTRO_US : ROLELESS_OPENING_US;
        if (this.entrance?.roundId !== packet.roundId) {
            this.entrance = { roundId: packet.roundId, elapsedUs: 0 };
            return true;
        }
        this.entrance.elapsedUs = Math.min(durationUs, this.entrance.elapsedUs + Math.round(elapsedMs * 1000));
        return this.entrance.elapsedUs < durationUs;
    }

    pause(): void {
        if (this.packet?.state === 'playing') this.execute(() => { this.session.command('pause'); });
    }

    resume(board: BoardBounds): void {
        const state = this.packet?.state;
        if ((state !== 'paused' && state !== 'pausing') || this.session.countdownAction) return;
        this.execute(() => {
            this.session.setBoard(board);
            this.board = board;
            this.session.beginResumeCountdown(RESUME_COUNTDOWN_MS);
        });
    }

    cancelResumeCountdown(): void {
        if (this.session.countdownAction === 'resume') {
            this.execute(() => { this.session.cancelResumeCountdown(); });
        }
    }

    restart(): void {
        if (this.isPk) return;
        const paused = this.packet?.state === 'paused';
        if (!paused && !this.canUseResult) return;
        this.silenceResult();
        this.execute(() => {
            if (paused) this.session.command('quit');
            this.session.close();
            this.prepareRound();
        });
    }

    reselectResult(): void {
        if (!this.canUseResult) return;
        this.silenceResult();
        this.execute(() => {
            this.session.close();
            if (this.online) this.onlineReturn = 'catalog';
            else this.page = 'catalog';
        });
    }

    takeOnlineReturn() {
        const action = this.onlineReturn;
        this.onlineReturn = undefined;
        return action;
    }

    showHistory(): void {
        if (!this.detail || this.history || (this.page !== 'detail' && !this.canUseResult)) return;
        this.silenceResult();
        if (this.online) {
            this.onlineReturn = 'rank';
            return;
        }
        this.history = { sort: 'score', scroll: 0 };
        this.readHistory(0);
    }

    sortHistory(sort: ClassicHistorySort): void {
        if (!this.history || sort === this.history.sort) return;
        this.history = { sort, scroll: 0 };
        this.readHistory(0);
    }

    nextHistoryPage(): boolean {
        const state = this.history;
        if (!state?.data || state.error || state.data.items.length >= state.data.total) return false;
        this.readHistory(state.data.items.length);
        return true;
    }

    reloadHistory(): void {
        if (!this.history) return;
        this.history = { sort: this.history.sort, scroll: 0 };
        this.readHistory(0);
    }

    private readHistory(offset: number): void {
        const state = this.history!;
        const chart = this.detail!;
        try {
            const data = this.port.historyPage(chart.id, chart.revision, state.sort, offset);
            const { scope } = data;
            if (scope.chart !== chart.id || scope.song !== chart.song || scope.revision !== chart.revision ||
                    scope.keys !== chart.keys || scope.difficulty !== chart.difficulty || scope.mode !== 0) {
                throw new Error('本机记录回执与当前谱面不一致');
            }
            if (data.sort !== state.sort || data.offset !== offset) throw new Error('本机记录分页回执不一致');
            if (offset && (state.data!.total !== data.total || state.data!.best !== data.best)) {
                throw new Error('本机记录已更新，请刷新列表');
            }
            this.history = { sort: state.sort, scroll: state.scroll, data: offset
                ? { ...data, offset: 0, items: [...state.data!.items, ...data.items] } : data };
        } catch (error) {
            this.history = { ...state, error: error instanceof Error ? error.message : String(error) };
        }
    }

    activateSuperTime(): void {
        if (this.packet?.state === 'playing' && this.packet.core?.st.ready) {
            this.execute(() => { this.session.command('st'); });
        }
    }

    retrySave(): void {
        if (this.packet?.recordState === 'save-failed') {
            this.execute(() => { this.session.command('retrySave'); });
        }
    }

    /** Returns true when the parent should show the mode picker. */
    back(): boolean {
        if (this.history) {
            this.history = undefined;
            return false;
        }
        if (this.page === 'round' && this.error) {
            this.leaveRound();
            return false;
        }
        this.error = undefined;
        if (this.online && this.page !== 'round') { this.onlineReturn = 'detail'; return false; }
        if (this.page === 'catalog') return true;
        if (this.page === 'detail') this.page = 'catalog';
        else {
            const state = this.packet?.state;
            if (state === 'playing') this.pause();
            else if (state === 'paused') return false;
            else if (state !== 'pausing') this.leaveRound();
        }
        return false;
    }

    leaveRound(): void {
        const packet = this.packet;
        if (this.page !== 'round' || packet?.recordState === 'saving') return;
        this.silenceResult();
        this.execute(() => {
            if (packet && (packet.state === 'loading' || packet.state === 'entry' || packet.state === 'confirming' ||
                packet.state === 'ready' || packet.state === 'starting' || packet.state === 'paused' ||
                packet.state === 'pausing' || (this.error && packet.state === 'playing'))) {
                this.session.command('quit');
            }
            this.session.close();
            if (this.online) this.onlineReturn = 'detail';
            else {
                const chart = this.detail!;
                this.page = 'detail';
                this.detail = this.port.detail(chart.id);
            }
        });
    }

    dispose(): void {
        this.silenceResult();
        this.session.close();
    }

    updateResultCues(ageMs: number): void {
        if (this.history) return;
        const cues = this.currentResultCues();
        if (!cues || cues.silent || cues.settled) return;
        if (ageMs >= SCORE_REVEAL_MS) {
            cues.settled = true;
            this.resultCue('resultRatingCue');
        } else if (ageMs - cues.lastTickMs > SCORE_ROLL_STEP_MS) {
            cues.lastTickMs = ageMs;
            this.resultCue('resultTickCue');
        }
    }

    silenceResult(): void {
        const cues = this.currentResultCues();
        if (!cues || cues.silent) return;
        cues.silent = true;
        this.resultCue('stopResultCues');
    }

    private currentResultCues() {
        const packet = this.packet;
        if (this.page !== 'round' || packet?.state !== 'result' || packet.core?.result?.outcome !== 0) return;
        const { roundId, core: { generation } } = packet;
        if (this.resultCues?.roundId !== roundId || this.resultCues.generation !== generation) {
            this.resultCues = { roundId, generation, lastTickMs: 0, settled: false, silent: false };
        }
        return this.resultCues;
    }

    private resultCue(action: ResultCue): void {
        try {
            this.session.signalResultCue(action);
        } catch (error) {
            this.resultCues!.silent = true;
            console.warn('[RM64_RESULT_CUE_FAILED]', action, String(error));
        }
    }

    private get canUseResult(): boolean {
        const packet = this.packet;
        return this.page === 'round' && packet?.state === 'result' && packet.recordState !== 'saving';
    }

    private prepareRound(): void {
        if (this.online && !this.online.current()) throw new Error('在线会话或所选谱面已改变，请返回详情重新选择');
        this.onlineReturn = undefined;
        this.page = 'round';
        this.judgeOffsetError = undefined;
        this.ending = undefined;
        this.board = undefined;
        this.loadingDrawn = 0;
        this.completedLoadingDrawn = 0;
        this.entryDraft = undefined;
        this.entryFailure = undefined;
        this.entryAccepted = 0;
        this.entrance = undefined;
        this.session.prepare({ chartId: this.detail!.id, ...(this.online ? { online: this.online.entry } : {}) });
    }

    private execute(action: () => void): void {
        try {
            action();
            this.error = undefined;
        } catch (error) {
            this.error = error instanceof Error ? error.message : String(error);
        }
    }
}
