import { assetManager, BlockInputEvents, Button, Color, game, ImageAsset, Label, Mask, Node,
    Rect, Sprite, SpriteFrame, Texture2D, UIOpacity } from 'cc';
import type { Viewport } from '../../shell/ShellLayout';
import { loadPageResources, OriginalPage } from '../OriginalPage';
import type { RectData } from '../OriginalPage';
import { SCORE_REVEAL_MS, SCORE_ROLL_STEP_MS } from './classic-route';
import type { ClassicRoute } from './classic-route';
import { mountClassicHistory } from './classic-history-view';
import { ClassicEffectsArt } from './classic-effects';
import type { ClassicMotionLayout } from './classic-effects';

const RATINGS = ['', 'D', 'C', 'B', 'A', 'S', 'SS', 'SSS'] as const;
const GRADE_LIGHT_DELAY_MS = 300;
const GRADE_LIGHT = ['', 'light for A', 'light for A', 'light for A', 'light for A',
    'light for S', 'light for S', 'light for SSS'] as const;
interface ResultMotion extends ClassicMotionLayout { readonly digits: readonly string[] }

export interface ClassicResultActions {
    reselect: () => void;
    restart: () => void;
    history: () => void;
    retrySave: () => void;
}

/** R01/R02 presentation only. Remount on receipt changes; the owner keeps the frozen result. */
export class ClassicResultView {
    private art?: OriginalPage;
    private skin?: OriginalPage;
    private rankArt?: OriginalPage;
    private rankSkin?: OriginalPage;
    private motion?: ClassicEffectsArt<ResultMotion>;
    private root?: Node;
    private coverFrame?: SpriteFrame;
    private coverTexture?: Texture2D;
    private disposed = false;
    private animatedRound?: number;
    private animatedGeneration?: number;
    private beganMs = 0;
    private recordAtMs?: number;
    private paintMotion?: (ageMs: number) => void;

    constructor(private readonly parent: Node, private readonly paintRolePortrait: (node: Node, id: number) => void,
        private readonly player?: () => { name: string; avatarPath?: string } | undefined,
        private readonly paintAvatar?: (node: Node, path: string) => void,
        private readonly shareScore?: (text: string) => void) {}

    async load(): Promise<void> {
        if (this.disposed) throw new Error('ClassicResultView is disposed');
        if (this.art) return;
        const [art, skin, motion, rankArt, rankSkin] = await loadPageResources(own => Promise.all([
            own(OriginalPage.open('classic-result'), page => page.close()),
            own(OriginalPage.open('classic-result-wide'), page => page.close()),
            own(ClassicEffectsArt.load<ResultMotion>('classic-result-motion'), effect => effect.dispose()),
            own(OriginalPage.open('selection'), page => page.close()),
            own(OriginalPage.open('classic-rank9'), page => page.close()),
        ]));
        if (this.disposed || this.art) {
            art.close();
            skin.close();
            motion.dispose();
            rankArt.close();
            rankSkin.close();
        } else {
            this.art = art;
            this.skin = skin;
            this.motion = motion;
            this.rankArt = rankArt;
            this.rankSkin = rankSkin;
        }
    }

    mountHistory(viewport: Viewport, route: ClassicRoute, back: () => void, refresh: () => void): void {
        if (!this.art || !this.rankArt || !this.rankSkin || !this.motion || this.disposed) {
            throw new Error('ClassicResultView.load() must complete before mount');
        }
        this.hide();
        const motion = this.motion;
        this.root = mountClassicHistory(this.rankArt, this.rankSkin, digit => motion.frame(motion.model.digits[digit]),
            this.art, this.parent, viewport, route, back, refresh);
    }

