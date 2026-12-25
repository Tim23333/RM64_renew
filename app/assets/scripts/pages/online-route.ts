import { nextOnlineTicket, samePartition, supportedChart } from './online-port';
import type { OnlineClassicEntry } from './round-session';
import type {
    CatalogSong, OnlineCatalog, OnlineChart, OnlineCover, OnlineDetail, OnlineFailure, OnlinePort, OnlineQuery,
    OnlineRank, OnlineReply, OnlineState, OnlineTag, OnlineTicket, OnlineHistory, OnlineOutbox, OnlineQueuedRun, OnlineDifficulty,
} from './online-port';

export type RecordsPage = 'history' | 'outbox';
export type OnlinePage = 'closed' | 'signin' | 'catalog' | 'detail' | 'rank' | RecordsPage;
type Operation = 'login' | 'logout' | 'catalog' | 'detail' | 'rank' | 'tags' | 'favorite' | RecordsPage | 'retryResult';
const INITIAL_QUERY: OnlineQuery = { keys: 4, difficulty: 'ez', q: '' };
export const CATALOG_LIMIT = 100;
export const RANK_LIMIT = 25;
export const RECORDS_LIMIT = 25;
export const VARIANT_LIMIT = 30;

function localError(code: string, message: string): OnlineFailure { return { origin: 'local', code, message }; }
function sameQuery(a: OnlineQuery, b: OnlineQuery): boolean {
    const tags = a.tagIds ?? [], otherTags = b.tagIds ?? [];
    return a.keys === b.keys && a.difficulty === b.difficulty && a.q === b.q && a.category === b.category &&
        a.ratingMin === b.ratingMin && a.ratingMax === b.ratingMax &&
        tags.length === otherTags.length && tags.every(id => otherTags.includes(id));
}
function sameChart(a: OnlineChart, b: OnlineChart): boolean {
    return samePartition(a, b) && a.songId === b.songId && a.songVersionId === b.songVersionId &&
        a.keys === b.keys && a.difficulty === b.difficulty && a.mode === b.mode && a.format === b.format;
}

/** Owns page and request identity only. HTTPS and the native login window belong to OnlinePort. */
export class OnlineRoute {
    state: OnlineState;
    page: OnlinePage = 'closed';
    query: OnlineQuery = INITIAL_QUERY;
    catalog?: OnlineCatalog;
    detail?: OnlineDetail;
    rank?: OnlineRank;
    rankScroll = 0;
    history?: OnlineHistory;
    outbox?: OnlineOutbox;
    recordsNotice = '';
    private outboxTrail: readonly string[] = [];
    private outboxAfter = '';
    variantPage?: number;
    error?: OnlineFailure;
    notice = '';
    listScroll = 0;
    selectedSongId?: string;
    tags?: readonly OnlineTag[];
    private rankVisit?: { readonly classic?: OnlineClassicEntry };
    private favoritesChanged = false;
    private accountSettings = false;

    private pending?: { ticket: OnlineTicket; operation: Operation };
    private repeat?: () => void;

    constructor(private readonly port: OnlinePort, private readonly changed: () => void) {
        this.state = port.state();
    }

    get busy(): boolean { return this.pending !== undefined; }
    get loadingTags(): boolean { return this.pending?.operation === 'tags'; }
    get canRetry(): boolean { return this.repeat !== undefined; }

    get canStartClassic(): boolean {
        const chart = this.detail?.selection;
        return this.page === 'detail' && this.variantPage === undefined && !this.busy &&
            this.state.enabled && this.state.auth.phase === 'authenticated' && !!chart && supportedChart(chart);
    }

    freezeClassicEntry(): OnlineClassicEntry | undefined {
        if (!this.canStartClassic || !this.detail) return;
        const { song, selection: chart, charts } = this.detail;
        if (song.songId !== chart.songId || song.songVersionId !== chart.songVersionId ||
                !charts.some(candidate => sameChart(candidate, chart))) return;
        return Object.freeze({ epoch: this.state.auth.epoch, songId: chart.songId, songVersionId: chart.songVersionId,
            chartId: chart.chartId, chartRevision: chart.chartRevision,
            scoringProfile: chart.scoringProfile, judgementMode: chart.judgementMode, keys: chart.keys as 4 | 5 | 6,
            difficulty: chart.difficulty as OnlineDifficulty });
    }

