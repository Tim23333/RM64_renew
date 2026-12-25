import type { Node } from 'cc';
import type { RectData } from '../OriginalPage';
import type { EntryRole } from './round-session';
import { papaRecordMessage } from '../PapaResultPresentation';
import type { PapaResult } from '../PapaResultPresentation';
import type { Chart, Frame, PapaAction, PapaPort } from './papa-port';
import { GOLD, PapaPage } from './papa-page';
import { PapaPause } from './papa-pause';
import { PapaPlayView } from './papa-play-view';

type Opening =
    | { kind: 'items'; role: EntryRole }
    | { kind: 'role'; mask: Node; actor: Node; motion: 'in' | 'hold' | 'out'; elapsed: number };

export class PapaPlay {
    private board!: PapaPlayView;
    private pause?: PapaPause;
    private running = false;
    private elapsed = 0;
    private cadence = 0;
    private frame!: Frame;
    private pendingStart?: { drawn: boolean; previousRound?: string };
    private opening?: Opening;
    private restartRequested = false;

    get sceneState() {
        const frame = this.running ? this.frame : undefined;
        const phase = this.pendingStart ? 'loading' : !frame ? 'error' : this.opening?.kind ??
            (frame.withdraw ? 'leaving' : frame.phase === 3 ? 'paused' :
                frame.phase === 2 ? 'playing' : frame.phase === 1 ? 'countdown' : 'starting');
        return { phase, chartId: this.selected.id, roundId: frame?.round, score: frame?.score,
            recordState: frame?.recordState, automatic: this.automatic };
    }

    constructor(private readonly ui: PapaPage, private readonly port: PapaPort, private readonly selected: Chart,
        private readonly automatic: boolean, private readonly detail: () => void,
        private readonly select: (message?: string) => void,
        private readonly finish: (result: PapaResult, frame: Frame, message?: string) => void) {}

    handleBack(): boolean {
        if (this.running) {
            if (this.opening) {
                this.closeRound();
                this.detail();
                return true;
            }
            if (!this.frame.withdraw) {
                if (this.frame.phase === 3) this.control('resume');
                else if (this.frame.phase === 2) this.control('pause');
                else if (this.frame.phase === 1) this.control('forcePause'); // Pause during an entry or resume countdown.
            }
            return true;
        }
        return this.ui.back();
    }

    private items(role: EntryRole): void {
        this.opening = { kind: 'items', role };
        const accept = () => {
            if (this.opening?.kind !== 'items') return;
            this.ui.entry!.hide();
            if (role.id) this.showRole(role);
            else this.opening = undefined;
        };
        this.ui.entry!.mount(this.ui.surfaceViewport(), { ...this.selected, keys: 0 },
            { kind: 'items', role: role.id ? role : undefined, items: [], itemIds: [], error: papaRecordMessage(this.frame.restartRecordState) ?? '本局无可用道具' },
            { confirm: accept, skip: accept, back: () => this.handleBack() });
        console.info('[RM64_PAPA_PAGE] items');
    }

