import { RoundOwner } from './round-owner';
import {
    _decorator, Camera, Canvas, Color, Component, director, Director, EventKeyboard, game, Game, input, Input,
    isValid, KeyCode, Layers, native, Node, profiler, ResolutionPolicy, screen, sys, UITransform, view,
} from 'cc';
import { DEBUG, NATIVE } from 'cc/env';
import { papaPort } from './pages/papa-port';
import { registerGameApi } from './pages/game-api';
import type { ChartSelection, SceneState } from './pages/game-api';
import { PapaVerification } from './PapaVerification';
import { callAndroid } from './pages/android-call';
import { libraryPort, platformPort } from './pages/platform-port';
import { classicRoundPort } from './pages/round-session';
import type { ClassicPanelSettings, ClassicRolePreferences, ClassicRoundPort, ClassicSpeed, EntryRole, OnlineClassicEntry } from './pages/round-session';
import { ClassicRoute } from './pages/classic-route';
import type { ClassicFilters, ClassicKeys } from './pages/classic-route';
import { ClassicView } from './pages/classic-view';
import { classicBoardBounds } from './pages/classic-panel-layout';
import { ClassicPanelView } from './pages/classic-panel-view';
import { ClassicDetailView } from './pages/classic-detail-view';
import { ClassicEntryView } from './pages/classic-entry-view';
import { ClassicRoleView } from './pages/classic-role-view';
import { ClassicPauseView } from './pages/classic-pause-view';
import { ClassicResultView } from './pages/classic-result-view';
import { ClassicPlayArt, ClassicPlayAtlas } from './pages/classic-play-art';
import { SelectionView } from './pages/selection-view';
import { NativeOnlinePort, ONLINE_DIFFICULTIES } from './pages/online-port';
import { OnlineRoute } from './pages/online-route';
import { OnlineView } from './pages/online-view';
import { PkRoute } from './pages/pk-route';
import type { PkMatch } from './pages/pk-port';
import { PkView } from './pages/pk-view';
import { ConfigurationRoute } from './pages/configuration-route';
import type { ConfigurationPage } from './pages/configuration-route';
import { ConfigurationAvatar, ConfigurationView } from './pages/configuration-view';
import { ConfigurationTools, NativeConfigurationToolPort } from './pages/configuration-tools';
import { ConfigurationArt } from './pages/configuration-art';
import { createViewport, NO_INSETS, withSafeArea } from '../shell/ShellLayout';
import type { Action, Mode, ShellState, Viewport } from '../shell/ShellLayout';
import { ShellView } from '../shell/ShellView';
import { HomeView } from '../shell/HomeView';
import type { HomeAction, HomeSnapshot } from '../shell/HomeView';

const { ccclass } = _decorator;
const android = NATIVE && sys.os === sys.OS.ANDROID;
const platformBack = 'RM64_PLATFORM_BACK';
const platformFocusLost = 'RM64_PLATFORM_FOCUS_LOST';
const platform = platformPort(callAndroid);
const classicKeys: Partial<Record<Action, ClassicKeys>> = { 'classic-4': 4, 'classic-5': 5, 'classic-6': 6 };
const nextPkSpeed = { 1: 2, 2: 3, 3: 4, 4: 1 } as const;

@ccclass('Rm64LaunchSmoke')
export class LaunchSmoke extends Component {
    private canvas!: Node;
    private camera!: Camera;
    private shell!: ShellView;
    private home!: HomeView;
    private selection!: SelectionView;
    private classicDetail!: ClassicDetailView;
    private classicEntry!: ClassicEntryView;
    private roleView!: ClassicRoleView;
    private panelView!: ClassicPanelView;
    private panelSettings?: ClassicPanelSettings;
    private panelError?: string;
    private panelPreviewRole?: EntryRole;
    private panelPreviewRoleId?: number;
    private panelPreviewError?: string;
    private panelArt?: { id: number; atlas?: ClassicPlayAtlas; error?: string };
    private panelRoundId?: number;
    private roles?: ClassicRolePreferences;
    private roleError?: string;
    private roleDetailId?: number;
    private classicPause = new ClassicPauseView();
    private classicResult!: ClassicResultView;
    private classicArt?: ClassicPlayArt;
    private viewport?: Viewport;
    private size = { width: 0, height: 0 };
    private state: ShellState = { page: 'startup', startup: 'preparing' };
    private homeState: HomeSnapshot = { status: 'preparing', noticeIndex: 0 };
    private bootAssets: 'pending' | 'loading' | 'ready' = 'pending';
    private bootScheduled = false;
    private importCheckMs?: number;
    private readonly library = libraryPort(android ? callAndroid : undefined, () => { this.importCheckMs = 0; });
    private port?: ClassicRoundPort;
    private readonly roundOwner = new RoundOwner<ClassicRoute, PapaVerification, OnlineClassicEntry>();
    private get route(): ClassicRoute | undefined { return this.roundOwner.route; }
    private get papa(): PapaVerification | undefined { return this.roundOwner.papa; }
    private get onlineRound() { return this.roundOwner.online; }
    private readonly catalogs = new Map<ClassicKeys, ClassicRoute>();
    private classic?: ClassicView;
    private onlinePort?: NativeOnlinePort;
    private onlineRoute?: OnlineRoute;
    private onlineView?: OnlineView;
    private loadingOnline = false;
    private pkRoute?: PkRoute;
    private pkView?: PkView;
    private pkLegacySpeed?: ClassicSpeed;
    private pkMatch?: PkMatch;
    private loadingPk = false;
    private configuration?: ConfigurationRoute;
    private configurationToolPort?: NativeConfigurationToolPort;
    private configurationTools?: ConfigurationTools;
    private readonly configurationAvatar = new ConfigurationAvatar();
    private configurationView!: ConfigurationView;
    private configurationArt?: ConfigurationArt;
    private configurationPreview = false;
    private foreground = true;
    private closeGameApi?: () => void;
    private readonly onPlatformBack = (): void => this.back();
    private readonly onPlatformFocusLost = (): void => {
        this.route?.cancelResumeCountdown();
        this.route?.silenceResult();
    };
    private readonly onGameHide = (): void => {
        this.foreground = false;
        this.onPlatformFocusLost();
        // Android has already gated touches and issued requestPause from the Activity.
        if (!android) this.route?.pause();
    };
    private readonly onGameShow = (): void => {
        this.foreground = true;
        this.resize();
        const config = this.configuration;
        if (config?.visible && (config.page === 'library' || config.page === 'import')) {
            config.refreshLibrary();
            this.render();
        }
    };

