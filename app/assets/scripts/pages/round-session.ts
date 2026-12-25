import type { OnlineDifficulty } from './online-port';

export type RoundState = 'loading' | 'entry' | 'confirming' | 'ready' | 'starting' | 'playing' | 'pausing' | 'paused' |
    'result' | 'failed' | 'quit' | 'closed';
export type RoundAction = 'start' | 'pause' | 'resumeCue' | 'cancelResumeCue' | 'resume' | 'confirmButton' | 'backButton' |
    'st' | 'fullCombo' | 'quit' | 'close' | 'retrySave' | ResultCue;
export type ResultCue = 'resultTickCue' | 'resultRatingCue' | 'stopResultCues';
export type RecordState = 'none' | 'saving' | 'saved' | 'deleted' | 'save-failed';

export interface ClassicEffectOptions {
    readonly superTime: 0 | 1 | 2;
    readonly gameEffect: 0 | 1 | 2 | 3;
    readonly mirror: boolean;
}

export interface ClassicOptions extends ClassicEffectOptions {
    readonly judgeOffsetMs: number;
}

export interface RoundStats {
    readonly score: number;
    readonly life: number;
    readonly quota: number;
    readonly maximum: number;
    readonly combo: number;
    readonly maxCombo: number;
    readonly maxLife: number;
    readonly grades: readonly number[];
}

export interface RoundResult {
    readonly outcome: number;
    readonly eligible: boolean;
    readonly score: number;
    readonly roleId: number;
    readonly roleLevel: number;
    readonly roleContribution?: { readonly perfectAdded: number; readonly missReduced: number };
    readonly maxCombo: number;
    readonly grades: readonly number[];
    readonly final?: { readonly rating: number; readonly stats: RoundStats };
}

export type RoundNote = readonly [id: number, chartUs: number, holdUs: number, kind: number, chain: number,
    lane: number, slideTarget: number, state: number, originalFlag: number, previousId: number, nextId: number,
    hiddenAfterHoldCompletion: boolean, hiddenAfterTapHit: boolean, hiddenByFold: boolean, grayNote: boolean];
export type RoundEvent = readonly [sequence: number, chartUs: number, noteId: number, phase: number,
    rawGrade: number, secondaryGrade: number, finalGrade: number, rawDistanceMs: number, lane: number,
    contactId: number, segment: number, flags: number, carrierFlag: number, sourceStampUs: number, sourceOrdinal: number, consumedSkills?: number];

export interface RoundCore {
    readonly roundId: number;
    readonly generation: number;
    readonly phase: number;
    readonly ending: number;
    readonly chartUs: number;
    readonly judgeUs: number;
    readonly hostUs: number;
    readonly durationUs: number;
    readonly finalNoteEndUs: number;
    readonly keys: number;
    readonly difficulty: number;
    readonly rate: number;
    readonly rateNumerator: number;
    readonly roleId: number;
    readonly roleLevel: number;
    readonly stats: RoundStats;
    readonly songProgress?: { readonly visible: boolean; readonly numeratorUs: number; readonly denominatorUs: number };
    readonly lifeEffect?: {
        readonly kind: 'refill';
        readonly source: 'item' | 'role';
        readonly sourceId: number;
        readonly startedChartUs: number;
        readonly durationUs: number;
    };
    readonly st: {
        readonly mode: 0 | 1 | 2;
        readonly charge: number;
        readonly target: number;
        readonly ready: boolean;
        readonly remainingUs: number;
        readonly starts: number;
        readonly protections: number;
    };
    readonly result: RoundResult | null;
    readonly notes: readonly RoundNote[];
    readonly highlightLanes: readonly number[];
    readonly foldKeyLanes: readonly number[];
    readonly holdEffects: readonly (readonly [noteId: number, lane: number, startedUs: number])[];
    readonly roleSkills?: readonly { readonly id: number; readonly remaining: number }[];
    readonly events: readonly RoundEvent[];
}