    private showRole(role: EntryRole): void {
        const art = this.ui.source;
        const source = 'PaPaRoleIntro';
        const mask = art.sprite(this.ui.page,'PapaRoleMask',[0,0,960,640],art.control(source,'picMask').image!).node;
        art.hit(mask,() => {});
        const panel = art.control(source,'Panel1');
        const rect = (name: string): RectData => {
            const [x,y,w,h] = art.rect(source,name);
            return [x-panel.rect[0]+480-panel.rect[2]/2,y-panel.rect[1]+320-panel.rect[3]/2,w,h];
        };
        const actor = this.ui.slice(art.sprite(mask,'PapaRoleActor',[-800,236,543,150],panel.image!),
            [91,0,93,0]).node;
        this.ui.entry!.mountGameplayPortrait(actor,role,rect('Picture36'));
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
            this.control('roleIntroArrived');
        } else {
            role.mask.removeFromParent();
            role.mask.destroy();
            this.opening = undefined;
            console.info('[RM64_PAPA_PAGE] role dismissed');
        }
    }

    prepare(previousRound?: string): void {
        this.clearBoard();
        const back = () => { this.closeRound(); this.detail(); };
        this.ui.reset('', back);
        this.ui.header('星动加载', back);
        const source = 'PaPaLoading';
        for (const name of ['Picture1','Picture7','Picture9']) this.ui.source.picture(this.ui.page,source,name);
        this.ui.source.caption(this.ui.page,'PapaLoadingTitle',[180,235,600,62],this.selected.title,36).color=GOLD;
        this.ui.source.caption(this.ui.page,'PapaLoadingStatus',[180,380,600,52],'正在准备谱面与音轨…',26);
        this.pendingStart = { drawn: false, previousRound };
        console.info('[RM64_PAPA_PAGE] loading');
    }

    private play(previousRound?: string): void {
        this.ui.reset('',undefined,true);
        this.restartRequested = false;
        this.elapsed = 0;
        this.cadence = 0;
        try {
            this.board = new PapaPlayView(this.ui, this.port, this.selected, () => {
                if (this.frame.phase === 2) this.control('pause');
            });
            this.frame = this.port.start(this.selected.id, this.automatic, previousRound);
            this.pendingStart = undefined;
            this.running = true;
            this.board.start(this.frame);
            this.items(this.frame.entry!.role);
        } catch (error) {
            this.failure(error, this.detail);
        }
    }

    update(dt: number): void {
        if (this.pendingStart) {
            if (!this.pendingStart.drawn) { this.pendingStart.drawn = true; return; }
            this.play(this.pendingStart.previousRound);
            return;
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
            if (this.running) this.board.paint(this.frame);
        } catch (error) {
            this.failure(error);
        }
    }

    private tick(ms: number): void {
        const opening = this.opening;
        const roleWasMoving = opening?.kind === 'role' && opening.motion !== 'hold';
        this.board.advance(ms);
        this.accept(this.port.tick(ms, opening?.kind));
        if (this.opening === opening && roleWasMoving) this.animateRole(ms);
    }

    private control(action: PapaAction): void {
        try {
            this.accept(this.port.control(action));
        } catch (error) {
            this.failure(error);
        }
    }

    private restart(): void {
        try {
            this.restartRequested = true;
            this.accept(this.port.restart());
        } catch (error) {
            this.restartRequested = false;
            this.failure(error);
        }
    }

    private accept(frame: Frame): void {
        this.frame = frame;
        if (this.frame.result) {
            const result = this.frame.result;
            if (result.outcome === 2 && this.restartRequested) {
                // restart() already releases playback and retains the old record.
                this.running = false;
                this.prepare(this.frame.round);
            } else {
                this.closeRound();
                const message = papaRecordMessage(this.frame.recordState);
                if (result.outcome === 2) this.select(message);
                else this.finish(result, frame, message);
            }
            return;
        }
        this.board.accept(frame);
        if (this.opening?.kind === 'role' && this.opening.motion === 'hold' &&
            this.frame.events.some(([type]) => type === 20)) {
            this.opening.motion = 'out';
            this.opening.elapsed = 0;
        }
        if (frame.phase === 3 && !this.pause) {
            this.pause = new PapaPause(this.ui, frame.offsetMs,
                action => this.control(action), () => this.restart(), delta => {
                    this.frame = this.port.adjustOffset(delta);
                    return this.frame.offsetMs;
                });
            this.pause.show();
        } else if (frame.phase !== 3) {
            this.dismissPause();
        }
    }

    private dismissPause(): void {
        this.pause?.dismiss();
        this.pause = undefined;
    }

    private clearBoard(): void {
        this.dismissPause();
        this.opening = undefined;
    }

    private failure(error: unknown, back: () => void = this.select): void {
        this.closeRound();
        this.ui.failure(error, back);
    }

    closeRound(): void {
        const ownsNative = this.running || this.pendingStart?.previousRound !== undefined;
        this.pendingStart = undefined;
        this.clearBoard();
        this.running = false;
        if (ownsNative) this.port.close();
    }
}