    start(): void {
        profiler.hideStats();
        if (android) game.frameRate = platform.targetFps();
        this.canvas = new Node('Rm64ProductCanvas');
        this.canvas.layer = Layers.Enum.UI_2D;
        this.node.addChild(this.canvas);
        this.canvas.addComponent(UITransform);
        const cameraNode = new Node('LaunchCamera');
        this.canvas.addChild(cameraNode);
        cameraNode.setPosition(0, 0, 1000);
        this.camera = cameraNode.addComponent(Camera);
        this.camera.projection = Camera.ProjectionType.ORTHO;
        this.camera.near = 0;
        this.camera.far = 2000;
        this.camera.visibility = Layers.Enum.UI_2D;
        this.camera.clearColor = new Color(16, 23, 41);
        this.canvas.addComponent(Canvas).cameraComponent = this.camera;
        this.shell = new ShellView(this.canvas, action => this.navigate(action));
        this.home = new HomeView(this.canvas, action => this.navigate(action),
            (node, id) => { this.classicEntry.paintRolePortrait(node, id); },
            (node, path) => this.configurationAvatar.paint(node, path));
        this.configurationView = new ConfigurationView(this.canvas,
            (node, piece) => this.configurationArt!.paint(node, piece),
            (root, viewport) => this.home.mountPageNavigation(root, viewport), () => this.render(),
            () => this.navigate('classic-panel'), (node, path) => this.configurationAvatar.paint(node, path));
        this.selection = new SelectionView(this.canvas);
        this.classicDetail = new ClassicDetailView(this.canvas);
        this.classicEntry = new ClassicEntryView(this.canvas);
        this.roleView = new ClassicRoleView(this.canvas);
        this.panelView = new ClassicPanelView(this.canvas, this.camera);
        this.classicResult = new ClassicResultView(this.canvas, (node, id) => { this.classicEntry.paintRolePortrait(node, id); },
            () => {
                const profile = this.configurationTools?.profile;
                const name = profile?.nickname || this.roles?.profile?.name;
                return name ? { name, avatarPath: profile?.avatarPath } : undefined;
            },
            (node, path) => this.configurationAvatar.paint(node, path),
            android ? platform.shareResult : undefined);
        input.on(Input.EventType.KEY_UP, this.keyUp, this);
        if (android) {
            native.jsbBridgeWrapper.addNativeEventListener(platformBack, this.onPlatformBack);
            native.jsbBridgeWrapper.addNativeEventListener(platformFocusLost, this.onPlatformFocusLost);
        }
        game.on(Game.EVENT_HIDE, this.onGameHide);
        game.on(Game.EVENT_SHOW, this.onGameShow);
        view.on('canvas-resize', this.resize, this);
        this.resize();
        if (android && DEBUG) {
            this.closeGameApi = registerGameApi({
                canvas: this.canvas, camera: this.camera, foreground: () => this.foreground,
                selectChart: chart => this.selectChart(chart), autoStart: () => this.papa?.autoStart(),
                state: () => this.sceneState(), back: this.onPlatformBack, refresh: () => this.refreshScene(),
            }, callAndroid);
        }
        void this.open();
    }

    update(deltaSeconds: number): void {
        if (!this.foreground) return;
        if (this.returnPkRound() || this.returnOnlineRound()) return;
        this.updateImport(deltaSeconds * 1000);
        if (this.configuration?.visible || this.onlineRankVisible) return;
        if (!this.route || !this.classic || !this.viewport || this.route.page !== 'round') return;
        const packet = this.route.packet;
        if (packet && !this.route.error) {
            const id = packet.panelRoleId;
            const newRound = this.panelRoundId !== packet.roundId;
            this.panelRoundId = packet.roundId;
            if (id !== undefined && (this.panelArt?.id !== id || (newRound && this.panelArt.error))) {
                this.loadRolePanel(id);
            }
            if (id === undefined || this.panelArt?.atlas) {
                this.route.update(deltaSeconds * 1000, classicBoardBounds(this.viewport, packet.panel));
            } else if (this.panelArt?.error) this.route.error = this.panelArt.error;
        }
        if (!this.advancePkTerminal()) this.classic.present(this.viewport);
    }

    onDestroy(): void {
        this.closeGameApi?.();
        director.off(Director.EVENT_AFTER_DRAW, this.finishBoot, this);
        input.off(Input.EventType.KEY_UP, this.keyUp, this);
        if (android) {
            native.jsbBridgeWrapper.removeNativeEventListener(platformBack, this.onPlatformBack);
            native.jsbBridgeWrapper.removeNativeEventListener(platformFocusLost, this.onPlatformFocusLost);
        }
        game.off(Game.EVENT_HIDE, this.onGameHide);
        game.off(Game.EVENT_SHOW, this.onGameShow);
        view.off('canvas-resize', this.resize, this);
        this.releaseRound();
        this.pkRoute?.dispose();
        this.pkView?.dispose();
        this.onlinePort?.dispose();
        this.onlineView?.dispose();
        this.shell?.dispose();
        this.configurationView?.hide();
        this.configurationToolPort?.dispose();
        this.configurationAvatar.dispose();
        this.panelView?.hide();
        this.panelArt?.atlas?.dispose();
        this.panelArt = undefined;
        this.disposeBootAssets();
    }