    matchesClassicEntry(entry: OnlineClassicEntry): boolean {
        const current = this.freezeClassicEntry();
        return !!current && (Object.keys(current) as (keyof OnlineClassicEntry)[]).every(key => current[key] === entry[key]);
    }

    returnFromClassic(entry: OnlineClassicEntry, target: 'detail' | 'catalog'): void {
        if (target === 'catalog' && this.matchesClassicEntry(entry)) this.back();
    }

    showClassicRank(entry: OnlineClassicEntry): boolean {
        if (!this.state.authenticatedCaps.rank || !this.matchesClassicEntry(entry)) return false;
        this.openRank(entry);
        return true;
    }

    ownsClassicRank(entry: OnlineClassicEntry): boolean {
        return this.page === 'rank' && this.rankVisit?.classic === entry && this.state.auth.epoch === entry.epoch;
    }

    setAccountSettings(visible: boolean): void {
        this.accountSettings = visible;
        if (visible) {
            this.state = this.port.state();
            this.error = undefined;
        } else if (this.pending?.operation === 'login') this.invalidate();
    }

    setEndpoint(host: string, port: number): string | undefined {
        try {
            const next = this.port.setEndpoint(host, port);
            if (next.endpointError) return next.endpointError;
            this.error = undefined;
            if (next.auth.epoch !== this.state.auth.epoch) this.clearAccount();
            this.applyState(next);
            return undefined;
        } catch {
            return '服务器设置未保存，请重试';
        }
    }

    open(): boolean {
        this.state = this.port.state();
        if (!this.state.enabled || this.page !== 'closed') return false;
        this.page = this.state.auth.phase === 'authenticated' ? 'catalog' : 'signin';
        if (this.page === 'catalog') this.loadCatalog(0);
        else this.changed();
        return true;
    }

    /** Called by the platform when login, refresh, expiry or account ownership changes. */
    applyState(next: OnlineState): void {
        if (next.auth.epoch < this.state.auth.epoch) return;
        const action = this.pending;
        if (next.enabled && (action?.operation === 'login' || action?.operation === 'logout' &&
                (next.auth.epoch === action.ticket.epoch || next.auth.phase === 'guest' || next.auth.phase === 'expired'))) {
            // STATE may arrive before the auth reply. Keep the action ticket until the matching result.
            this.state = next;
            this.changed();
            return;
        }
        const prior = this.state;
        this.state = next;
        if (this.page === 'closed') {
            if (this.accountSettings) this.changed();
            return;
        }
        if (!next.enabled) {
            this.close();
            return;
        }
        const phase = next.auth.phase;
        const switched = next.auth.epoch !== prior.auth.epoch;
        if (switched || phase === 'guest' || phase === 'expired') this.clearAccount();
        if (phase === 'guest' || phase === 'expired') this.page = 'signin';
        if (phase === 'authenticated' && (switched || this.page === 'signin')) {
            this.page = 'catalog';
            this.loadCatalog(0);
        } else this.changed();
    }

    async login(from: 'modes' | 'online' | 'settings' = 'online'): Promise<void> {
        if (!(from === 'settings' ? this.accountSettings : this.page === 'signin') ||
                this.busy || !this.state.enabled || this.state.auth.phase === 'refreshing') return;
        const ticket = this.begin('login');
        try {
            const pending = this.port.openLogin({ ...ticket, from });
            this.changed();
            const reply = await pending;
            if (!this.finishAuth(ticket, reply.requestId, reply.epoch)) return;
            if (reply.outcome === 'cancelled' && from === 'modes') {
                this.close();
                return;
            }
            if (reply.error) this.fail(reply.error, () => void this.login(from));
            else if (reply.state?.auth.epoch === reply.epoch) this.applyState(reply.state);
            else if (reply.outcome === 'authenticated') this.fail(localError('auth_scope', '账号回执已失效'));
            else this.changed();
        } catch {
            if (this.finishAuth(ticket)) this.fail(localError('login_window', '无法打开联网登录'), () => void this.login(from));
        }
    }

