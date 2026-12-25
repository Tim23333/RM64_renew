import { Color, Label, Node } from 'cc';
import { papaResultStars } from '../PapaEffects';
import { papaResultPresentation } from '../PapaResultPresentation';
import type { PapaResult as Result } from '../PapaResultPresentation';
import type { PapaPage } from './papa-page';
import type { Chart, PapaPort } from './papa-port';

const RESULT_DIGITS = [28, 29, 30, 31, 32, 33, 34, 48, 35, 36] as const;

export class PapaResultView {
    private resultOverlay?: Node;
    private history = false;

    get sceneState() {
        return { ...this.receipt, chartId: this.selected.id,
            phase: this.history ? 'history' : this.resultOverlay ? 'preview' : 'result' };
    }
    private resultMotion?: { paint: (ageUs: number) => void; ageUs: number };

    constructor(private readonly ui: PapaPage, private readonly port: PapaPort, private readonly selected: Chart,
        private readonly select: () => void, private readonly retry: () => void,
        private readonly receipt: { roundId: string; score: number; outcome: number; recordState?: string; automatic: boolean }) {}

    update(dt: number): void {
        if (this.resultMotion) {
            this.resultMotion.ageUs += dt * 1_000_000;
            this.resultMotion.paint(this.resultMotion.ageUs);
            if (this.resultMotion.ageUs >= 2_340_000) this.resultMotion = undefined;
        }
    }

    handleBack(): boolean {
        if (!this.resultOverlay) return this.ui.back();
        this.dismissResultOverlay();
        return true;
    }

    private records(result: Result, message?: string): void {
        this.resultMotion = undefined;
        this.history = true;
        this.ui.recordPage(this.selected, this.port, () => this.show(result, message, false));
    }

    private dismissResultOverlay(): void {
        this.resultOverlay!.removeFromParent();
        this.resultOverlay!.destroy();
        this.resultOverlay = undefined;
    }

    show(r: Result, recordMessage?: string, animate = true): void {
        this.resultMotion = undefined;
        this.resultOverlay = undefined;
        this.history = false;
        this.ui.reset('', this.select);
        const layout = this.ui.layout;
        const presentation = papaResultPresentation(this.selected, r);
        const retry = () => this.retry();
        if (r.outcome === 0) {
            const page = 'PaPaSummarize';
            for (const name of ['Picture36', 'Picture28', 'Picture17', 'Picture18',
                'Picture13', 'Picture14', 'Picture15', 'Picture16']) {
                layout.picture(this.ui.page, page, name);
            }
            this.ui.coverRect(this.ui.page, this.selected.cover, layout.rect(page, 'Picture22'), '曲绘');
            layout.text(this.ui.page, page, 'Label1', this.selected.title).horizontalAlign = Label.HorizontalAlign.LEFT;
            layout.text(this.ui.page, page, 'Label2', this.selected.artist).horizontalAlign = Label.HorizontalAlign.LEFT;
            layout.text(this.ui.page, page, 'Label14', presentation.mode);
            for (const name of ['Picture8', 'Picture9', 'Picture10', 'Picture11', 'Picture45']) {
                layout.picture(this.ui.page, page, name);
            }
            const paint = papaResultStars(this.ui.effectArt, this.ui.page, presentation.stars.filter(Boolean).length);
            paint(animate ? 0 : 2_340_000);
            if (animate) this.resultMotion = { paint, ageUs: 0 };
            if (presentation.badge) layout.picture(this.ui.page, page, presentation.badge);
            const score = presentation.score;
            const scale = Math.min(1, 258 / (49 + 48 * (score.length - 1)));
            const x = 583 - (49 + 48 * (score.length - 1)) * scale / 2;
            for (let i = 0; i < score.length; ++i) {
                layout.sprite(this.ui.page, `PapaResultDigit:${i}`, [x + 48 * scale * i, 308 - 25.5 * scale,
                    49 * scale, 51 * scale], `NewCommon_2:${RESULT_DIGITS[Number(score[i])]}`);
            }
            try {
                const best = this.port.detail(this.selected.id).history.best;
                if (best !== null) {
                    for (const name of ['bgframe1', 'bgframe2', 'bgframe3']) layout.picture(this.ui.page, page, name);
                    layout.text(this.ui.page, page, 'Label15', '历史最高');
                    layout.text(this.ui.page, page, 'Label9', String(best));
                }
            } catch (error) {
                console.warn('[RM64_PAPA_RESULT_HISTORY]', String(error));
            }
            for (const [name, value] of Object.entries(presentation.labels)) layout.text(this.ui.page, page, name, value);
            layout.button(this.ui.page, page, 'Button2', () => this.select(), 'NewCommon_1:0');
            layout.button(this.ui.page, page, 'btnOnceMore', retry, 'NewCommon_1:0');
            const recordCard = (title: string, body: string) => {
                const overlay = layout.shade(this.ui.page, new Color(8, 12, 23, 243));
                this.resultOverlay = overlay;
                layout.caption(overlay, 'Heading', [200, 112, 560, 62], title, 35);
                layout.caption(overlay, 'Body', [120, 240, 720, 115], body, 28);
                const back = layout.caption(overlay, 'Back', [340, 470, 280, 80], '返回结算', 31);
                layout.hit(back.node, () => this.dismissResultOverlay());
            };
            layout.button(this.ui.page, page, 'Button1', () =>
                this.records(r, recordMessage), 'NewCommon_1:0');
            layout.button(this.ui.page, page, 'Button3', () => recordCard('成绩预览',
                presentation.preview));
            layout.text(this.ui.page, page, 'Label8', '再玩一次');
            layout.text(this.ui.page, page, 'Label11', '换首歌曲');
            layout.text(this.ui.page, page, 'Label16', '查看排行榜');
            layout.text(this.ui.page, page, 'Label7', '成绩预览');
            if (presentation.roleEffects) {
                const role = layout.caption(this.ui.page, 'RoleEffects', [25, 181, 195, 74],
                    presentation.roleEffects.replace('    ', '\n'), 19);
                role.enableWrapText = true;
                role.horizontalAlign = Label.HorizontalAlign.LEFT;
            }
        } else {
            const page = 'PaPaGameOver';
            layout.caption(this.ui.page, 'GameOver', [87, 159, 786, 142], 'GAME OVER', 78);
            layout.picture(this.ui.page, page, 'Picture4');
            layout.text(this.ui.page, page, 'Label5', presentation.difficulty);
            layout.text(this.ui.page, page, 'Label4', presentation.hitPercent);
            layout.text(this.ui.page, page, 'Label1', '不要灰心，再接再厉哦！再来一次吧！');
            layout.button(this.ui.page, page, 'BtnReturn', () => this.select(), 'NewCommon_1:0');
            layout.button(this.ui.page, page, 'BtnRetry', retry, 'NewCommon_1:0');
            layout.picture(this.ui.page, page, 'EnergyIcon');
            for (const name of ['Label2', 'Label3']) layout.text(this.ui.page, page, name);
        }
        if (recordMessage) layout.caption(this.ui.page, 'SaveError', [210, 93, 540, 42], recordMessage, 22);
        console.info(`[RM64_PAPA_PAGE] result outcome=${r.outcome} score=${r.recordScore} stars=${r.stars}`);
    }
}