    private disposeBootAssets(): void {
        this.home?.dispose();
        this.configurationArt?.dispose();
        this.configurationArt = undefined;
        this.selection?.dispose();
        this.classicDetail?.dispose();
        this.classicEntry?.dispose();
        this.roleView?.dispose();
        this.classicPause.dispose();
        this.classicResult?.dispose();
        this.classicArt?.dispose();
        this.classicArt = undefined;
    }

    private async open(): Promise<void> {
        if (this.bootAssets === 'loading') return;
        this.bootAssets = 'loading';
        if (this.bootScheduled) {
            director.off(Director.EVENT_AFTER_DRAW, this.finishBoot, this);
            this.bootScheduled = false;
        }
        this.homeState = { status: 'preparing', noticeIndex: 0 };
        this.show({ page: 'startup', startup: 'preparing' });
        try {
            // Page loaders can assign their assets when they settle. Allow a retry
            // only after all loaders from the previous attempt have finished.
            const loads = await Promise.allSettled([
                this.home.ready ? undefined : this.home.load(),
                this.selection.ready ? undefined : this.selection.load(),
                this.classicDetail.load(), this.classicEntry.load(), this.roleView.load(),
                this.classicPause.load(), this.classicResult.load(),
                this.classicArt ? undefined : this.loadClassicPlayArt(),
                this.configurationArt ? undefined : ConfigurationArt.load().then(art => { this.configurationArt = art; }),
            ]);
            if (!isValid(this as Component, true)) {
                this.disposeBootAssets();
                return;
            }
            for (const load of loads) {
                if (load.status === 'rejected') throw load.reason;
            }
            this.render();
            this.bootAssets = 'ready';
            this.scheduleBoot();
        } catch (error) {
            if (!isValid(this as Component, true)) return;
            const detail = `界面资源读取失败 · ${String(error)}`;
            this.homeState = { status: 'failed', detail, noticeIndex: 0 };
            this.show({ page: 'startup', startup: 'failed', detail });
        } finally {
            if (this.bootAssets === 'loading') this.bootAssets = 'pending';
        }
    }

    private async loadClassicPlayArt(): Promise<void> {
        const art = await ClassicPlayArt.load();
        if (isValid(this as Component, true)) this.classicArt = art;
        else art.dispose();
    }

    private scheduleBoot(): void {
        if (!this.viewport || this.bootAssets !== 'ready' || this.bootScheduled || this.homeState.status !== 'preparing') return;
        this.bootScheduled = true;
        director.once(Director.EVENT_AFTER_DRAW, this.finishBoot, this);
    }

    private finishBoot(): void {
        this.bootScheduled = false;
        if (this.bootAssets !== 'ready' || this.homeState.status !== 'preparing' || !isValid(this as Component, true)) return;
        if (!android) {
            this.homeState.status = 'ready';
            this.show({ page: 'lobby' });
            director.once(Director.EVENT_AFTER_DRAW, () => {
                console.info('[RM64_P0B_LAUNCH] platform=web classicAbi=not-linked');
            });
            return;
        }
        try {
            const abi = platform.abiVersion();
            this.port = classicRoundPort(callAndroid);
            this.bindOnline();
            this.bindConfigurationTools();
            this.readRoles();
            void this.configurationTools?.readProfile();
            this.homeState.status = 'ready';
            this.show({ page: 'lobby' });
            director.once(Director.EVENT_AFTER_DRAW, () => {
                console.info(`[RM64_P0B_LAUNCH] platform=android classicAbi=${abi}`);
            });
        } catch (error) {
            const detail = String(error);
            this.homeState = { status: 'failed', detail, noticeIndex: 0 };
            this.show({ page: 'startup', startup: 'failed', detail });
        }
    }

    private sceneState(): SceneState {
        if (this.state.page === 'startup') return { page: 'startup', phase: this.state.startup };
        if (this.configurationPreview) return { page: 'classic-panel' };
        if (this.configuration?.visible) return { page: 'settings', phase: this.configuration.page,
            busy: this.configuration.importing || !!this.configurationTools?.busy };
        if (this.papa) return { page: 'papa', mode: 'papa', ...this.papa.sceneState };
        if (this.route && !this.onlineRankVisible) {
            const route = this.route;
            const mode = this.roundOwner.pk ? 'pk' : this.onlineRound ? 'online' : 'classic';
            const packet = route.page === 'round' ? route.packet : undefined;
            const result = packet?.core?.result;
            const phase = route.history ? 'history' : route.session.countdownAction ? 'countdown' :
                packet?.state === 'confirming' ? 'confirming' : route.entryPresentation?.kind ?? packet?.state ?? route.page;
            return { page: route.page, mode, phase, keys: route.keys,
                chartId: mode === 'classic' && route.page !== 'catalog' ? route.detail?.id : undefined,
                roundId: packet?.roundId, recordState: packet?.recordState,
                score: result?.score ?? packet?.core?.stats.score, outcome: result?.outcome };
        }
        if (this.pkRoute && this.pkRoute.page !== 'closed')
            return { page: 'pk', mode: 'pk', phase: this.pkRoute.page, busy: this.pkRoute.busy };
        if (this.onlineRoute && this.onlineRoute.page !== 'closed')
            return { page: 'online', mode: 'online', phase: this.onlineRoute.page, busy: this.onlineRoute.busy };
        return { page: this.homeState.overlay ?? this.state.page, busy: this.loadingOnline || this.loadingPk };
    }