    async logout(): Promise<void> {
        if ((this.page === 'closed' && !this.accountSettings) || this.pending?.operation === 'logout') return;
        this.clearAccount();
        if (this.page !== 'closed') this.page = 'signin';
        const ticket = this.begin('logout');
        try {
            const pending = this.port.logout(ticket.requestId, ticket.epoch);
            this.changed();
            const reply = await pending;
            if (this.finishAuth(ticket, reply.requestId, reply.epoch)) {
                if ('error' in reply) this.fail(reply.error, () => void this.logout());
                else if (reply.state.auth.epoch === reply.epoch) this.applyState(reply.state);
                else this.fail(localError('auth_scope', '账号回执已失效'));
            }
        } catch {
            if (this.finishAuth(ticket)) this.fail(localError('logout_failed', '退出登录失败，请重试'), () => void this.logout());
        }
    }

    filter(query: OnlineQuery): void {
        if (this.page !== 'catalog' || this.state.auth.phase !== 'authenticated') return;
        const next = { ...query, q: query.q.normalize('NFKC').trim() };
        if (sameQuery(this.query, next) && this.catalog) return;
        this.catalog = undefined;
        this.listScroll = 0;
        this.selectedSongId = undefined;
        this.notice = '';
        this.query = next;
        this.loadCatalog(0);
    }

    catalogPage(offset: number): void {
        if (this.page !== 'catalog' || this.busy || !this.catalog) return;
        if (offset < 0 || offset >= this.catalog.total || offset === this.catalog.offset) return;
        this.notice = '';
        this.loadCatalog(offset);
    }

    refreshCatalog(): void {
        if (this.page === 'catalog' && !this.busy) this.loadCatalog(this.catalog?.offset ?? 0, true);
    }

    readTags(): void {
        if (this.page !== 'catalog' || !this.state.authenticatedCaps.tags) return;
        void this.read('tags', ticket => this.port.tags(ticket), data => { this.tags = data.items; }, () => this.readTags());
    }

    toggleFavorite(): void {
        if (this.page !== 'detail' || !this.detail || this.busy || !this.state.authenticatedCaps.favorites) return;
        const detail = this.detail;
        const { songId, favorite } = detail.song;
        void this.read('favorite', ticket => this.port.favorite({ ...ticket, songId, favorite: !favorite }), data => {
            if (data.songId !== songId || data.favorite !== !favorite) {
                this.fail(localError('favorite_scope', '收藏回执与当前歌曲不一致'));
                return;
            }
            if (!this.detail) return;
            this.detail = { ...this.detail, song: { ...this.detail.song, favorite: data.favorite } };
            if (this.catalog) this.catalog = { ...this.catalog, items: this.catalog.items.map(song =>
                song.songId === songId ? { ...song, favorite: data.favorite } : song) };
            this.favoritesChanged = this.query.category === 'favorites';
        }, () => this.toggleFavorite());
    }

    requestCover(coverKey: string, accept: (result: OnlineCover | { error: OnlineFailure }) => void): () => void {
        const page = this.page;
        const scope = () => page === 'catalog' ? this.catalog : page === 'rank' ? this.rankVisit : this.detail;
        const snapshot = scope();
        const ticket = nextOnlineTicket(this.state.auth.epoch);
        let pending = true;
        const current = () => this.page === page && scope() === snapshot && this.state.auth.phase === 'authenticated' &&
            this.state.auth.epoch === ticket.epoch;
        void this.port.cover({ ...ticket, coverKey }).then(reply => {
            if (!pending) return;
            pending = false;
            if (!current() || reply.requestId !== ticket.requestId || reply.epoch !== ticket.epoch) return;
            if ('error' in reply) accept(reply);
            else if (reply.coverKey === coverKey) accept(reply);
        }).catch(() => {
            if (!pending) return;
            pending = false;
            if (current()) accept({ error: localError('cover_bridge', '曲绘读取失败') });
        });
        return () => {
            if (!pending) return;
            pending = false;
            this.port.cancel(ticket.requestId);
        };
    }

    supportsSlot(keys: OnlineQuery['keys'], difficulty: OnlineQuery['difficulty']): boolean {
        return this.state.authenticatedCaps.slots?.some(slot => slot.keys === keys && slot.difficulty === difficulty) ?? true;
    }

    selectKeys(keys: OnlineQuery['keys']): void {
        const { difficulty } = this.query;
        const next = this.supportsSlot(keys, difficulty) ? difficulty :
            this.state.authenticatedCaps.slots?.find(slot => slot.keys === keys)?.difficulty;
        if (next) this.filter({ ...this.query, keys, difficulty: next });
    }

