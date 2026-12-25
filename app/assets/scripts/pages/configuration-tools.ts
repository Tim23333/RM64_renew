import type { AndroidCall } from './android-call';
import type { ConfigurationPage } from './configuration-route';

export const CONFIGURATION_REPLY = 'RM64_CONFIGURATION_REPLY';
export const CONFIGURATION_CHANGED = 'RM64_CONFIGURATION_CHANGED';

type Payload = Record<string, unknown>;
type Events = {
    addNativeEventListener(event: string, handler: (payload: string) => void): void;
    removeNativeEventListener(event: string, handler: (payload: string) => void): void;
};

export interface ConfigurationToolPort {
    request<T>(action: string, data?: Payload): Promise<T>;
}

let sequence = 0;

export class NativeConfigurationToolPort implements ConfigurationToolPort {
    private readonly requests = new Map<string, { resolve: (data: unknown) => void; reject: (reason: Error) => void }>();

    private readonly onReply = (raw: string): void => {
        const reply = JSON.parse(raw) as { id: string; data?: unknown; error?: string };
        const request = this.requests.get(reply.id);
        if (!request) return;
        this.requests.delete(reply.id);
        if (reply.error) request.reject(new Error(reply.error));
        else request.resolve(reply.data);
    };

    constructor(private readonly call: AndroidCall, private readonly events: Events, private readonly onChanged: (section: string) => void) {
        events.addNativeEventListener(CONFIGURATION_REPLY, this.onReply);
        events.addNativeEventListener(CONFIGURATION_CHANGED, this.onChanged);
    }

    request<T>(action: string, data: Payload = {}): Promise<T> {
        const id = String(++sequence);
        return new Promise<T>((resolve, reject) => {
            this.requests.set(id, { resolve: (result) => resolve(result as T), reject });
            try {
                this.call('com/cocos/game/Rm64ConfigurationTools', 'request',
                    '(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V', id, action, JSON.stringify(data));
            } catch (error) {
                this.requests.delete(id);
                reject(error);
            }
        });
    }

    dispose(): void {
        this.events.removeNativeEventListener(CONFIGURATION_REPLY, this.onReply);
        this.events.removeNativeEventListener(CONFIGURATION_CHANGED, this.onChanged);
        for (const request of this.requests.values()) request.reject(new Error('配置中心已关闭'));
        this.requests.clear();
    }
}

type Page<T> = { total: number; offset: number; entries: readonly T[] };
export type PlayerProfile = { nickname: string; avatarPath?: string; revision: number; message?: string };
export type ManagedSong = { songId: string; title: string; artist: string; chartCount: number };
export type ManagedChart = { chartId: string; slot: string; format: string; rating: number; selected: boolean; sourceName: string };
export type SongDetail = { songId: string; title: string; artist: string; delayMs: number; trashed: boolean;
    charts: readonly ManagedChart[]; chartTotal: number; offset: number };
export type ManagedClass = { playlistId: string; name: string; system: boolean; count: number; inGame?: boolean };
export type ClassMember = { songId: string; title: string; member: boolean };
export type Diagnostics = { version: string; versionCode: number; android: string; device: string;
    refreshRate: number; targetFps: number; log: string; logLines: number; archiveBytes: number; pending?: boolean; uploadStatus?: string; message?: string; error?: string };
export type ApplyStatus = { preference: number; measuredHz: number; targetFps: number;
    catalogRevision?: number; ready: boolean; message?: string; libraryError?: string };
type ChangedChart = { songId: string; chartId: string; path: string; oldDigest: string; newDigest: string };
export type ScanReport = { songsChecked: number; chartsChecked: number; missingAudio: number; missingCharts: number;
    missingMedia: number; changedCharts: readonly ChangedChart[]; issues: readonly string[];
    libraryId: string; catalogRevision: number };