    private selectChart({ mode, id, keys }: ChartSelection): string | undefined {
        const current = this.sceneState();
        const catalog = current.phase === 'catalog' && (current.mode === 'classic' || current.mode === 'papa');
        if ((!catalog && current.page !== 'lobby' && !this.modePickerVisible) || this.selection.overlayVisible ||
                current.busy || this.importCheckMs !== undefined || !this.port) return 'return_to_catalog';

        // Validate against the local catalog before leaving the current page.
        if (mode === 'classic') {
            const candidates: ClassicKeys[] = keys ? [keys] : [4, 5, 6];
            keys = candidates.find(count => this.port!.catalog(count).some(chart => chart.id === id));
            if (!keys) return 'chart_not_found';
        } else if (!papaPort(callAndroid).catalog().some(chart => chart.id === id)) return 'chart_not_found';

        if (catalog && (current.mode !== mode || current.keys !== keys)) this.back();
        if (current.page === 'lobby') this.navigate('modes');
        if (this.modePickerVisible) this.navigate(mode === 'papa' ? 'papa' : `classic-${keys!}`);
        if (mode === 'papa') return this.papa?.selectChart(id) ? undefined : 'chart_unavailable';
        if (!this.route || this.route.keys !== keys || !this.route.selectById(id)) return 'chart_unavailable';
        this.menuCue(1);
        this.presentClassic();
        return undefined;
    }

    private refreshScene(): boolean {
        if (this.importCheckMs !== undefined || this.configurationTools?.confirmation ||
                this.configurationTools?.busy || this.configurationPreview) return false;
        if (this.configuration?.visible) {
            if (!['library', 'import', 'songs', 'classes'].includes(this.configuration.page)) return false;
            this.configuration.refreshLibrary();
            void this.configurationTools?.refresh();
            this.render();
        } else if (this.papa) return this.papa.refreshCatalog();
        else if (this.route?.page === 'catalog' && !this.onlineRound && !this.roundOwner.pk) {
            this.refreshCatalog();
        } else return false;
        return true;
    }

    private updateImport(deltaMs: number): void {
        if (this.importCheckMs === undefined) return;
        this.importCheckMs += deltaMs;
        if (this.importCheckMs < 250) return;
        this.importCheckMs = 0;
        const { state, detail } = this.library.status();
        if (this.configuration?.importing) {
            const old = this.configuration.importMessage;
            this.configuration.acceptImport(state, detail);
            if (state !== 'picking' && state !== 'importing') {
                this.importCheckMs = undefined;
                if (state === 'ready') {
                    this.readRoles();
                    for (const route of this.catalogs.values()) route.load();
                }
            }
            if (state === 'ready') void this.configurationTools?.readProfile();
            if (old !== this.configuration.importMessage) this.render();
            return;
        }
        if (state === 'picking' || state === 'importing') return;
        this.importCheckMs = undefined;
        if (state === 'ready') {
            if (this.route?.page === 'catalog') this.refreshCatalog();
            else void this.open();
        }
        else if (state === 'failed') {
            if (this.route?.page === 'catalog') {
                this.route.error = detail;
                this.presentClassic();
            } else {
                this.homeState.detail = detail;
                this.render();
            }
        }
    }

    private resize(): void {
        if (this.papa) return;
        const { width, height } = screen.windowSize;
        if (width <= 0 || height <= 0) return;
        const previous = this.viewport;
        const resized = !previous || this.size.width !== width || this.size.height !== height;
        const base = resized ? createViewport(width, height, NO_INSETS) : previous;
        if (resized) {
            const { canvas } = base;
            this.size = { width, height };
            view.setDesignResolutionSize(canvas.width, canvas.height, ResolutionPolicy.EXACT_FIT);
            this.camera.orthoHeight = canvas.height / 2;
            this.canvas.getComponent(UITransform)!.setContentSize(canvas.width, canvas.height);
        }
        const next = withSafeArea(base, sys.getSafeAreaRect(false));
        const safe = next.safe;
        if (!resized && safe.x === previous.safe.x && safe.y === previous.safe.y &&
            safe.width === previous.safe.width && safe.height === previous.safe.height) return;
        this.viewport = next;
        if (this.route?.packet?.state === 'playing') this.route.pause();
        if (this.classic) this.presentClassic();
        else this.render();
        this.scheduleBoot();
    }

    private show(state: ShellState): void {
        this.state = state;
        this.render();
    }

