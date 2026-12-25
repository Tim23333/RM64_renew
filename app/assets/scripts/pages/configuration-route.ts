import type { ClassicOptions, ClassicRoundPort, CustomSpeedSettings } from './round-session';
import type { OnlineRoute } from './online-route';
import type { ConfigurationTools } from './configuration-tools';

export const CONFIGURATION_PAGES = [
    ['game', '游戏设置', '偏好'], ['profile', '玩家资料', '偏好'],
    ['library', '曲库目录', '曲库工具'], ['songs', '曲目管理', '曲库工具'],
    ['classes', '歌曲分类', '曲库工具'], ['import', '导入曲库', '曲库工具'],
    ['account', '联网账号', '联网与维护'], ['system', '诊断与关于', '联网与维护'],
    ['apply', '应用与重启', '联网与维护'],
] as const;
export type ConfigurationPage = typeof CONFIGURATION_PAGES[number][0];
export interface LibraryOverview {
    readonly status: 'ready' | 'empty' | 'error'; readonly path: string; readonly schemaVersion?: number;
    readonly defaultPath?: string; readonly storagePermissionRequired?: boolean;
    readonly songs?: number; readonly charts?: number; readonly runs?: number; readonly recycled?: number;
    readonly keys?: { readonly '4': number; readonly '5': number; readonly '6': number }; readonly error?: string;
}
export interface ConfigurationPort {
    summary(): LibraryOverview;
    pick(): void;
    pickDirectory(): void;
    authorizeStorage(): void;
}
type Readback<T> = { value?: T; error?: string };

/** Keeps page state; all persisted values remain owned by the existing platform ports. */
export class ConfigurationRoute {
    page: ConfigurationPage = 'game';
    visible = false;
    speed: Readback<CustomSpeedSettings> = {};
    speedDraft?: { enabled: boolean; text: string };
    endpointDraft: { host?: string; port?: string } = {};
    endpointError?: string;
    options: Readback<ClassicOptions> = {};
    overview: Readback<LibraryOverview> = {};
    importing = false;
    importMessage = '';
    importKind?: 'song' | 'directory';
    readonly offsets = new Map<string, number>();

    constructor(private readonly classic: ClassicRoundPort | undefined, private readonly library: ConfigurationPort,
        readonly tools?: ConfigurationTools) {}

    open(page: ConfigurationPage = 'game'): void { this.visible = true; this.select(page); }
    close(): void { this.visible = false; this.tools?.select(); }
    select(page: ConfigurationPage): void {
        if (page !== this.page && page === 'account') this.clearEndpointDraft();
        this.page = page;
        if (page === 'game') this.readGame();
        if (page === 'library' || page === 'import') this.refreshLibrary();
        this.tools?.select(page);
    }
    private read<T>(operation: () => T): Readback<T> {
        try { return { value: operation() }; }
        catch (error) { return { error: String(error) }; }
    }
    private port(): ClassicRoundPort {
        if (!this.classic) throw new Error('本机经典设置服务不可用');
        return this.classic;
    }
    readGame(): void {
        this.speed = this.read(() => this.port().customSpeed());
        this.speedDraft ??= this.speed.value && { enabled: this.speed.value.enabled, text: String(this.speed.value.speed) };
        this.options = this.read(() => this.port().classicOptions());
    }
    saveSpeed(): void {
        const draft = this.speedDraft;
        if (!draft) return;
        const next = this.read(() => this.port().setCustomSpeed(draft.enabled, draft.text));
        const error = next.error ?? next.value?.error;
        if (error) { this.speed = { value: this.speed.value, error }; return; }
        this.speed = next;
        draft.text = String(next.value!.speed);
    }
    saveEndpoint(online: OnlineRoute): void {
        const host = this.endpointDraft.host ?? online.state.serverHost ?? '';
        const port = (this.endpointDraft.port ?? String(online.state.serverPort ?? '')).trim();
        if (!/^[0-9]{1,5}$/.test(port) || Number(port) < 1 || Number(port) > 65535) {
            this.endpointError = '端口必须为 1–65535';
            return;
        }
        const error = online.setEndpoint(host, Number(port));
        if (error) this.endpointError = error;
        else this.clearEndpointDraft();
    }
    private clearEndpointDraft(): void {
        this.endpointDraft = {};
        this.endpointError = undefined;
    }
    setOffset(ms: number): void {
        const next = this.read(() => this.port().setClassicJudgeOffset(ms));
        this.options = next.error ? { value: this.options.value, error: next.error } : next;
    }
    refreshLibrary(): void { this.overview = this.read(() => this.library.summary()); }
    authorizeStorage(): void { this.library.authorizeStorage(); }
    pick(directory = false): void {
        if (this.importing) return;
        this.importKind = directory ? 'directory' : 'song';
        try {
            if (directory) this.library.pickDirectory();
            else this.library.pick();
            this.importing = true;
            this.importMessage = directory ? '正在选择 BlueCat3 文件夹' : '正在选择文件';
        }
        catch (error) { this.importMessage = String(error); }
    }
    acceptImport(state: string, detail?: string): void {
        if (state === 'picking' || state === 'importing') {
            if (state === 'importing') this.importMessage = detail || '正在导入曲库';
            return;
        }
        this.importing = false;
        this.importMessage = state === 'ready' ? detail || '导入完成' : state === 'failed' ? `曲库操作失败：${detail ?? '未提供原因'}` : '已取消选择';
        if (state === 'ready') this.refreshLibrary();
    }
}