export interface EntryRole {
    readonly id: number;
    readonly name: string;
    readonly level: number;
    readonly portrait?: string;
    readonly introLine?: string;
    readonly skills?: readonly { readonly id: number; readonly name: string; readonly value: number; readonly type: 1 | 2;
        readonly scope?: string; readonly unit?: string; readonly effect?: string }[];
}

export interface ClassicRolePreferences {
    readonly roles: readonly (EntryRole & { readonly selectable: boolean; readonly maxLevel: number;
        readonly noteDescription: string; readonly description: string })[];
    readonly selectedRoleId: number;
    readonly profile?: { readonly name: string; readonly energy?: number; readonly coin?: number; readonly diamond?: number };
}

export interface EntryItem {
    readonly id: number;
    readonly buyId: number;
    readonly iconId: number;
    readonly name: string;
    readonly description: string;
    readonly price: number;
    readonly currency?: 'coins' | 'diamonds';
    readonly quantity: number;
    readonly count: number;
    readonly enabled: boolean;
    readonly icon?: string;
    readonly reason?: string;
}

export interface EntryChoices {
    readonly role?: EntryRole;
    readonly items: readonly EntryItem[];
    readonly wallet?: { readonly coins: number; readonly diamonds: number };
}

export interface EntrySelection {
    readonly itemIds: readonly number[];
    readonly usePurchasedItems?: boolean;
}

export interface ClassicVideoFrame {
    readonly sequence: number;
    readonly generation: number;
    readonly ptsUs: number;
    readonly targetPtsUs: number;
    readonly width: number;
    readonly height: number;
    readonly rotation: number;
    readonly colorStandard: number;
    readonly colorRange: number;
}

export type RoundLoading =
    | { readonly phase: 'chart' | 'media' | 'complete'; readonly completed: number; readonly total: 2; readonly online?: never }
    | { readonly phase: 'cover' | 'download' | 'media' | 'complete'; readonly completed: number; readonly total: number;
        readonly online: true; readonly cover?: string };

export interface RoundPacket {
    readonly roundId: number;
    readonly receipt: number;
    readonly state: RoundState;
    readonly recordState: RecordState;
    readonly newLocalRecord?: boolean;
    readonly pkItems?: boolean;
    readonly entryPurchasePending?: boolean;
    readonly entryPurchases?: boolean;
    readonly pkOpponent?: { readonly name: string; readonly score?: number; readonly stale: boolean };
    readonly heldLanes: readonly number[];
    readonly resumeCountdownUs?: number;
    readonly scrollSpeed: ClassicSpeed;
    readonly travelUs: number;
    readonly customScroll?: boolean;
    readonly classicOptions: ClassicOptions;
    readonly panel: ClassicPanelSettings;
    readonly panelRoleId?: number;
    readonly background?: string;
    readonly titleImage?: string;
    readonly backgroundVideo?: boolean;
    readonly videoFrame?: ClassicVideoFrame;
    readonly videoError?: string;
    readonly loading?: RoundLoading;
    readonly entry?: EntryChoices;
    readonly entryError?: string;
    readonly selectedRole?: EntryRole;
    readonly error?: string;
    readonly recordError?: string;
    readonly audioState?: string;
    readonly audioSeeks?: number;
    readonly audioPtsUs?: number;
    readonly core: RoundCore | null;
}

export interface ViewBounds {
    readonly left: number;
    readonly top: number;
    readonly right: number;
    readonly bottom: number;
}

export interface BoardBounds extends ViewBounds {
    readonly pause: ViewBounds;
    readonly st: ViewBounds;
}

export interface ClassicEntry {
    readonly chartId: string;
    readonly online?: OnlineClassicEntry;
}