    select(song: CatalogSong): void {
        const snapshot = this.catalog;
        if (this.page !== 'catalog' || !snapshot || !snapshot.items.includes(song)) return;
        this.selectedSongId = song.songId;
        const { keys, difficulty } = snapshot.query;
        void this.read('detail', ticket => this.port.detail({
            ...ticket, keys, difficulty, catalogRevision: snapshot.catalogRevision, songId: song.songId,
            selection: song.selection,
        }), data => {
            if (data.catalogRevision !== snapshot.catalogRevision) return this.reloadCatalog();
            if (data.song.songId !== song.songId || data.song.songVersionId !== song.songVersionId ||
                !sameChart(data.selection, song.selection) || !data.charts.some(chart => sameChart(chart, data.selection))) {
                return this.fail(localError('selection_changed', '所选谱面已更新，请刷新曲库'), () => this.loadCatalog(0));
            }
            this.detail = data;
            this.page = 'detail';
        }, () => this.select(song));
    }

    chooseVariant(page: number): void {
        if (this.page !== 'detail' || !this.detail || page < 0 ||
            page > 0 && page * VARIANT_LIMIT >= this.detail.charts.length) return;
        this.variantPage = page;
        this.changed();
    }

    selectVariant(chart: OnlineChart): void {
        if (this.variantPage === undefined || !this.detail?.charts.includes(chart)) return;
        this.detail = { ...this.detail, selection: chart };
        this.variantPage = undefined;
        this.changed();
    }

    showRank(): void {
        if (this.page !== 'detail' || !this.detail || this.variantPage !== undefined ||
            !this.state.authenticatedCaps.rank || this.state.auth.phase !== 'authenticated') return;
        this.openRank();
    }

    private openRank(classic?: OnlineClassicEntry): void {
        this.rankVisit = { classic };
        this.page = 'rank';
        this.loadRank(0);
    }

    nextRankPage(): void {
        const rank = this.rank;
        if (this.page !== 'rank' || this.busy || this.error || !rank || rank.items.length >= rank.total) return;
        this.loadRank(rank.items.length);
    }

    refreshRank(): void {
        if (this.page === 'rank' && !this.busy && this.state.auth.phase === 'authenticated') this.loadRank(0);
    }

    showRecords(page: RecordsPage): void {
        if (this.state.auth.phase !== 'authenticated' || (this.page === 'catalog' && this.busy) || this.page === page ||
                (this.page !== 'catalog' && this.page !== 'history' && this.page !== 'outbox') ||
                (page === 'history' && !this.state.authenticatedCaps.history)) return;
        this.invalidate();
        this.clearRecords();
        this.page = page;
        this.refreshRecords();
    }

    refreshRecords(): void {
        if (this.busy || this.state.auth.phase !== 'authenticated') return;
        this.recordsNotice = '';
        if (this.page === 'history') this.loadHistory(this.history?.offset ?? 0);
        else if (this.page === 'outbox') this.loadOutbox(this.outboxAfter, this.outboxTrail);
    }

    historyPage(offset: number): void {
        if (this.page === 'history' && !this.busy && this.history && offset >= 0 && offset < this.history.total)
            this.loadHistory(offset);
    }

    get outboxPageNumber(): number { return this.outboxTrail.length + 1; }

    stepOutbox(forward: boolean): void {
        if (this.page !== 'outbox' || this.busy || !this.outbox) return;
        if (forward && this.outbox.hasMore) {
            this.loadOutbox(this.outbox.items[this.outbox.items.length - 1].runId, [...this.outboxTrail, this.outboxAfter]);
        } else if (!forward && this.outboxTrail.length) {
            this.loadOutbox(this.outboxTrail[this.outboxTrail.length - 1], this.outboxTrail.slice(0, -1));
        }
    }