    mount(viewport: Viewport, route: ClassicRoute, actions: ClassicResultActions): void {
        if (!this.art || !this.skin || this.disposed) throw new Error('ClassicResultView.load() must complete before mount');
        const packet = route.packet;
        const detail = route.detail;
        const result = packet?.core?.result;
        if (route.page !== 'round' || packet?.state !== 'result' || !detail || !result) {
            throw new Error('ClassicResultView requires the current frozen result and chart identity');
        }
        if (result.outcome !== 0 && result.outcome !== 1) throw new Error('Quit is not a result page');
        if (result.grades.length !== 6) throw new Error('Classic result requires P0/P1/P2/P3/Great/Miss');
        const generation = packet.core!.generation;
        if (this.animatedRound !== packet.roundId || this.animatedGeneration !== generation) {
            this.animatedRound = packet.roundId;
            this.animatedGeneration = generation;
            this.beganMs = game.totalTime;
            this.recordAtMs = undefined;
        }
        if (packet.newLocalRecord && this.recordAtMs === undefined) {
            this.recordAtMs = Math.max(SCORE_REVEAL_MS, game.totalTime - this.beganMs);
        }
        this.hide();
        const art = this.art;
        const skin = this.skin;
        const { canvas, safe } = viewport;
        const root = art.box(this.parent, 'ClassicResult',
            [480 - canvas.width / 2, 320 - canvas.height / 2, canvas.width, canvas.height]);
        this.root = root;
        root.addComponent(BlockInputEvents);
        // The authored result scene uses the visible 640-unit stage.
        const scale = Math.min(safe.width / 960, safe.height / 640);
        const width = safe.width / scale;
        const extra = width - 960;
        const left = -extra / 2;
        const right = left + width;
        const chromeLeft = left - safe.x / scale;
        const chromeRight = right + (canvas.width - safe.x - safe.width) / scale;
        const backgroundScale = Math.max(canvas.width / 960, canvas.height / 640);
        art.sprite(root, 'Background', [480 - 480 * backgroundScale, 320 - 320 * backgroundScale,
            960 * backgroundScale, 640 * backgroundScale], art.control('Summarize', 'Picture37').image!);
        const stage = art.box(root, 'Summarize', [left, 0, width, 640]);
        stage.setScale(scale, scale);
        stage.setPosition(safe.x + safe.width / 2 - canvas.width / 2,
            canvas.height / 2 - safe.y - safe.height / 2);
        const motion = this.motion!;
        const backgroundFlow = motion.clip(stage, 'ResultBackgroundFlow', [left - 480, -320], { additive: true });
        const final = result.outcome === 0 ? result.final : undefined;
        const grade = final ? RATINGS[final.rating] : undefined;
        const source = (name: string) => art.control('Summarize', name);
        const picture = (name: string, rect: RectData) => art.sprite(stage, name, rect, source(name).image!);
        const fromSource = (name: string, offset: number, stretch = 0): RectData => {
            const [x, y, w, h] = source(name).rect;
            return [x + offset, y, w + stretch, h];
        };
        const headerExtra = extra * 0.18;
        const bodyWidth = chromeRight - (left + 133);
        const body = this.mountPanelSlices(stage, 'Picture36', 'result-score-panel',
            [left + 133, 157, bodyWidth, 345], 332, 25);
        body.addComponent(Mask).type = Mask.Type.GRAPHICS_RECT;
        for (let x = 297; x < bodyWidth; x += 88) {
            skin.sprite(body, 'ResultPanelLamp', [480 - bodyWidth / 2 + x, 320 - 345 / 2, 88, 22],
                'result-panel-lamp-strip');
        }
        const frameLights = motion.clip(stage, 'ResultFrameLights', [left - 480, -320], { additive: true });
        const footer = source('Picture18');
        art.sprite(stage, 'ResultBottomRail', [chromeLeft, footer.rect[1], chromeRight - chromeLeft, footer.rect[3]], footer.image!);
        const lowerLight = motion.clip(stage, 'ResultLowerLight', [left - 480, -320], { additive: true });
        if (result.roleId) {
            this.paintRolePortrait(art.box(stage, 'ResultRolePortrait', [left, 276, 225, 333]), result.roleId);
            const contribution = result.roleContribution;
            const lines = [
                ['ResultRolePerfect', contribution?.perfectAdded ? `Perfect +${contribution.perfectAdded}` : ''],
                ['ResultRoleMiss', contribution?.missReduced ? `Miss -${contribution.missReduced}` : ''],
            ].filter(([, value]) => value);
            if (lines.length) {
                art.sprite(stage, 'ResultRoleTip', [left + 25, 160, 190, 150], 'Summarize:55');
                for (const [index, [name, value]] of lines.entries()) {
                    const line = art.caption(stage, name, [left + 40, 180 + index * 20, 160, 20], value, 20);
                    line.horizontalAlign = Label.HorizontalAlign.LEFT;
                    line.isBold = true;
                    line.color = name === 'ResultRolePerfect' ? new Color(255, 160, 231) : new Color(158, 213, 255);
                    line.enableOutline = true;
                    line.outlineColor = Color.BLACK;
                    line.outlineWidth = 1;
                }
            }
        }
        for (const name of ['Picture28', 'Picture17']) picture(name, fromSource(name, left));
        const cover = fromSource('Picture22', left);
        const coverLayer = art.box(stage, 'ResultCoverLayer', [480, 320, 0, 0]);
        const titleImage = packet.titleImage || detail.titleImage;
        const coverStatus = art.caption(coverLayer, 'CoverStatus', cover, titleImage ? '曲图读取中' : '曲图未提供', 18);
        if (titleImage) this.loadCover(root, coverLayer, titleImage, coverStatus, cover);
        if (chromeLeft < left) skin.sprite(stage, 'ResultHeaderLeftEdge', [chromeLeft, 0, left - chromeLeft, 102],
            'result-cover-cap-edge');
        skin.sprite(stage, 'Picture13', fromSource('Picture13', left), 'result-cover-cap');
        skin.sprite(stage, 'Picture14', [left + 166, 0, 99 + headerExtra, 102], 'result-title-fill');
        skin.sprite(stage, 'Picture15', [left + 265 + headerExtra, 0, 210, 102], 'result-header-swoop');
        const railStart = left + 475 + headerExtra;
        skin.sprite(stage, 'Picture16', [railStart, 0, chromeRight - railStart, 35],
            'result-header-rail');
        this.mountPanelSlices(stage, 'ResultScoreWell', 'result-score-well', [right - 233, 283, 218, 50], 27, 27);
        const player = this.player?.();
        if (player?.name) {
            this.mountPanelSlices(stage, 'ResultPlayerPlate', 'result-score-well', [right - 292, 33, 267, 56], 27, 27);
            const portrait: RectData = [right - 283, 38, 46, 46];
            if (player.avatarPath && this.paintAvatar) this.paintAvatar(art.box(stage, 'ResultPlayerAvatar', portrait), player.avatarPath);
            else art.caption(stage, 'ResultPlayerInitial', portrait, Array.from(player.name)[0], 24).color = new Color(143, 210, 255);
            const name = art.caption(stage, 'ResultPlayerName', [right - 225, 39, 187, 44], player.name, 23);
            name.horizontalAlign = Label.HorizontalAlign.LEFT;
            name.color = new Color(255, 207, 133);
        }
        this.mountPanelSlices(stage, 'ResultModePlate', 'result-score-well', [right - 192, 94, 176, 47], 27, 27);
        const mode = art.caption(stage, 'ResultMode', [right - 183, 94, 157, 47], '经典模式', 26);
        mode.color = new Color(255, 194, 236);
        mode.isBold = true;
        mode.enableOutline = true;
        mode.outlineColor = new Color(42, 15, 71);
        mode.outlineWidth = 2;
        const text = (name: string, value: string, rect: RectData) => {
            const label = art.caption(stage, name, rect, value, source(name).font!);
            label.isBold = name !== 'LabelMaxNote' && name !== 'Label15';
            return label;
        };
        text('Label1', detail.title, fromSource('Label1', left, headerExtra)).horizontalAlign = Label.HorizontalAlign.LEFT;
        text('Label2', detail.artist, fromSource('Label2', left, headerExtra)).horizontalAlign = Label.HorizontalAlign.LEFT;
        const difficulty = ['EASY', 'NORMAL', 'HARD', 'MX', 'SP'][detail.difficulty];
        text('Label14', `${detail.keys}KEY ${difficulty === undefined ? '难度未提供' : difficulty}`, fromSource('Label14', left));
        // Perfect is the documented aggregation of P0..P3; Great/Miss retain their own bins.
        const stats = [
            ['Picture11', 'Label6', result.maxCombo], ['Picture8', 'Label3', result.grades.slice(0, 4).reduce((a, b) => a + b, 0)],
            ['Picture9', 'Label4', result.grades[4]], ['Picture10', 'Label5', result.grades[5]],
        ] as const;
        for (const [index, [icon, name, value]] of stats.entries()) {
            const offset = left + extra * index / 3;
            picture(icon, fromSource(icon, offset));
            text(name, String(value), fromSource(name, offset));
        }
        const reference = [
            ['LabelMaxNote', '参考键数'], ['Label13', final ? String(final.stats.quota) : '未提供'],
            ['Label15', '满分成绩'], ['Label9', final ? String(final.stats.maximum) : '未提供'],
        ] as const;
        for (const [name, value] of reference) text(name, value, fromSource(name, left + extra));
        if (result.outcome === 1) art.caption(stage, 'Outcome', [left + 440, 115, 280, 42], '本局失败', 30);
        if (!grade) art.caption(stage, 'ResultRating', [left + 148, 200, 180, 38], '评级未提供', 24);
        this.mountMotion(stage, result.score, final?.rating ?? 0, left, right, [backgroundFlow, frameLights, lowerLight]);

        const saving = packet.recordState === 'saving';
        const saveFailed = packet.recordState === 'save-failed';
        if (saving || saveFailed) {
            const saveText = saving ? '本局成绩保存中…' : `保存失败：${packet.recordError ?? '原因未提供'}`;
            const status = art.caption(stage, 'SaveStatus', [left + 16, 591, width - 259, 28], saveText, 21);
            status.horizontalAlign = Label.HorizontalAlign.LEFT;
            status.enableWrapText = true;
            if (saveFailed) status.color = new Color(255, 150, 125);
        }
        const buttons: Button[] = [];
        let submitted = false;
        const bind = (sprite: Sprite, action: () => void, enabled: boolean, pressed: string, normal: string,
            leavePage = true) => {
            const button = sprite.node.addComponent(Button);
            button.transition = Button.Transition.NONE;
            button.interactable = enabled;
            sprite.color = enabled ? Color.WHITE : new Color(130, 130, 130);
            buttons.push(button);
            sprite.node.on(Node.EventType.TOUCH_START, () => {
                if (button.interactable) skin.setPicture(sprite, pressed);
            });
            const restore = () => skin.setPicture(sprite, normal);
            sprite.node.on(Node.EventType.TOUCH_END, restore);
            sprite.node.on(Node.EventType.TOUCH_CANCEL, restore);
            sprite.node.on(Button.EventType.CLICK, () => {
                // Old views/receipts cannot emit an action against a newer round or save state.
                if (this.root !== root || route.packet !== packet || !button.interactable || submitted) return;
                if (leavePage) {
                    submitted = true;
                    for (const item of buttons) item.interactable = false;
                }
                action();
            });
        };
        const button = (name: string, label: string, style: string, rect: RectData, title: string,
            size: number, action: () => void) => {
            const normal = `result-${style}-normal`;
            bind(skin.sprite(stage, name, rect, normal), action, !saving, `result-${style}-pressed`, normal);
            art.caption(stage, label, rect, title, size).isBold = true;
        };
        button('Button2', 'Label11', 'action', [right - 546, 443, 235, 91], route.isPk ? '返回房间' : '重新选曲', 28, actions.reselect);
        if (!route.isPk) button('btnOnceMore', 'Label8', 'action', [right - 262, 443, 235, 91], '重新开始', 28, actions.restart);
        button('Button1', 'Label16', 'rank', [right - 221, 551, 195, 67], route.isPk ? '对战详情' : '查看排行榜', 25, actions.history);
        const shareEnabled = !route.isPk && !saving && !saveFailed && !!final && !!this.shareScore;
        if (shareEnabled) {
            const rect: RectData = [left + 9, 553, 192, 66];
            bind(skin.sprite(stage, 'Button3', rect, 'result-share-normal'), () =>
                this.shareScore!(`${detail.title} · ${detail.keys}KEY ${difficulty ?? ''} · ${grade} · ${result.score}`),
                true, 'result-share-pressed', 'result-share-normal', false);
            art.caption(stage, 'ResultShareCaption', rect, '炫耀一下', 26).isBold = true;
        }
        if (packet.newLocalRecord) {
            const at = this.recordAtMs!;
            const newRecord = motion.clip(stage, 'ResultNewRecord', [right - 960 - 480, -320], { additive: true });
            const sharePulse = shareEnabled
                ? motion.clip(stage, 'ResultSharePulse', [left - 480, -320], { additive: true }) : undefined;
            const caption = art.caption(stage, 'ResultNewRecordCaption', [right - 446, 231, 203, 42], '新纪录', 27);
            caption.isBold = true;
            caption.enableOutline = true;
            caption.outlineColor = new Color(33, 18, 52);
            caption.outlineWidth = 2;
            caption.color = new Color(255, 216, 112);
            const fade = caption.node.addComponent(UIOpacity);
            const paint = this.paintMotion!;
            this.paintMotion = age => {
                paint(age);
                const since = age - at;
                newRecord.paint(since * 1000);
                sharePulse?.paint(since * 1000);
                const visibility = Math.min(1, Math.max(0, since / 90), Math.max(0, (450 - since) / 120));
                fade.opacity = Math.round(255 * visibility);
            };
        }
        if (saveFailed) {
            button('RetrySave', 'RetrySaveCaption', 'back', [left + 16, 547, 166, 38], '重试保存', 22, actions.retrySave);
        }
        if (route.error) {
            art.caption(stage, 'RouteError', [left + 16, 619, width - 259, 21], route.error, 17).horizontalAlign =
                Label.HorizontalAlign.LEFT;
        }
    }

