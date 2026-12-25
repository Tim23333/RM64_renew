import { _decorator, Component, isValid } from 'cc';
import { loadPageResources, OriginalPage } from './OriginalPage';
import type { Viewport } from '../shell/ShellLayout';
import { ClassicEntryView } from './pages/classic-entry-view';
import { ClassicEffectsArt } from './pages/classic-effects';
import type { ClassicMotionLayout } from './pages/classic-effects';
import { callAndroid } from './pages/android-call';
import { libraryPort } from './pages/platform-port';
import { papaPort } from './pages/papa-port';
import type { Chart } from './pages/papa-port';
import { PapaPage } from './pages/papa-page';
import { PapaCatalog } from './pages/papa-catalog';
import { PapaPlay } from './pages/papa-play';
import { PapaResultView } from './pages/papa-result';

const { ccclass } = _decorator;

@ccclass('Rm64PapaVerification')
export class PapaVerification extends Component {
    exitToModes?: () => void;
    fromSharedModes = false;
    viewport?: () => Viewport;

    private readonly port = papaPort(callAndroid);
    private ui!: PapaPage;
    private catalog!: PapaCatalog;
    private active?: PapaCatalog | PapaPlay | PapaResultView;
    private stopped = false;
    private requestedChart?: string;

    get sceneState() {
        if (this.active instanceof PapaPlay || this.active instanceof PapaResultView) return this.active.sceneState;
        return { phase: this.catalog?.phase ?? 'loading', chartId: this.catalog?.chartId ?? this.requestedChart };
    }

    selectChart(id: string): boolean {
        if (!this.active || this.catalog.phase === 'loading') {
            this.requestedChart = id;
            return true;
        }
        return this.active === this.catalog && this.catalog.selectChart(id);
    }

    refreshCatalog(): boolean {
        if (this.active !== this.catalog || this.catalog?.phase !== 'catalog') return false;
        this.catalog.loadCatalog();
        return true;
    }

    autoStart(): void {
        if (this.active === this.catalog) this.catalog.autoStart();
    }

    async start(): Promise<void> {
        const ui = this.ui = new PapaPage(this.node, this.viewport);
        this.catalog = new PapaCatalog(ui, this.port, libraryPort(callAndroid),
            this.fromSharedModes, this.exitToModes, (chart, auto) => this.play(chart, auto));
        this.active = this.catalog;
        ui.reset('', () => this.catalog.returnToModes());
        try {
            const entry = ui.entry = new ClassicEntryView(this.node);
            const [layout, source, effects, levelArt] = await loadPageResources(own => Promise.all([
                own(OriginalPage.open(), page => page.close()),
                own(OriginalPage.open('papa-pages'), page => page.close()),
                own(ClassicEffectsArt.load<ClassicMotionLayout>('papa-effects'), art => art.dispose()),
                own(OriginalPage.open('song-level-digits'), page => page.close()),
                own(entry.load(), () => {
                    if (ui.entry === entry) {
                        ui.entry = undefined;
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
            ui.layout = layout;
            ui.source = source;
            ui.effectArt = effects;
            ui.levelArt = levelArt;
            if (this.fromSharedModes) {
                this.catalog.loadCatalog();
                if (this.requestedChart) this.catalog.selectChart(this.requestedChart);
                this.requestedChart = undefined;
            }
            else this.catalog.modes();
        } catch (error) {
            if (this.stopped || !isValid(this.node, true)) return;
            this.catalog.phase = 'error';
            this.requestedChart = undefined;
            ui.reset('模式资源加载失败');
            ui.label(ui.page, String(error), 0, 0, 900, 20);
            console.error('[RM64_PAPA_ASSETS_FAILED]', error);
        }
    }

    private play(chart: Chart, auto: boolean): void {
        const select = (message?: string) => {
            this.active = this.catalog;
            this.catalog.select(message);
        };
        const play = new PapaPlay(this.ui, this.port, chart, auto, () => {
            this.active = this.catalog;
            this.catalog.detail();
        }, select, (result, frame, message) => {
            const view = new PapaResultView(this.ui, this.port, chart, select, () => this.play(chart, auto),
                { roundId: frame.round, score: result.score, outcome: result.outcome,
                    recordState: frame.recordState, automatic: auto });
            this.active = view;
            view.show(result, message);
        });
        this.active = play;
        play.prepare();
    }

    update(dt: number): void { this.active?.update(dt); }

    handleBack(): boolean { return this.active?.handleBack() ?? false; }

    shutdown(): void {
        if (this.stopped) return;
        this.stopped = true;
        if (this.active instanceof PapaPlay) this.active.closeRound();
        this.active = undefined;
    }

    onDestroy(): void {
        this.shutdown();
        this.ui?.dispose();
    }
}