    retryQueued(row: OnlineQueuedRun): void {
        if (this.page !== 'outbox' || this.busy || !row.canRetry || !this.outbox?.items.includes(row)) return;
        this.recordsNotice = '';
        void this.read('retryResult', ticket => this.port.retryResult({ ...ticket, runId: row.runId, revision: row.revision }),
            next => {
                if (next.runId !== row.runId) return this.fail(localError('result_scope', '成绩回执与所选记录不一致'));
                const queue = this.outbox!;
                const terminal = next.state === 'confirmed' || next.state === 'deleted';
                this.recordsNotice = next.state === 'confirmed' ? '服务器已确认该局' : next.state === 'deleted' ? '该局已被服务端删除' : '';
                this.outbox = { ...queue, items: terminal ? queue.items.filter(item => item !== row) :
                    queue.items.map(item => item === row ? next : item) };
                if (terminal) this.loadOutbox(this.outboxAfter, this.outboxTrail);
            }, () => this.retryQueued(row));
    }

    private loadHistory(offset: number): void {
        void this.read('history', ticket => this.port.history({ ...ticket, offset, limit: RECORDS_LIMIT }), data => {
            if (data.offset !== offset || data.limit !== RECORDS_LIMIT)
                return this.fail(localError('history_page', '在线历史回执与当前页不一致'), () => this.loadHistory(offset));
            if (offset > 0 && offset >= data.total)
                return this.loadHistory(Math.max(0, Math.ceil(data.total / RECORDS_LIMIT) - 1) * RECORDS_LIMIT);
            this.history = data;
        }, () => this.loadHistory(offset));
    }

    private loadOutbox(after: string, trail: readonly string[]): void {
        void this.read('outbox', ticket => this.port.outbox({ ...ticket, after, limit: RECORDS_LIMIT }), data => {
            if (data.after !== after || data.limit !== RECORDS_LIMIT || (data.hasMore && data.items.length !== RECORDS_LIMIT))
                return this.fail(localError('outbox_page', '待上传回执与当前页不一致'), () => this.loadOutbox(after, trail));
            if (after && data.items.length === 0 && trail.length)
                return this.loadOutbox(trail[trail.length - 1], trail.slice(0, -1));
            this.outboxAfter = after;
            this.outboxTrail = trail;
            this.outbox = data;
        }, () => this.loadOutbox(after, trail));
    }

    retry(): void { this.repeat?.(); }

    back(): void {
        if (this.variantPage !== undefined) this.variantPage = undefined;
        else if (this.page === 'history' || this.page === 'outbox') {
            this.invalidate();
            this.clearRecords();
            this.page = 'catalog';
        } else if (this.pending?.operation === 'detail') this.invalidate();
        else if (this.page === 'rank') {
            this.rankVisit = undefined;
            this.invalidate();
            this.rank = undefined;
            this.rankScroll = 0;
            this.page = 'detail';
        } else if (this.page === 'detail') {
            this.invalidate();
            this.detail = undefined;
            this.page = 'catalog';
            if (this.favoritesChanged) {
                this.favoritesChanged = false;
                this.loadCatalog(this.catalog?.offset ?? 0, true);
                return;
            }
        } else {
            this.close();
            return;
        }
        this.error = undefined;
        this.repeat = undefined;
        this.changed();
    }

    close(): void {
        this.clearAccount();
        this.page = 'closed';
        this.changed();
    }

    private loadCatalog(offset: number, preserveScroll = false): void {
        if (!this.state.authenticatedCaps.catalog) {
            this.fail(localError('catalog_unavailable', '当前环境尚未开放在线曲库'));
            return;
        }
        const slots = this.state.authenticatedCaps.slots;
        if (!this.supportsSlot(this.query.keys, this.query.difficulty) && slots?.length) {
            const slot = slots.find(value => value.keys === this.query.keys) ?? slots[0];
            this.query = { ...this.query, ...slot };
        }
        const query = this.query;
        const expectedRevision = offset > 0 || preserveScroll ? this.catalog?.catalogRevision : undefined;
        void this.read('catalog', ticket => this.port.catalog({
            ...ticket, ...query, offset, limit: CATALOG_LIMIT, expectedRevision,
        }), data => {
            if (expectedRevision && data.catalogRevision !== expectedRevision) return this.reloadCatalog();
            if (!sameQuery(data.query, query) || data.offset !== offset || data.limit !== CATALOG_LIMIT) {
                return this.fail(localError('catalog_scope', '目录回执与本次筛选不一致'), () => this.loadCatalog(offset, preserveScroll));
            }
            if (offset && offset >= data.total) return this.loadCatalog(Math.max(0, Math.ceil(data.total / CATALOG_LIMIT) - 1) * CATALOG_LIMIT);
            this.catalog = data;
            if (!preserveScroll) this.listScroll = 0;
        }, () => this.loadCatalog(offset, preserveScroll));
    }