    private mountPanelSlices(stage: Node, name: string, key: string, rect: RectData,
        left: number, right: number): Node {
        const group = this.art!.box(stage, name, rect);
        const [, , width, height] = rect;
        const x = 480 - width / 2;
        const y = 320 - height / 2;
        const [a, b] = [x + left, x + width - right];
        this.skin!.sprite(group, `${name}:left`, [x, y, left, height], `${key}-left`);
        this.skin!.sprite(group, `${name}:middle`, [a, y, b - a, height], `${key}-middle`);
        this.skin!.sprite(group, `${name}:right`, [b, y, right, height], `${key}-right`);
        return group;
    }

    update(route: ClassicRoute): void {
        if (!this.paintMotion) return;
        const age = Math.max(0, game.totalTime - this.beganMs);
        this.paintMotion(age);
        route.updateResultCues(age);
    }

    private mountMotion(stage: Node, score: number, rating: number, left: number, right: number,
        ambient: readonly { paint(ageUs: number): void }[]): void {
        const art = this.art!;
        const motion = this.motion!;
        const origin = art.box(stage, 'ResultRatingArt', [left, 0, 0, 0]);
        const grade = RATINGS[rating];
        const particles = grade ? motion.clip(origin, 'particle', [0, 0], { additive: true }) : undefined;
        const medal = grade ? motion.clip(origin, grade, [0, 0], { additive: false, hold: true }) : undefined;
        const light = GRADE_LIGHT[rating]
            ? motion.clip(origin, GRADE_LIGHT[rating], [0, 0], { additive: true }) : undefined;
        const digits = String(score).split('').map(Number);
        // Original actor 0x27119C uses groups of at most eight. Fit longer
        // frozen totals in that same span and retain every digit.
        const minimum = left + 372;
        const maximum = right - 243;
        const scale = Math.min(1, 8 / digits.length, (maximum - minimum) / (49 + 48 * (digits.length - 1)));
        const step = 48 * scale;
        const width = 49 * scale;
        const height = 51 * scale;
        const span = width + step * (digits.length - 1);
        const center = Math.min(maximum - span / 2, Math.max(minimum + span / 2,
            left + 583 + (right - left - 960) * 0.58));
        const start = center - span / 2;
        const slots = digits.map((_, i) => {
            const rect: RectData = [start + i * step, 306 - height / 2, width, height];
            const glyph = (name: string) => {
                const node = art.box(stage, name, rect);
                const sprite = node.addComponent(Sprite);
                sprite.sizeMode = Sprite.SizeMode.CUSTOM;
                const opacity = node.addComponent(UIOpacity);
                return (digit: number, alpha: number) => {
                    node.active = digit >= 0;
                    if (digit < 0) return;
                    const frame = motion.frame(motion.model.digits[digit]);
                    if (sprite.spriteFrame !== frame) sprite.spriteFrame = frame;
                    opacity.opacity = alpha;
                };
            };
            return { back: glyph(`ResultDigitFade:${i}`), front: glyph(`ResultDigit:${i}`) };
        });
        const headerLight = motion.clip(stage, 'ResultHeaderLight', [right - 967 - 480, -321], { additive: true });
        let frozenDigitsShown = false;
        let settled = false;
        this.paintMotion = age => {
            for (const loop of ambient) loop.paint(age * 1000);
            headerLight.paint(age * 1000);
            if (settled) return;
            const gradeAge = (age - SCORE_REVEAL_MS) * 1000;
            const lightDelayUs = GRADE_LIGHT_DELAY_MS * 1000;
            const lightAge = gradeAge > lightDelayUs ? gradeAge - lightDelayUs : -1;
            medal?.paint(gradeAge);
            light?.paint(lightAge);
            particles?.paint(gradeAge);
            const complete = age >= SCORE_REVEAL_MS;
            if (!frozenDigitsShown) {
                const tick = Math.max(0, Math.ceil(age / SCORE_ROLL_STEP_MS) - 1);
                slots.forEach(({ back, front }, i) => {
                    let digit = -1;
                    let previous = -1;
                    if (complete) digit = digits[i];
                    else if (i === 0) {
                        // The leading slot increments at 1800 / leadingDigit.
                        const leading = Math.ceil(age * digits[0] / SCORE_REVEAL_MS) - 1;
                        if (leading > 0) {
                            digit = leading;
                            if (leading > 1) previous = leading - 1;
                        }
                    } else if (tick > 0) {
                        // Decorative digits use a repeatable stream so remounts at
                        // the same age leave the displayed frame unchanged.
                        const roll = (t: number): number => (Math.imul(t + i * 41, 2654435761) >>> 16) % 10;
                        digit = roll(tick);
                        if (tick > 1) previous = roll(tick - 1);
                    }
                    back(i === 0 || previous === digit ? -1 : previous, 128);
                    front(digit, previous < 0 ? 255 : 200);
                });
                frozenDigitsShown = complete;
            }
            settled = complete && (!medal || gradeAge >= medal.durationUs) &&
                (!light || lightAge >= light.durationUs) && (!particles || gradeAge >= particles.durationUs);
        };
    }