/** Frozen authenticated catalog identity only; no credentials or media addresses. */
export interface OnlineClassicEntry {
    readonly pkMatchId?: string;
    readonly epoch: number;
    readonly songId: string;
    readonly songVersionId: string;
    readonly chartId: string;
    readonly chartRevision: string;
    readonly scoringProfile: string;
    readonly judgementMode: string;
    readonly keys: 4 | 5 | 6;
    readonly difficulty: OnlineDifficulty;
}

export interface RoundPort {
    prepare(entry: ClassicEntry): RoundPacket;
    confirmEntry(roundId: number, entry: EntrySelection): RoundPacket;
    purchaseEntryItem?(roundId: number, buyId: number): RoundPacket;
    poll(roundId: number): RoundPacket;
    control(roundId: number, action: RoundAction): RoundPacket;
    board(roundId: number, bounds: BoardBounds): RoundPacket;
    setJudgeOffset(roundId: number, judgeOffsetMs: number): RoundPacket;
}

export interface ClassicChart {
    readonly id: string;
    readonly song: string;
    readonly revision: string;
    readonly title: string;
    readonly artist: string;
    readonly difficulty: number;
    readonly rating: number | null;
    readonly keys: number;
    readonly titleImage?: string;
    readonly available: boolean;
}

export interface ClassicDetail extends ClassicChart {
    readonly background?: string;
    readonly durationUs?: number;
    readonly noteCount?: number;
    readonly history: { readonly runs: number; readonly best: number | null } | { readonly creator?: string };
}

export type ClassicHistorySort = 'score' | 'time';

export interface ClassicHistoryRow {
    readonly runId: string;
    readonly score: number;
    readonly playedAt: number;
    readonly roleId: number;
    readonly roleLevel: number;
    readonly roleName: string;
    readonly outcome: 0 | 1 | 2;
    readonly rank: number | null;
}

export interface ClassicHistoryPage {
    readonly scope: { readonly song: string; readonly chart: string; readonly revision: string;
        readonly mode: 0; readonly keys: number; readonly difficulty: number };
    readonly sort: ClassicHistorySort;
    readonly offset: number;
    readonly total: number;
    readonly best: number | null;
    readonly items: readonly ClassicHistoryRow[];
}

export type ClassicSpeed = 1 | 2 | 3 | 4;

export interface ClassicSettings {
    readonly speed: ClassicSpeed;
    readonly travelUs: number;
    readonly judgement: 'full-screen';
}

export interface CustomSpeedSettings {
    readonly enabled: boolean;
    readonly speed: number;
}

export type StageLayer = 'st' | 'judgement' | 'combo' | 'board' | 'role' | 'background' | 'pause';
export interface StageTransform {
    readonly x: number;
    readonly y: number;
    readonly size: number;
    readonly opacity: number;
}
export type StageLayout = Readonly<Record<StageLayer, StageTransform>>;

export interface ClassicPanelSettings {
    readonly widthPercent: number;
    readonly verticalOffsetPercent: number;
    readonly skin: 'classic' | 'role';
    readonly layers?: StageLayout;
}

export interface ClassicRoundPort extends RoundPort {
    catalog(keys: 4 | 5 | 6): readonly ClassicChart[];
    detail(chartId: string): ClassicDetail;
    historyPage(chartId: string, expectedRevision: string, sort: ClassicHistorySort, offset: number): ClassicHistoryPage;
    settings(): ClassicSettings;
    setSpeed(speed: ClassicSpeed): ClassicSettings;
    customSpeed(): CustomSpeedSettings;
    setCustomSpeed(enabled: boolean, value: string): CustomSpeedSettings & { readonly error?: string };
    roles(): ClassicRolePreferences;
    setRole(roleId: number): ClassicRolePreferences;
    classicOptions(): ClassicOptions;
    setClassicOptions(options: ClassicEffectOptions): ClassicOptions;
    setClassicJudgeOffset(judgeOffsetMs: number): ClassicOptions;
    panelSettings(): ClassicPanelSettings;
    setStageSettings(settings: ClassicPanelSettings): ClassicPanelSettings;
}

