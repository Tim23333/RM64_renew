import type { PkReadPort } from './pk-port';

export const ONLINE_DIFFICULTIES = ['ez', 'nm', 'hd', 'mx', 'sp'] as const;
export type OnlineDifficulty = typeof ONLINE_DIFFICULTIES[number];
export type OnlineKeys = 4 | 5 | 6;
export type OnlineQuery = Readonly<{ keys: OnlineKeys; difficulty: OnlineDifficulty; q: string;
    ratingMin?: number; ratingMax?: number; tagIds?: readonly string[]; category?: 'favorites' }>;
export type OnlineTag = Readonly<{ id: string; label: string }>;
export type OnlineFailure = Readonly<{ origin: 'local' | 'transport' | 'server'; code: string; message: string }>;
export type OnlineState = Readonly<{
    enabled: boolean;
    serviceOrigin?: string;
    serverHost?: string;
    serverPort?: number;
    endpointError?: string;
    auth: { phase: 'guest' | 'signing-in' | 'authenticated' | 'refreshing' | 'expired'; epoch: number;
        displayName?: string; username?: string };
    authenticatedCaps: { catalog: boolean; rank: boolean; history?: boolean; tags?: boolean; favorites?: boolean; rating?: boolean; pk?: boolean;
        slots?: readonly Pick<OnlineQuery, 'keys' | 'difficulty'>[] };
    error?: OnlineFailure;
    accountStorageError?: OnlineFailure;
}>;
export type OnlineTicket = Readonly<{ requestId: string; epoch: number }>;
let requestSerial = 0;
export function nextOnlineTicket(epoch: number): OnlineTicket {
    return { requestId: String(++requestSerial), epoch };
}
export type OnlineReply<T> = OnlineTicket & (T | { error: OnlineFailure });
export type ChartPartition = Readonly<{
    chartId: string; chartRevision: string; scoringProfile: string; judgementMode: string;
}>;
export type OnlineChart = ChartPartition & Readonly<{
    songId: string; songVersionId: string; keys: number; difficulty: string; mode: string; format: string;
    rating?: number; durationMs?: number; noteCount?: number; creator?: string; isDefault?: boolean; ratingSource?: string;
}>;
export type OnlineSong = Readonly<{
    songId: string; songVersionId: string; title: string; artist: string; coverKey?: string;
    favorite?: boolean; chartCount?: number;
}>;
export type CatalogSong = OnlineSong & { readonly selection: OnlineChart };
export type OnlineCatalog = Readonly<{
    catalogRevision: string; query: OnlineQuery; offset: number; limit: number; total: number;
    hasMore: boolean; items: readonly CatalogSong[];
}>;
export type OnlineDetail = Readonly<{
    catalogRevision: string; song: OnlineSong; selection: OnlineChart; charts: readonly OnlineChart[];
}>;
export type OnlineCover = Readonly<{ coverKey: string; cover: string }>;
export type OnlineRank = Readonly<{
    partition: ChartPartition; offset: number; limit: number; total: number;
    items: readonly { rank: number; displayName: string; score: number; roleName?: string; playedAt?: string }[];
}>;

export type OnlineRun = Readonly<{ runId: string; songId: string; keys: number; difficulty: string;
    score: number; outcome: 'completed' | 'failed' | 'quit'; playedAt: string }>;
export type OnlineHistory = Readonly<{ offset: number; limit: number; total: number;
    items: readonly (OnlineRun & { resultId: string; title: string })[] }>;
export type OnlineQueuedRun = OnlineRun & Readonly<{ revision: number; attempts: number; canRetry: boolean; errorCode: string;
    state: 'pending' | 'submitting' | 'unknown' | 'confirming' | 'blocked' | 'conflict' | 'confirmed' | 'deleted' }>;
export type OnlineOutbox = Readonly<{ after: string; limit: number; hasMore: boolean; items: readonly OnlineQueuedRun[] }>;