    hide(): void {
        this.paintMotion = undefined;
        if (this.root) {
            this.root.removeFromParent();
            this.root.destroy();
            this.root = undefined;
        }
        this.coverFrame?.destroy();
        this.coverTexture?.destroy();
        this.coverFrame = undefined;
        this.coverTexture = undefined;
    }

    dispose(): void {
        this.disposed = true;
        this.hide();
        this.art?.close();
        this.art = undefined;
        this.skin?.close();
        this.skin = undefined;
        this.rankArt?.close();
        this.rankArt = undefined;
        this.rankSkin?.close();
        this.rankSkin = undefined;
        this.motion?.dispose();
        this.motion = undefined;
    }

    private loadCover(root: Node, stage: Node, url: string, status: Label, rect: RectData): void {
        assetManager.loadRemote<ImageAsset>(url, { cacheAsset: false }, (error, image) => {
            if (this.root !== root) return;
            if (error) { status.string = '曲图读取失败'; return; }
            const w = Math.min(image.width, image.height * rect[2] / rect[3]);
            const h = Math.min(image.height, image.width * rect[3] / rect[2]);
            const texture = new Texture2D();
            texture.image = image;
            const frame = new SpriteFrame();
            frame.reset({ texture, rect: new Rect((image.width - w) / 2, (image.height - h) / 2, w, h) });
            const sprite = this.art!.box(stage, 'SongCover', rect).addComponent(Sprite);
            sprite.sizeMode = Sprite.SizeMode.CUSTOM;
            sprite.spriteFrame = frame;
            this.coverFrame = frame;
            this.coverTexture = texture;
            status.node.active = false;
        });
    }
}