    private reloadCatalog(): void {
        this.catalog = this.detail = this.rank = undefined;
        this.selectedSongId = undefined;
        this.listScroll = 0;
        this.notice = '曲库已更新，已返回第一页';
        this.page = 'catalog';
        this.loadCatalog(0);
    }

    private loadRank(offset: number): void {
        const { chartId, chartRevision, scoringProfile, judgementMode } = this.detail!.selection;
        const partition = { chartId, chartRevision, scoringProfile, judgementMode };
        if (offset === 0) {
            this.rank = undefined;
            this.rankScroll = 0;
        }
        void this.read('rank', ticket => this.port.rank({ ...ticket, partition, offset, limit: RANK_LIMIT }), data => {
            if (!samePartition(partition, data.partition) || data.offset !== offset || data.limit !== RANK_LIMIT) {
                return this.fail(localError('rank_partition', '榜单回执与所选谱面不一致'), () => this.loadRank(offset));
            }
            this.rank = offset ? { ...data, offset: 0, items: [...this.rank!.items, ...data.items] } : data;
        }, () => this.loadRank(offset));
    }

    private async read<T extends object>(operation: Exclude<Operation, 'login' | 'logout'>,
        request: (ticket: OnlineTicket) => Promise<OnlineReply<T>>, accept: (reply: T) => void, retry: () => void): Promise<void> {
        if (this.state.auth.phase !== 'authenticated') return;
        const ticket = this.begin(operation);
        try {
            // Rendering can dispatch cover requests. Send this ticket before exposing the new page.
            const pending = request(ticket);
            this.changed();
            const reply = await pending;
            if (!this.finish(ticket, reply.requestId, reply.epoch)) return;
            if ('error' in reply) this.fail(reply.error, retry);
            else {
                accept(reply);
                this.changed();
            }
        } catch {
            if (this.finish(ticket)) this.fail(localError('bridge_read', '在线数据读取失败'), retry);
        }
    }

    private begin(operation: Operation): OnlineTicket {
        this.invalidate();
        const ticket = nextOnlineTicket(this.state.auth.epoch);
        this.pending = { ticket, operation };
        this.error = undefined;
        this.repeat = undefined;
        return ticket;
    }

    private finish(ticket: OnlineTicket, requestId = ticket.requestId, epoch = ticket.epoch): boolean {
        if (this.pending?.ticket !== ticket) return false;
        this.pending = undefined;
        if (requestId !== ticket.requestId || epoch !== ticket.epoch || epoch !== this.state.auth.epoch) {
            this.fail(localError('request_scope', '在线回执已失效'));
            return false;
        }
        return true;
    }

    private finishAuth(ticket: OnlineTicket, requestId = ticket.requestId, epoch = this.state.auth.epoch): boolean {
        if (this.pending?.ticket !== ticket) return false;
        this.pending = undefined;
        if (requestId !== ticket.requestId || epoch < ticket.epoch ||
                (this.state.auth.epoch !== ticket.epoch && this.state.auth.epoch !== epoch)) {
            this.applyState(this.state);
            return false;
        }
        return true;
    }

    private invalidate(): void {
        const prior = this.pending;
        this.pending = undefined;
        if (prior) this.port.cancel(prior.ticket.requestId);
    }

    private fail(error: OnlineFailure, retry?: () => void): void {
        this.error = error;
        this.repeat = retry;
        this.changed();
    }

    private clearRecords(): void {
        this.history = this.outbox = undefined;
        this.outboxTrail = [];
        this.outboxAfter = '';
        this.recordsNotice = '';
    }

    private clearAccount(): void {
        this.clearRecords();
        this.rankVisit = undefined;
        this.invalidate();
        this.catalog = this.detail = this.rank = undefined;
        this.rankScroll = 0;
        this.variantPage = undefined;
        this.tags = undefined;
        this.favoritesChanged = false;
        this.query = INITIAL_QUERY;
        this.listScroll = 0;
        this.selectedSongId = undefined;
        this.notice = '';
        this.error = this.repeat = undefined;
    }
}