/** The platform owns credentials, HTTP and the login window. Cover URLs are safe display references. */
export interface OnlinePort {
    setEndpoint(host: string, port: number): OnlineState;
    state(): OnlineState;
    openLogin(request: OnlineTicket & { from: 'modes' | 'online' | 'settings' }): Promise<{
        requestId: string; epoch: number; outcome: 'authenticated' | 'cancelled' | 'failed';
        state?: OnlineState; error?: OnlineFailure;
    }>;
    catalog(request: OnlineTicket & OnlineQuery & { offset: number; limit: number; expectedRevision?: string }):
        Promise<OnlineReply<OnlineCatalog>>;
    detail(request: OnlineTicket & { catalogRevision: string; songId: string; keys: OnlineKeys;
        difficulty: OnlineDifficulty; selection: OnlineChart }): Promise<OnlineReply<OnlineDetail>>;
    cover(request: OnlineTicket & { coverKey: string }): Promise<OnlineReply<OnlineCover>>;
    rank(request: OnlineTicket & { partition: ChartPartition; offset: number; limit: number }):
        Promise<OnlineReply<OnlineRank>>;
    history(request: OnlineTicket & { offset: number; limit: number }): Promise<OnlineReply<OnlineHistory>>;
    outbox(request: OnlineTicket & { after: string; limit: number }): Promise<OnlineReply<OnlineOutbox>>;
    retryResult(request: OnlineTicket & { runId: string; revision: number }): Promise<OnlineReply<OnlineQueuedRun>>;
    tags(request: OnlineTicket): Promise<OnlineReply<{ items: readonly OnlineTag[] }>>;
    favorite(request: OnlineTicket & { songId: string; favorite: boolean }):
        Promise<OnlineReply<{ songId: string; favorite: boolean }>>;
    cancel(requestId: string): void;
    logout(requestId: string, epoch: number): Promise<OnlineReply<{ state: OnlineState }>>;
}

export function samePartition(a: ChartPartition, b: ChartPartition): boolean {
    return a.chartId === b.chartId && a.chartRevision === b.chartRevision &&
        a.scoringProfile === b.scoringProfile && a.judgementMode === b.judgementMode;
}

export function supportedChart(chart: OnlineChart): boolean {
    return [4, 5, 6].includes(chart.keys) && ONLINE_DIFFICULTIES.some(value => value === chart.difficulty) &&
        chart.mode === 'classic' && chart.format === 'imd';
}

type NativeEvents = {
    addNativeEventListener(name: string, listener: (payload: string) => void): void;
    removeNativeEventListener(name: string, listener: (payload: string) => void): void;
};
type NativeCall = (owner: string, method: string, signature: string, ...args: (string | number)[]) => unknown;
type ReadOp = 'catalog' | 'detail' | 'cover' | 'rank' | 'tags' | 'favorite' | 'history' | 'outbox' | 'retryResult' |
    'pkRooms' | 'pkHistory' | 'pkMatch' | 'pkActive' | 'pkEnter' | 'pkPoll' | 'pkCancel';
type NativeOp = ReadOp | 'openLogin' | 'logout';
type NativeReply = OnlineTicket & { op: NativeOp } &
    ({ ok: true; data: unknown } | { ok: false; error: OnlineFailure });
const OWNER = 'com/cocos/game/Rm64Online';
const STATE = 'RM64_ONLINE_STATE';
const REPLY = 'RM64_ONLINE_REPLY';

/** One adapter per owning Cocos flow. Events are registered before the first synchronous state read. */
export class NativeOnlinePort implements OnlinePort, PkReadPort {
    private readonly pending = new Map<string, {
        operation: NativeOp; resolve: (reply: NativeReply) => void; reject: (error: Error) => void;
    }>();
    private readonly onState = (json: string): void => {
        this.changed(JSON.parse(json) as OnlineState);
    };
    private readonly onReply = (json: string): void => {
        const reply = JSON.parse(json) as NativeReply;
        const pending = this.pending.get(reply.requestId);
        if (pending?.operation !== reply.op) return;
        this.pending.delete(reply.requestId);
        pending.resolve(reply);
    };

    constructor(private readonly call: NativeCall, private readonly events: NativeEvents,
        private readonly changed: (next: OnlineState) => void) {
        events.addNativeEventListener(STATE, this.onState);
        events.addNativeEventListener(REPLY, this.onReply);
    }