/** Pass Cocos native.reflection.callStaticMethod from the Android launch route. */
export function classicRoundPort(call: (owner: string, method: string, signature: string,
    ...args: (string | number | boolean)[]) => unknown): ClassicRoundPort {
    const owner = 'com/cocos/game/Rm64ClassicRound';
    const json = <T>(method: string, parameters: string, ...args: (string | number | boolean)[]): T => {
        const response = call(owner, method, `(${parameters})Ljava/lang/String;`, ...args);
        if (typeof response !== 'string') throw new Error(`经典原生接口 ${method} 未返回回执`);
        return JSON.parse(response) as T;
    };
    return {
        catalog: keys => json('catalog', 'I', keys),
        detail: chartId => json('detail', 'Ljava/lang/String;', chartId),
        historyPage: (chartId, revision, sort, offset) =>
            json('historyPage', 'Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;I', chartId, revision, sort, offset),
        settings: () => json('classicSettings', ''),
        setSpeed: speed => json('setClassicSpeed', 'I', speed),
        customSpeed: () => json('customSpeedSettings', ''),
        setCustomSpeed: (enabled, value) => json('setCustomSpeed', 'ZLjava/lang/String;', enabled, value),
        roles: () => json('classicRoles', ''),
        setRole: roleId => json('setClassicRole', 'I', roleId),
        classicOptions: () => json('classicOptions', ''),
        setClassicOptions: options => json('setClassicOptions', 'IIZ', options.superTime, options.gameEffect, options.mirror),
        setClassicJudgeOffset: judgeOffsetMs => json('setClassicJudgeOffset', 'I', judgeOffsetMs),
        panelSettings: () => json('classicPanelSettings', ''),
        setStageSettings: settings => json('setClassicStageSettings', 'Ljava/lang/String;', JSON.stringify(settings)),
        prepare: entry => entry.online
            ? json('prepareOnline', 'Ljava/lang/String;', JSON.stringify(entry.online))
            : json('prepare', 'Ljava/lang/String;', entry.chartId),
        confirmEntry: (roundId, entry) => json('confirmEntry', 'JLjava/lang/String;Z',
            roundId, JSON.stringify(entry.itemIds), entry.usePurchasedItems ?? true),
        purchaseEntryItem: (roundId, buyId) => json('purchaseEntryItem', 'JI', roundId, buyId),
        poll: roundId => json('poll', 'J', roundId),
        control: (roundId, action) => json('control', 'JLjava/lang/String;', roundId, action),
        setJudgeOffset: (roundId, judgeOffsetMs) => json('setJudgeOffset', 'JI', roundId, judgeOffsetMs),
        board: (roundId, bounds) => json('board', 'JFFFFFFFFFFFF', roundId,
            bounds.left, bounds.top, bounds.right, bounds.bottom,
            bounds.pause.left, bounds.pause.top, bounds.pause.right, bounds.pause.bottom,
            bounds.st.left, bounds.st.top, bounds.st.right, bounds.st.bottom),
    };
}

/** One page-facing round. A generation orders keyboard/touch, media and subsequent views. */
export class RoundSession {
    private packet: RoundPacket | undefined;
    private countdown?: { remainingMs: number };

    constructor(private readonly port: RoundPort) {}

    get current(): RoundPacket | undefined { return this.packet; }
    get remainingCountdownMs(): number | undefined { return this.countdown?.remainingMs; }
    get countdownAction(): 'resume' | undefined { return this.countdown ? 'resume' : undefined; }

    prepare(entry: ClassicEntry): RoundPacket {
        if (this.packet && this.packet.state !== 'closed') throw new Error('本局仍在进行');
        const packet = this.port.prepare(entry);
        if (!Number.isSafeInteger(packet.roundId) || packet.roundId <= 0 || packet.state !== 'loading') {
            throw new Error('原生开局回执无效');
        }
        this.packet = packet;
        this.countdown = undefined;
        return packet;
    }