    private render(): void {
        this.reconcileOnlineOwner();
        if (!this.viewport) return;
        if (this.state.page === 'lobby' && !this.roundOwner.pk && this.pkView && this.pkRoute && this.pkRoute.page !== 'closed') {
            this.home.hide(); this.selection.hide(); this.shell.dispose(); this.onlineView?.hide();
            this.panelView.hide(); this.roleView.hide(); this.configurationView.hide();
            this.pkView.present(this.viewport, this.pkRoute);
            return;
        }
        this.pkView?.hide();
        if (this.state.page === 'startup') {
            this.home.hide(); this.selection.hide(); this.onlineView?.hide();
            this.panelView.hide(); this.roleView.hide(); this.configurationView.hide();
            if (this.state.startup === 'failed') this.shell.present(this.viewport, this.state);
            else this.shell.dispose();
            return;
        }
        if (this.configuration?.visible && !this.configurationPreview) {
            this.home.hide(); this.selection.hide(); this.shell.dispose(); this.onlineView?.hide();
            this.panelView.hide(); this.roleView.hide();
            this.configurationView.present(this.viewport, this.configuration, this.onlineRoute);
            return;
        }
        this.configurationView.hide();
        if (this.homeState.overlay === 'classic-panel') {
            this.home.hide();
            this.selection.hide();
            this.roleView.hide();
            this.onlineView?.hide();
            this.panelView.present(this.viewport, this.classicArt!, this.classicEntry, this.panelSettings,
                { ...this.panelPreview(), role: this.panelPreviewRole }, this.panelError, {
                    change: next => { this.panelSettings = next; },
                    skin: next => { this.panelSettings = next; this.readPanelPreviewRole(); this.render(); },
                    save: next => this.savePanel(next),
                    back: this.onPlatformBack,
                });
            return;
        }
        if (this.papa) return;
        if (this.classic) { this.presentClassic(); return; }
        if (this.homeState.overlay !== 'roles') this.roleView.hide();
        this.panelView.hide();
        if (this.state.page === 'modes') {
            this.home.hide();
            if (this.onlineRoute && this.onlineView && this.onlineRoute.page !== 'closed') {
                this.selection.hide();
                this.onlineView.present(this.viewport, this.onlineRoute);
                return;
            }
            this.onlineView?.hide();
            const enabled = { ...this.state.enabled, online: !!this.onlineRoute?.state.enabled };
            this.selection.modes(this.viewport, enabled, mode => this.navigate(mode), this.onPlatformBack);
        } else if (this.home.ready) {
            this.selection.hide();
            this.shell.dispose();
            const online = this.onlineRoute;
            const player = this.configurationTools?.profile;
            const home = { ...this.homeState, selectedRoleId: this.roles?.selectedRoleId, pkAvailable: !!this.pkRoute,
                player: player && { name: player.nickname, avatarPath: player.avatarPath } };
            this.home.present(this.viewport, home.overlay === 'online-account' && online
                ? { ...home, onlineAccount: { state: online.state, busy: online.busy, error: online.error?.message } }
                : home);
            if (this.homeState.overlay === 'roles') {
                this.roleView.present(this.viewport, this.roles, this.roleError, this.roleDetailId,
                    (id, inspect) => this.chooseRole(id, inspect),
                    (parent, background) => this.home.mountPlayerHeader(parent, this.viewport!, background, this.roles?.profile, home.player));
            }
        }
    }

    private modes(): void {
        const available = this.port !== undefined;
        const enabled: Record<Mode, boolean> = {
            'classic-4': available, 'classic-5': available, 'classic-6': available,
            papa: android, weekly: false, online: !!this.onlineRoute?.state.enabled,
        };
        this.show({ page: 'modes', enabled });
    }

    private navigate(action: Action | HomeAction): void {
        if (action !== 'back') this.menuCue(1);
        if (action === 'settings' || action === 'library' || action === 'online-account') {
            this.openConfiguration(action === 'settings' ? 'game' : action === 'library' ? 'library' : 'account');
        }
        else if (action === 'modes') this.modes();
        else if (action === 'online') void this.openOnline();
        else if (action === 'pk') void this.openPk();
        else if (action === 'back') this.back();
        else if (action === 'retry') void this.open();
        else if (action === 'account-login') void this.onlineRoute?.login('settings');
        else if (action === 'account-logout') void this.onlineRoute?.logout();
        else if (action === 'classic-panel') {
            if (this.configuration?.visible) this.configurationPreview = true;
            this.panelView.begin();
            this.panelSettings = undefined;
            this.panelPreviewRole = undefined;
            this.panelError = undefined;
            try {
                if (!this.port) throw new Error('打歌面板设置当前不可用');
                this.panelSettings = this.port.panelSettings();
                const roster = this.port.roles();
                this.panelPreviewRole = roster.roles.find(role => role.id === roster.selectedRoleId) ??
                    roster.roles.find(role => role.id === 1001);
                this.readPanelPreviewRole(roster.selectedRoleId);
            } catch (error) {
                this.panelError = String(error);
            }
            this.homeState.overlay = 'classic-panel';
            this.render();
        } else if (action === 'roles') {
            this.roleDetailId = undefined;
            this.readRoles();
            this.homeState.overlay = 'roles';
            this.render();
        } else if (action === 'announcement') {
            this.homeState.overlay = 'notice';
            this.homeState.noticeIndex = 0;
            this.render();
        } else if (action === 'notice-next' || action === 'notice-prev') {
            this.homeState.noticeIndex += action === 'notice-next' ? 1 : -1;
            this.render();
        } else if (action === 'papa' && android && this.modePickerVisible) this.openPapa();
        else {
            const keys = classicKeys[action];
            if (keys && this.port && this.viewport && this.modePickerVisible) {
                let route = this.catalogs.get(keys);
                if (!route) this.catalogs.set(keys, route = new ClassicRoute(keys, this.port));
                this.roundOwner.classic(route);
                this.classic = new ClassicView(this.canvas, route, this.onPlatformBack,
                    this.classicDetail, this.classicEntry, this.classicArt!, this.classicPause, this.classicResult,
                    () => this.presentClassic(), id => this.loadedPanel(id));
                this.refreshCatalog();
            }
        }
    }

    private get modePickerVisible(): boolean {
        return this.state.page === 'modes' && !this.configuration?.visible && !this.roundOwner.current &&
            (!this.onlineRoute || this.onlineRoute.page === 'closed');
    }

    private get onlineRankVisible(): boolean {
        return !!this.onlineRound?.rank && this.roundOwner.rankMatches(this.onlineRoute!.state.auth.epoch) &&
            this.onlineRoute?.ownsClassicRank(this.onlineRound.entry) === true;
    }

    private openConfiguration(page: ConfigurationPage): void {
        this.route?.cancelResumeCountdown();
        this.route?.pause();
        this.route?.silenceResult();
        this.classic?.dispose();
        this.configuration ??= new ConfigurationRoute(this.port, this.library, this.configurationTools);
        this.onlineRoute?.setAccountSettings(true);
        this.configuration.open(page);
        this.render();
    }