export class ConfigurationTools {
    page?: ConfigurationPage;
    busy = false;
    error = '';
    message = '';
    profile?: PlayerProfile;
    nameDraft: string | undefined;
    songQuery = '';
    songFilter = '';
    trash = false;
    songOffset = 0;
    songs?: Page<ManagedSong>;
    songId?: string;
    chartOffset = 0;
    song?: SongDetail;
    songDraft?: { title: string; artist: string; delay: string };
    readonly ratings = new Map<string, string>();
    classes?: readonly ManagedClass[];
    classId?: string;
    className?: string;
    memberQuery = '';
    memberFilter = '';
    memberOffset = 0;
    members?: Page<ClassMember>;
    readonly memberEdits = new Map<string, boolean>();
    diagnostics?: Diagnostics;
    apply?: ApplyStatus;
    rateDraft?: string;
    scan?: ScanReport;
    songVerification?: readonly string[];
    confirmation?: { title: string; text: string; accept: () => void };

    private refreshQueued = false;
    private profileRequest = 0;

    constructor(private readonly port: ConfigurationToolPort, private readonly changed: () => void,
        private readonly catalogChanged: () => void) {}

    select(page?: ConfigurationPage): void {
        if (page !== this.page) {
            this.confirmation = undefined;
            this.error = this.message = '';
            if (page) console.info('[RM64_CONFIGURATION] page=' + page);
        }
        this.page = page;
        void this.refresh();
    }

    async readProfile(): Promise<void> {
        const id = ++this.profileRequest;
        try {
            const { profile } = await this.port.request<{ profile?: PlayerProfile }>('profile.preview');
            if (id !== this.profileRequest) return;
            this.profile = profile;
        } catch {
            if (id !== this.profileRequest) return;
            this.profile = undefined;
        }
        this.changed();
    }

    scrollScope(): string {
        if (this.page === 'songs') return this.songId ? 'song:' + this.songId + ':' + this.chartOffset
            : 'songs:' + this.trash + ':' + this.songOffset + ':' + this.songFilter;
        if (this.page === 'classes' && this.classId) return 'class:' + this.classId + ':' + this.memberOffset + ':' + this.memberFilter;
        return this.page ?? '';
    }

    async refresh(): Promise<void> {
        if (!this.page || !['profile', 'songs', 'classes', 'system', 'apply'].includes(this.page)) return;
        if (this.busy) { this.refreshQueued = true; return; }
        await this.perform(() => this.readPage());
    }

    async write(action: string, data: Payload = {}, catalogChanged = false, success = '已保存'): Promise<void> {
        if (this.busy) return;
        const page = this.page;
        await this.perform(async () => {
            const reply = await this.port.request<{ message?: string; pending?: boolean }>(action, data);
            if (catalogChanged) this.catalogChanged();
            if (page !== this.page) return;
            const awaitingPicker = action === 'profile.pick' || action === 'system.export' || action === 'song.artwork';
            this.message = reply.message || (awaitingPicker ? '等待系统选择' : success);
            if (action === 'profile.name' || action === 'profile.resetName') this.nameDraft = undefined;
            if (action === 'class.create' || action === 'class.rename') this.className = undefined;
            if (action === 'class.saveMembers') this.memberEdits.clear();
            if (action === 'song.edit' || action === 'song.rating') {
                this.songDraft = undefined;
                this.ratings.clear();
            }
            if (action === 'song.purge') { this.songId = undefined; this.song = undefined; }
            if (action === 'class.delete') this.classId = undefined;
            if (!awaitingPicker && action !== 'apply.restart') await this.readPage();
        });
    }

    applyRate(restart: boolean, saveOther: () => string | undefined): void {
        if (this.busy) return;
        void this.perform(async () => {
            if (this.rateDraft === undefined) return;
            const rate = Number(this.rateDraft);
            if (!/^[0-9]+$/.test(this.rateDraft) || rate > 2147483647)
                throw new Error('请输入正整数帧率，或填 0 使用屏幕最高刷新率');
            const error = saveOther();
            if (error) throw new Error(error);
            const applied = await this.port.request<ApplyStatus>('apply.save', { rate });
            this.apply = applied;
            this.message = '设置已保存';
            if (restart) {
                await this.port.request('apply.restart');
                this.message = '正在重启';
            }
        });
    }

    applyScan(policy: 'keep' | 'delete'): void {
        const report = this.scan;
        if (this.busy || !report?.changedCharts.length) return;
        void this.perform(async () => {
            await this.port.request('library.applyScan',
                { libraryId: report.libraryId, catalogRevision: report.catalogRevision, changedCharts: report.changedCharts, recordPolicy: policy });
            this.scan = undefined;
            this.message = '谱面修订已登记';
            this.catalogChanged();
        });
    }