    /** A late completion from an old page or an earlier timing generation has no UI effect. */
    accept(packet: RoundPacket): boolean {
        const prior = this.packet;
        if (!prior || prior.state === 'closed' || packet.roundId !== prior.roundId) return false;
        if (packet.receipt <= prior.receipt) return false;
        if (packet.core && packet.core.roundId !== packet.roundId) return false;
        if (prior.core && !packet.core) return false;
        if (prior.core && packet.core && (packet.core.generation < prior.core.generation ||
                (packet.core.generation === prior.core.generation && packet.core.hostUs < prior.core.hostUs))) {
            return false;
        }
        this.packet = packet;
        if (this.countdown && packet.state !== 'paused' && packet.state !== 'pausing') {
            this.countdown = undefined;
        }
        return true;
    }

    poll(): RoundPacket {
        const prior = this.active();
        this.accept(this.port.poll(prior.roundId));
        return this.packet!;
    }

    purchaseEntryItem(buyId: number): void {
        const prior = this.active();
        if (prior.state !== 'entry' || prior.entryPurchasePending || !this.port.purchaseEntryItem) return;
        this.accept(this.port.purchaseEntryItem(prior.roundId, buyId));
    }

    confirmEntry(entry: EntrySelection): RoundPacket {
        const prior = this.active();
        if (prior.state !== 'entry') throw new Error('当前不能确认开局选择');
        this.accept(this.port.confirmEntry(prior.roundId, entry));
        return this.packet!;
    }

    setBoard(bounds: BoardBounds): RoundPacket {
        const prior = this.active();
        this.accept(this.port.board(prior.roundId, bounds));
        return this.packet!;
    }

    setJudgeOffset(judgeOffsetMs: number): RoundPacket {
        const prior = this.active();
        if (prior.state !== 'paused' || this.countdown) throw new Error('请在暂停菜单中调整延迟');
        this.accept(this.port.setJudgeOffset(prior.roundId, judgeOffsetMs));
        return this.packet!;
    }

    beginResumeCountdown(ms: number): void {
        const { state } = this.active();
        if ((state !== 'paused' && state !== 'pausing') || this.countdown || !Number.isFinite(ms) || ms <= 0) {
            throw new Error('当前不能开启打歌倒计时');
        }
        const cue = this.command('resumeCue');
        if (cue.state === 'paused' || cue.state === 'pausing') this.countdown = {
            remainingMs: cue.resumeCountdownUs === undefined ? ms : cue.resumeCountdownUs / 1000,
        };
    }

    cancelResumeCountdown(): void {
        if (!this.countdown) return;
        this.countdown = undefined;
        this.command('cancelResumeCue');
    }

    updateCountdown(elapsedMs: number): RoundPacket {
        if (!Number.isFinite(elapsedMs) || elapsedMs < 0) throw new Error('倒计时步长无效');
        const packet = this.poll();
        const countdown = this.countdown;
        if (!countdown) return packet;
        countdown.remainingMs = packet.resumeCountdownUs === undefined
            ? Math.max(0, countdown.remainingMs - elapsedMs) : packet.resumeCountdownUs / 1000;
        if (countdown.remainingMs > 0 || packet.state !== 'paused') return packet;
        this.countdown = undefined;
        return this.command('resume');
    }

    command(action: RoundAction): RoundPacket {
        const prior = this.active();
        this.accept(this.port.control(prior.roundId, action));
        return this.packet!;
    }

    signalResultCue(action: ResultCue): void {
        const prior = this.active();
        // A platform sound acknowledgement carries no presentation update.
        if (prior.state === 'result') this.port.control(prior.roundId, action);
    }

    close(): void {
        if (this.packet && this.packet.state !== 'closed') this.command('close');
    }

    private active(): RoundPacket {
        if (!this.packet || this.packet.state === 'closed') throw new Error('当前没有经典会话');
        return this.packet;
    }
}