    private bindConfigurationTools(): void {
        if (this.configurationToolPort) return;
        const port = new NativeConfigurationToolPort(callAndroid,
            native.jsbBridgeWrapper, section => {
                const tools = this.configurationTools;
                if (section === 'songs-updated') this.refreshConfigurationCatalog();
                if (tools?.page === 'profile' || tools?.page === 'songs' || tools?.page === 'system') {
                    tools.message = '';
                    void tools.refresh();
                } else void tools?.readProfile();
            });
        this.configurationToolPort = port;
        this.configurationTools = new ConfigurationTools(port, () => {
            if (isValid(this.node, true)) this.render();
        }, () => this.refreshConfigurationCatalog());
    }

    private refreshConfigurationCatalog(): void {
        this.configuration?.refreshLibrary();
        if (this.route?.page === 'catalog') this.refreshCatalog();
    }

    private bindOnline(): void {
        if (this.onlinePort) return;
        const port = new NativeOnlinePort(callAndroid,
            native.jsbBridgeWrapper, next => {
                this.onlineRoute?.applyState(next);
                this.pkRoute?.applyState(next);
                if (this.state.page === 'modes' && this.onlineRoute?.page === 'closed') this.render();
            });
        try {
            this.onlineRoute = new OnlineRoute(port, () => this.render());
            this.pkRoute = new PkRoute(port, () => this.render(), match => this.openPkClassic(match));
            this.onlinePort = port;
        } catch (error) {
            port.dispose();
            console.error(`[RM64_ONLINE] Android 状态读取失败 · ${String(error)}`);
        }
    }

    private async openPk(): Promise<void> {
        const route = this.pkRoute;
        const source = this.state;
        if (!route || this.loadingPk || source.page !== 'lobby' || this.homeState.overlay) return;
        this.loadingPk = true;
        try {
            const page = this.pkView ??= new PkView(this.canvas,
                (parent, viewport) => {
                    if (route.page !== 'rooms') return this.home.mountPageNavigation(parent, viewport);
                    const player = this.configurationTools?.profile;
                    this.home.mountPlayerHeader(parent, viewport, true, route.profile,
                        player && { name: player.nickname, avatarPath: player.avatarPath }, true);
                }, {
                    self: () => {
                        const player = this.configurationTools?.profile;
                        return player && { name: player.nickname, avatarPath: player.avatarPath };
                    },
                    avatar: (node, path) => this.configurationAvatar.paint(node, path),
                    role: (node, id) => { this.classicEntry.paintRolePortrait(node, id); },
                    speed: () => this.pkLegacySpeed,
                    onSpeed: () => this.cyclePkSpeed(),
                });
            await page.load();
            if (isValid(this.node, true) && this.state === source && !this.homeState.overlay && !this.configuration?.visible) {
                this.readPkSpeed();
                route.open();
            }
        } catch (error) {
            console.error(`[RM64_PK] 页面打开失败 · ${String(error)}`);
        } finally {
            this.loadingPk = false;
        }
    }

    private readPkSpeed(): void {
        this.pkLegacySpeed = undefined;
        const port = this.port;
        try {
            if (port && !port.customSpeed().enabled) this.pkLegacySpeed = port.settings().speed;
        } catch (error) {
            console.error(`[RM64_PK] 读取调速失败 · ${String(error)}`);
        }
    }

    private cyclePkSpeed(): void {
        const speed = this.pkLegacySpeed, port = this.port;
        if (!port || speed === undefined || this.pkRoute?.page !== 'waiting') return;
        try {
            this.pkLegacySpeed = port.setSpeed(nextPkSpeed[speed]).speed;
            this.render();
        } catch (error) {
            console.error(`[RM64_PK] 保存调速失败 · ${String(error)}`);
        }
    }

    private async openOnline(): Promise<void> {
        const route = this.onlineRoute, source = this.state;
        if (!route?.state.enabled || this.loadingOnline || !this.modePickerVisible) return;
        this.loadingOnline = true;
        try {
            if (!this.onlineView) {
                const view = await OnlineView.create(this.canvas, (parent, viewport, compact) =>
                    this.home.mountPageNavigation(parent, viewport, compact), this.port, entry => this.openOnlineClassic(entry));
                if (!isValid(this.node, true)) { view.dispose(); return; }
                this.onlineView = view;
            }
            if (this.state === source && this.onlineRoute === route && this.modePickerVisible) route.open();
        } catch (error) {
            console.error(`[RM64_ONLINE] 页面打开失败 · ${String(error)}`);
        } finally {
            this.loadingOnline = false;
        }
    }

    private openPkClassic(match: PkMatch): void {
        const pk = this.pkRoute;
        const { entry: source, keys } = match;
        const difficulty = ONLINE_DIFFICULTIES.find(value => value === match.difficulty);
        if (!pk || pk.page !== 'waiting' || pk.admission?.match !== match) return;
        if (!source || (keys !== 4 && keys !== 5 && keys !== 6) || !difficulty) {
            throw new Error('匹配结果缺少可游玩的谱面');
        }
        if (this.state.page !== 'lobby' || !this.port || !this.viewport || this.classic || this.papa) {
            throw new Error('当前无法打开对战打歌页面');
        }
        const epoch = pk.state.auth.epoch;
        const entry: OnlineClassicEntry = { ...source, epoch, pkMatchId: match.id, keys, difficulty };
        const route = new ClassicRoute(keys, this.port);
        this.roundOwner.pkClassic(route, entry);
        this.pkMatch = match;
        this.pkView?.hide();
        this.home.hide();
        this.classic = new ClassicView(this.canvas, route, this.onPlatformBack,
            this.classicDetail, this.classicEntry, this.classicArt!, this.classicPause, this.classicResult,
            () => this.presentClassic(), id => this.loadedPanel(id));
        route.beginOnline(entry, {
            id: entry.chartId, song: entry.songId, revision: entry.chartRevision, title: match.title, artist: match.artist,
            keys, difficulty: ONLINE_DIFFICULTIES.indexOf(difficulty), rating: match.rating ?? null, available: true, history: {},
        }, () => pk.state.auth.epoch === epoch && !this.configuration?.visible);
        this.presentClassic();
    }