    state(): OnlineState {
        return JSON.parse(String(this.call(OWNER, 'state', '()Ljava/lang/String;'))) as OnlineState;
    }
    setEndpoint(host: string, port: number): OnlineState {
        return JSON.parse(String(this.call(OWNER, 'setEndpoint', '(Ljava/lang/String;I)Ljava/lang/String;', host, port))) as OnlineState;
    }
    async openLogin(request: Parameters<OnlinePort['openLogin']>[0]): ReturnType<OnlinePort['openLogin']> {
        const reply = await this.request('openLogin', request);
        if (!reply.ok) return { requestId: reply.requestId, epoch: reply.epoch, outcome: 'failed', error: reply.error };
        const data = reply.data as { outcome: 'authenticated' | 'cancelled'; state?: OnlineState };
        return { requestId: reply.requestId, epoch: reply.epoch, outcome: data.outcome, state: data.state };
    }
    catalog(request: Parameters<OnlinePort['catalog']>[0]): ReturnType<OnlinePort['catalog']> {
        return this.read('catalog', request);
    }
    detail(request: Parameters<OnlinePort['detail']>[0]): ReturnType<OnlinePort['detail']> {
        return this.read('detail', request);
    }
    cover(request: Parameters<OnlinePort['cover']>[0]): ReturnType<OnlinePort['cover']> {
        return this.read('cover', request);
    }
    rank(request: Parameters<OnlinePort['rank']>[0]): ReturnType<OnlinePort['rank']> {
        return this.read('rank', request);
    }
    history(request: Parameters<OnlinePort['history']>[0]): ReturnType<OnlinePort['history']> {
        return this.read('history', request);
    }
    outbox(request: Parameters<OnlinePort['outbox']>[0]): ReturnType<OnlinePort['outbox']> {
        return this.read('outbox', request);
    }
    retryResult(request: Parameters<OnlinePort['retryResult']>[0]): ReturnType<OnlinePort['retryResult']> {
        return this.read('retryResult', request);
    }
    tags(request: OnlineTicket): ReturnType<OnlinePort['tags']> { return this.read('tags', request); }
    pkRooms(request: OnlineTicket): ReturnType<PkReadPort['pkRooms']> { return this.read('pkRooms', request); }
    pkHistory(request: Parameters<PkReadPort['pkHistory']>[0]): ReturnType<PkReadPort['pkHistory']> {
        return this.read('pkHistory', request);
    }
    pkMatch(request: Parameters<PkReadPort['pkMatch']>[0]): ReturnType<PkReadPort['pkMatch']> {
        return this.read('pkMatch', request);
    }
    pkActive(request: OnlineTicket): ReturnType<PkReadPort['pkActive']> { return this.read('pkActive', request); }
    pkEnter(request: Parameters<PkReadPort['pkEnter']>[0]): ReturnType<PkReadPort['pkEnter']> {
        return this.read('pkEnter', request);
    }
    pkPoll(request: OnlineTicket): ReturnType<PkReadPort['pkPoll']> { return this.read('pkPoll', request); }
    pkCancel(request: OnlineTicket): ReturnType<PkReadPort['pkCancel']> { return this.read('pkCancel', request); }
    favorite(request: Parameters<OnlinePort['favorite']>[0]): ReturnType<OnlinePort['favorite']> {
        return this.read('favorite', request);
    }
    async logout(requestId: string, epoch: number): ReturnType<OnlinePort['logout']> {
        const reply = await this.request('logout', { requestId, epoch });
        const ticket = { requestId: reply.requestId, epoch: reply.epoch };
        return reply.ok ? { ...ticket, state: reply.data as OnlineState } : { ...ticket, error: reply.error };
    }
    cancel(requestId: string): void {
        const pending = this.pending.get(requestId);
        if (!pending) return;
        this.pending.delete(requestId);
        pending.reject(new Error('Online request cancelled'));
        this.call(OWNER, 'cancel', '(Ljava/lang/String;)V', requestId);
    }
    dispose(): void {
        for (const requestId of this.pending.keys()) this.cancel(requestId);
        this.events.removeNativeEventListener(STATE, this.onState);
        this.events.removeNativeEventListener(REPLY, this.onReply);
    }
    private async read<T extends object>(op: ReadOp, request: OnlineTicket): Promise<OnlineReply<T>> {
        const reply = await this.request(op, request);
        const ticket = { requestId: reply.requestId, epoch: reply.epoch };
        return reply.ok ? { ...(reply.data as T), ...ticket } : { ...ticket, error: reply.error };
    }
    private request(op: NativeOp, request: OnlineTicket): Promise<NativeReply> {
        return new Promise((resolve, reject) => {
            this.pending.set(request.requestId, { operation: op, resolve, reject });
            try {
                this.call(OWNER, 'request', '(Ljava/lang/String;Ljava/lang/String;)V', op, JSON.stringify(request));
            } catch (error) {
                this.pending.delete(request.requestId);
                reject(error);
            }
        });
    }
}