    scanLibrary(): void {
        if (this.busy) return;
        void this.perform(async () => { this.scan = await this.port.request<ScanReport>('library.scan'); });
    }

    verifySong(): void {
        if (this.busy || !this.songId) return;
        void this.perform(async () => {
            const reply = await this.port.request<ScanReport>('song.verify', { songId: this.songId });
            this.message = verificationSummary(reply);
            this.songVerification = reply.issues;
        });
    }

    showSongs(trash = this.trash, offset = 0): void {
        this.songId = undefined;
        this.song = undefined;
        this.trash = trash;
        this.songOffset = offset;
        this.songFilter = this.songQuery.trim();
        this.message = '';
        void this.refresh();
    }

    openSong(songId: string, offset = 0): void {
        if (songId !== this.songId) this.songDraft = undefined;
        this.songId = songId;
        this.songVerification = undefined;
        this.song = undefined;
        this.chartOffset = offset;
        this.ratings.clear();
        this.message = '';
        void this.refresh();
    }

    openClass(id?: string): void {
        this.classId = id;
        this.memberQuery = this.memberFilter = '';
        this.className = undefined;
        this.memberOffset = 0;
        this.members = undefined;
        this.memberEdits.clear();
        this.message = '';
        void this.refresh();
    }

    leaveDetail(): boolean {
        if (this.confirmation) { this.confirmation = undefined; this.changed(); return true; }
        if (this.page === 'songs' && this.songId) { this.showSongs(this.trash, this.songOffset); return true; }
        if (this.page === 'classes' && this.classId) { this.openClass(); return true; }
        return false;
    }

    ask(title: string, text: string, accept: () => void): void {
        this.confirmation = { title, text, accept };
    }

    confirm(): void {
        const confirmation = this.confirmation;
        this.confirmation = undefined;
        confirmation?.accept();
    }

    private async perform(operation: () => Promise<void>): Promise<void> {
        this.error = '';
        const page = this.page;
        this.busy = true;
        this.changed();
        try { await operation(); }
        catch (error) {
            if (page === this.page) this.error = error instanceof Error ? error.message : String(error);
        } finally {
            this.busy = false;
            this.changed();
            if (this.refreshQueued) {
                this.refreshQueued = false;
                void this.refresh();
            }
        }
    }

    private async readPage(): Promise<void> {
        if (this.page === 'profile') {
            ++this.profileRequest;
            this.profile = await this.port.request<PlayerProfile>('profile.get');
        } else if (this.page === 'songs') {
            if (this.songId) {
                const songId = this.songId;
                const song = await this.port.request<SongDetail>('song.detail', { songId, offset: this.chartOffset });
                if (songId !== this.songId) return;
                this.song = song;
                this.chartOffset = song.offset;
                this.songDraft ??= { title: song.title, artist: song.artist, delay: String(song.delayMs) };
            } else {
                const filter = this.songFilter, trash = this.trash;
                const songs = await this.port.request<Page<ManagedSong>>('song.list',
                    { q: filter, trash, offset: this.songOffset });
                if (this.songId || filter !== this.songFilter || trash !== this.trash) return;
                this.songs = songs;
                this.songOffset = songs.offset;
            }
        } else if (this.page === 'classes') {
            this.classes = (await this.port.request<{ entries: ManagedClass[] }>('class.list')).entries;
            const playlistId = this.classId;
            if (playlistId && this.page === 'classes') {
                const members = await this.port.request<Page<ClassMember>>('class.members',
                    { playlistId, q: this.memberFilter, offset: this.memberOffset });
                if (playlistId !== this.classId) return;
                this.members = members;
                this.memberOffset = members.offset;
            }
        } else if (this.page === 'system') {
            this.diagnostics = await this.port.request<Diagnostics>('system.get');
        } else if (this.page === 'apply') {
            this.apply = await this.port.request<ApplyStatus>('apply.get');
            this.rateDraft ??= String(this.apply.preference);
        }
    }
}

export function verificationSummary(s: ScanReport): string {
    return '已查 ' + s.songsChecked + ' 首 / ' + s.chartsChecked + ' 张谱，缺失 ' +
        (s.missingAudio + s.missingCharts + s.missingMedia) + ' 项，变动谱面 ' + s.changedCharts.length + ' 张';
}