    private openOnlineClassic(entry: OnlineClassicEntry): void {
        const online = this.onlineRoute;
        if (this.state.page !== 'modes' || this.configuration?.visible || !online?.matchesClassicEntry(entry)
                || !this.port || !this.viewport || this.classic || this.papa) return;
        const detail = online.detail!;
        const chart = detail.selection;
        const route = new ClassicRoute(entry.keys, this.port);
        this.roundOwner.onlineClassic(route, entry);
        this.onlineView!.hide();
        this.selection.hide();
        this.classic = new ClassicView(this.canvas, route, this.onPlatformBack,
            this.classicDetail, this.classicEntry, this.classicArt!, this.classicPause, this.classicResult,
            () => this.presentClassic(), id => this.loadedPanel(id));
        route.beginOnline(entry, {
            id: entry.chartId, song: entry.songId, revision: entry.chartRevision,
            title: detail.song.title, artist: detail.song.artist, keys: entry.keys,
            difficulty: ONLINE_DIFFICULTIES.indexOf(entry.difficulty), rating: chart.rating ?? null,
            durationUs: chart.durationMs === undefined ? undefined : chart.durationMs * 1000,
            noteCount: chart.noteCount, available: true, history: { creator: chart.creator },
        }, () => this.onlineRoute === online && online.matchesClassicEntry(entry));
        this.presentClassic();
    }

    private releaseRound(): void {
        const papa = this.papa;
        this.roundOwner.release(); // PaPa closes synchronously before deferred Node destruction.
        this.classic?.dispose();
        this.classic = undefined;
        this.pkMatch = undefined;
        if (papa) {
            papa.node.removeFromParent();
            papa.node.destroy();
        }
    }

    private reconcileOnlineOwner(): void {
        const pk = this.roundOwner.pk;
        if (pk && this.pkRoute?.state.auth.epoch !== pk.entry.epoch) this.releaseRound();
        const source = this.onlineRound;
        if (!source) return;
        const online = this.onlineRoute;
        if (!online || online.state.auth.epoch !== source.entry.epoch ||
                (source.rank && !this.roundOwner.rankMatches(online.state.auth.epoch))) {
            this.releaseRound();
        }
    }

    private advancePkTerminal(): boolean {
        const match = this.pkMatch;
        const packet = this.roundOwner.pk?.route.packet;
        if (!match || packet?.recordState !== 'saved' ||
                (packet.state !== 'result' && packet.state !== 'failed')) return false;
        this.releaseRound();
        this.pkRoute?.finished(match);
        return true;
    }

    private returnPkRound(): boolean {
        const owned = this.roundOwner.pk;
        const match = this.pkMatch;
        const target = owned?.route.takeOnlineReturn();
        if (!target || !match) return false;
        this.releaseRound();
        if (target === 'catalog') this.pkRoute?.showRooms();
        else this.pkRoute?.finished(match);
        return true;
    }

    private returnOnlineRound(): boolean {
        const source = this.onlineRound;
        if (!source) return false;
        const target = source.route.takeOnlineReturn();
        if (!target) return false;
        if (target === 'rank') {
            const online = this.onlineRoute;
            return !!online && this.roundOwner.pinRank(online.state.auth.epoch) && online.showClassicRank(source.entry);
        }
        this.releaseRound();
        this.onlineRoute?.returnFromClassic(source.entry, target);
        this.render();
        return true;
    }

    private savePanel(value: ClassicPanelSettings): void {
        if (!this.port || this.homeState.overlay !== 'classic-panel') return;
        try {
            this.panelSettings = this.port.setStageSettings(value);
            this.panelError = undefined;
            this.back();
        } catch (error) {
            this.panelError = String(error);
            this.render();
        }
    }

    private readPanelPreviewRole(selectedRoleId?: number): void {
        this.panelPreviewRoleId = undefined;
        this.panelPreviewError = undefined;
        if (this.panelSettings?.skin !== 'role') return;
        try {
            const id = selectedRoleId ?? this.port!.roles().selectedRoleId;
            if (id < 1002 || id > 1016) return;
            this.panelPreviewRoleId = id;
            if (this.panelArt?.id !== id || this.panelArt.error) this.loadRolePanel(id);
        } catch (error) {
            this.panelPreviewError = String(error);
        }
    }

    private panelPreview(): { atlas?: ClassicPlayAtlas; message?: string; waitForAtlas?: boolean } {
        if (this.panelSettings?.skin !== 'role') return {};
        if (this.panelPreviewError) return { message: this.panelPreviewError, waitForAtlas: true };
        if (this.panelPreviewRoleId === undefined) return { message: '当前角色使用原版面板' };
        if (this.panelArt?.id === this.panelPreviewRoleId && this.panelArt.atlas) return { atlas: this.panelArt.atlas };
        return { message: this.panelArt?.error ?? '正在读取角色面板', waitForAtlas: true };
    }

    private loadRolePanel(id: number): void {
        this.panelArt?.atlas?.dispose();
        const request: NonNullable<LaunchSmoke['panelArt']> = { id };
        this.panelArt = request;
        const repaint = () => {
            if (this.homeState.overlay === 'classic-panel' && this.panelPreviewRoleId === id) this.render();
        };
        void ClassicPlayAtlas.load(`classic-role-panels/${id}`).then(atlas => {
            if (this.panelArt !== request) { atlas.dispose(); return; }
            request.atlas = atlas;
            repaint();
        }, error => {
            if (this.panelArt !== request) return;
            request.error = `角色面板读取失败 · ${String(error)}`;
            repaint();
        });
    }

    private loadedPanel(id: number): ClassicPlayAtlas {
        if (this.panelArt?.id !== id || !this.panelArt.atlas) throw new Error(`未加载本局角色面板 ${id}`);
        return this.panelArt.atlas;
    }

    private readRoles(): void {
        this.roles = undefined;
        this.roleError = undefined;
        try {
            if (!this.port) throw new Error('角色档案当前不可用');
            this.roles = this.port.roles();
        } catch (error) {
            this.roleError = String(error);
        }
    }

    private chooseRole(id: number, inspect: boolean): void {
        if (!this.port || this.homeState.overlay !== 'roles') return;
        if (id === this.roles?.selectedRoleId) {
            if (!inspect) return;
            this.roleDetailId = id;
            this.render();
            return;
        }
        const hadError = this.roleError !== undefined;
        try {
            this.roles = this.port.setRole(id);
            this.roleError = undefined;
        } catch (error) {
            this.roleError = String(error);
            this.render();
            return;
        }
        if (hadError) this.render();
        else this.roleView.select(this.roles.selectedRoleId);
    }

    private catalogFilters(keys: ClassicKeys): ClassicFilters | undefined {
        if (!android) return undefined;
        try {
            return platform.catalogFilters(keys);
        } catch (error) {
            console.warn('[RM64_CATALOG_FILTERS_UNAVAILABLE]', String(error));
            return undefined;
        }
    }

    private refreshCatalog(): void {
        const route = this.route!;
        route.load();
        route.refreshSettings();
        const filters = this.catalogFilters(route.keys);
        if (filters) route.setFilters(filters);
        this.presentClassic();
    }

    private presentClassic(): void {
        if (this.returnPkRound() || this.returnOnlineRound()) return;
        if (this.advancePkTerminal()) return;
        if (this.configuration?.visible) { this.render(); return; }
        if (this.onlineRankVisible) {
            this.classic!.dispose();
            this.onlineView!.present(this.viewport!, this.onlineRoute!);
            return;
        }
        if (this.onlineRound) this.onlineRound.rank = undefined;
        const route = this.route!;
        const viewport = this.viewport!;
        const classic = this.classic!;
        if (route.page === 'catalog') {
            classic.dispose();
            this.selection.catalog(viewport, route, () => { this.menuCue(1); this.presentClassic(); }, this.onPlatformBack,
                () => this.refreshCatalog(), android ? () => this.navigate('library') : undefined);
        } else {
            this.selection.hide();
            this.onlineView?.hide();
            classic.present(viewport, true);
        }
    }

    private openPapa(): void {
        this.selection.hide();
        const node = new Node('PapaVerificationRoute');
        node.layer = Layers.Enum.UI_2D;
        this.canvas.addChild(node);
        view.setDesignResolutionSize(960, 640, ResolutionPolicy.EXACT_FIT);
        this.camera.orthoHeight = 320;
        const papa = node.addComponent(PapaVerification);
        this.roundOwner.openPapa(papa);
        papa.viewport = () => this.viewport!;
        papa.exitToModes = this.onPlatformBack;
        papa.fromSharedModes = true;
    }

    private keyUp(event: EventKeyboard): void {
        if ((!android && event.keyCode === KeyCode.MOBILE_BACK) || event.keyCode === KeyCode.ESCAPE) this.back();
    }

    private menuCue(clip: 1 | 2): void {
        if (!android) return;
        try {
            platform.cue(clip);
        } catch (error) {
            console.warn('[RM64_MENU_CUE_FAILED]', String(error));
        }
    }

    private back(): void {
        this.menuCue(2);
        if (this.configurationPreview) {
            this.configurationPreview = false;
            this.homeState.overlay = undefined;
            this.configuration!.readGame();
            this.render();
            return;
        }
        if (this.configuration?.visible) {
            if (this.configuration.importing) return; // The native picker handles its own BACK first.
            if (this.configurationTools?.leaveDetail()) return;
            this.configuration.close(); this.configurationView.hide();
            this.onlineRoute?.setAccountSettings(false);
            if (this.classic) this.presentClassic(); else this.render();
            return;
        }
        if ((!this.classic || this.onlineRankVisible) && !this.papa && this.state.page === 'modes' &&
                this.onlineView && this.onlineRoute && this.onlineRoute.page !== 'closed') {
            this.onlineView.back(this.onlineRoute);
            return;
        }
        if (!this.roundOwner.pk && this.pkRoute && this.pkRoute.page !== 'closed') { this.pkRoute.back(); return; }
        if (this.selection.dismissOverlay()) return;
        if (this.papa) {
            if (this.papa.handleBack()) return;
            this.releaseRound();
            this.size = { width: 0, height: 0 };
            this.resize();
            this.modes();
        } else if (this.route && this.classic && this.viewport) {
            if (this.route.session.countdownAction === 'resume') this.route.cancelResumeCountdown();
            else if (this.route.packet?.state === 'paused' || this.route.packet?.state === 'pausing') {
                this.route.resume(classicBoardBounds(this.viewport, this.route.packet.panel));
            }
            else if (this.route.back()) {
                this.releaseRound();
                this.modes();
                return;
            }
            this.presentClassic();
        } else if (this.roleDetailId !== undefined) {
            this.roleDetailId = undefined;
            this.render();
        } else if (this.homeState.overlay === 'classic-panel' || this.homeState.overlay === 'online-account') {
            if (this.homeState.overlay === 'online-account') this.onlineRoute?.setAccountSettings(false);
            this.homeState.overlay = 'settings';
            this.render();
        } else if (this.homeState.overlay) {
            this.homeState.overlay = undefined;
            this.render();
        } else if (this.state.page === 'modes') this.show({ page: 'lobby' });
    }
}
