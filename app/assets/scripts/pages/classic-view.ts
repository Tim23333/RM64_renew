import { assetManager, Button, Color, director, Director, Graphics, ImageAsset, Label, Layers, Node, Sprite, SpriteFrame,
    Texture2D, UIOpacity, UITransform } from 'cc';
import type { Rect, Viewport } from '../../shell/ShellLayout';
import type { ClassicRoute } from './classic-route';
import type { RoundCore } from './round-session';
import type { ClassicDetailView } from './classic-detail-view';
import type { ClassicEntryView } from './classic-entry-view';
import type { ClassicEffectsArt } from './classic-effects';
import type { ClassicPauseView } from './classic-pause-view';
import type { ClassicResultView } from './classic-result-view';
import { ClassicVideoBackground } from './classic-video-background';
import { CLASSIC_PLAY_FRAMES, ClassicPlayGeometry } from './classic-play-art';
import type { ClassicPlayArt, ClassicPlayAtlas, ClassicPlayStage } from './classic-play-art';
import { ClassicEffectsState, ClassicEffectsView, ClassicFinishView } from './classic-effects';
import { classicBackdropRect, classicBoardBounds, classicFeedbackRects, classicGameplayPortrait, classicPauseRect, classicRoleBase,
    classicSuperTimeRect, DEFAULT_CLASSIC_PANEL, stageRect, stageTransform } from './classic-panel-layout';

const TEXT = new Color(239, 244, 255);
const NIGHT = new Color(16, 23, 41);
const ROLE_RING = [[16, 81], [95, 79], [176, 82]] as const;
const ROLE_ICON: Readonly<Record<number, number>> = {
    8: 1001, 9: 1002, 10: 1003, 13: 1004, 16: 1005, 17: 1006, 19: 1006, 20: 1100,
};

export class ClassicView {
    private root?: Node;
    private viewport!: Viewport;
    private signature = '';
    private playSignature?: string;
    private stage?: ClassicPlayStage;
    private controls?: Node;
    private backgroundSprite?: Sprite;
    private background?: { readonly roundId: number; readonly ref: string; settled?: boolean; frame?: SpriteFrame; texture?: Texture2D };
    private video?: ClassicVideoBackground;
    private videoActive = false;
    private portrait?: Sprite;
    private lifeBackplate?: Sprite;
    private finish?: ClassicFinishView;
    private judge?: Sprite;
    private hudRoot?: Node;
    private rivalScore?: Label;
    private scoreDigits: Sprite[] = [];
    private comboDigits: Sprite[] = [];
    private lifeSlots: Sprite[] = [];
    private roleSkills: { icon: Sprite; badge: Sprite; count: Label; pulse: ReturnType<ClassicEffectsArt['clip']> }[] = [];
    private itemUse?: { icon: Sprite; pulse: ReturnType<ClassicEffectsArt['clip']> };
    private lifeRefill?: ReturnType<ClassicEffectsArt['clip']>;
    private songProgress?: { rail: Sprite; cursor: Sprite };
    private effects?: ClassicEffectsView;
    private readonly effectsState = new ClassicEffectsState();
    private lastRound = 0;
    private lastEvent = 0;
    private lastGeneration = -1;
    private grade = -1;
    private gradeAtUs = 0;
    private gradeEntranceMs?: number;
    private loadingDrawScheduled?: string;

    constructor(
        private readonly parent: Node,
        private readonly route: ClassicRoute,
        private readonly back: () => void,
        private readonly detailView: ClassicDetailView,
        private readonly entryView: ClassicEntryView,
        private readonly art: ClassicPlayArt,
        private readonly pauseView: ClassicPauseView,
        private readonly resultView: ClassicResultView,
        private readonly presentRoute: () => void,
        private readonly roleArt: (id: number) => ClassicPlayAtlas,
    ) {}

    present(viewport: Viewport, force = false): void {
        const { route } = this;
        const packet = route.packet;
        const entry = packet?.state === 'result' ? undefined : route.entryPresentation;
        const entryOverlay = entry?.kind === 'items' || entry?.kind === 'role';
        const state = route.page === 'round' ? packet?.state : undefined;
        const showStage = state && state !== 'result' && !route.history && (!entry || entryOverlay);
        const background = packet?.background ?? route.detail?.background;
        const playSignature = showStage && packet ? JSON.stringify([packet.roundId, viewport, route.keys,
            packet.panel, packet.panelRoleId, packet.selectedRole?.id, background, packet.backgroundVideo]) : undefined;
        const presentationState = entry?.kind === 'items' ? 'entry-items' : packet?.state;
        const signature = JSON.stringify([route.page, route.detail?.id, packet?.roundId, presentationState,
            route.session.countdownAction, packet?.recordState, packet?.recordError,
            route.history?.sort, route.history?.data?.items.length, route.history?.error, route.error,
            packet?.state === 'paused' ? packet.classicOptions.judgeOffsetMs : undefined, route.judgeOffsetError, entry?.kind,
            packet?.background, route.detail?.background, route.detail?.titleImage]);
        if (force || signature !== this.signature || playSignature !== this.playSignature) {
            this.unmount(playSignature !== undefined && playSignature === this.playSignature);
            this.signature = signature;
            this.viewport = viewport;
            if (this.background && (packet?.roundId !== this.background.roundId ||
                    !state || state === 'result' || state === 'failed' || state === 'quit' || state === 'closed')) {
                this.clearBackground();
            }
            const update = () => this.present(viewport, true);
            if (route.history) {
                this.resultView.mountHistory(viewport, route, this.back, update);
            } else if (route.page === 'detail') {
                this.detailView.mount(viewport, route, {
                    start: () => { route.beginEntry(); update(); },
                    history: () => { route.showHistory(); update(); },
                    options: options => route.setOptions(options),
                    back: this.back,
                });
            } else if (state === 'result') {
                this.resultView.mount(viewport, route, {
                    reselect: () => { route.reselectResult(); this.presentRoute(); },
                    restart: () => { route.restart(); update(); },
                    history: () => { route.showHistory(); update(); },
                    retrySave: () => { route.retrySave(); update(); },
                });
            } else if (playSignature) {
                if (!this.stage) {
                    this.root = this.box(this.parent, 'ClassicPage', viewport.canvas);
                    this.fill(this.root, viewport.canvas, NIGHT);
                    this.mountStage(background);
                    this.playSignature = playSignature;
                }
                if (!entryOverlay) this.mountGameControls();
            }
        }
        if (entry && !route.history) {
            const onlineCover = entry.kind === 'loading' && entry.progress?.online ? entry.progress.cover : undefined;
            const waitingForCover = !!onlineCover && (this.background?.roundId !== packet?.roundId ||
                this.background?.ref !== onlineCover || !this.background?.settled);
            this.entryView.mount(viewport, route.detail!, entry.kind === 'loading' && waitingForCover ?
                { ...entry, waitingForCover } : entry, {
                confirm: () => { route.confirmEntry(); this.present(viewport); },
                skip: () => { route.confirmEntry(false); this.present(viewport); },
                purchase: packet?.entryPurchases ? id => { route.purchaseEntryItem(id); this.present(viewport); } : undefined,
                back: this.back,
            });
            if (entry.kind === 'loading' && packet) {
                const ref = entry.progress?.online ? onlineCover : packet.background ?? route.detail?.background;
                if (ref) {
                    // Reuse ClassicEntryView's full-screen backing, leaving its title-image slot,
                    // authored controls and live stage/progress updates untouched.
                    const slot = this.parent.getChildByName('ClassicEntry')!
                        .getChildByName('BackgroundCover')!.getComponent(Sprite)!;
                    this.mountBackground(packet.roundId, ref, slot);
                } else {
                    this.backgroundSprite = undefined;
                    this.clearBackground();
                }
            }
            if (entry.kind === 'loading' && (packet?.state === 'loading' || (packet?.state === 'entry' && !waitingForCover))) {
                const loadingFrame = `${packet.roundId}:${packet.state}`;
                if (this.loadingDrawScheduled !== loadingFrame) {
                    this.loadingDrawScheduled = loadingFrame;
                    director.once(Director.EVENT_AFTER_DRAW, () => route.loadingPresented(packet.roundId));
                }
            }
        }
        this.videoActive = this.video?.paint(packet?.videoFrame, packet?.videoError) ?? false;
        if (this.stage && packet?.core) this.paint(packet.core);
        if (packet?.state === 'result') this.resultView.update(route);
    }

    dispose(): void {
        this.unmount();
        this.clearBackground();
        this.signature = '';
    }

    private unmount(keepStage = false): void {
        this.detailView.hide();
        this.entryView.hide();
        this.pauseView.hide();
        this.resultView.hide();
        this.controls?.removeFromParent();
        this.controls?.destroy();
        this.controls = undefined;
        if (keepStage) return;
        this.video?.dispose();
        this.video = undefined;
        this.videoActive = false;
        this.stage?.dispose();
        this.stage = undefined;
        this.playSignature = undefined;
        this.root?.removeFromParent();
        this.root?.destroy();
        this.root = undefined;
        this.backgroundSprite = undefined;
        this.portrait = undefined;
        this.lifeBackplate = undefined;
        this.finish = undefined;
        this.judge = undefined;
        this.hudRoot = undefined;
        this.rivalScore = undefined;
        this.scoreDigits = [];
        this.comboDigits = [];
        this.lifeSlots = [];
        this.roleSkills = [];
        this.itemUse = undefined;
        this.lifeRefill = undefined;
        this.songProgress = undefined;
        this.effects = undefined;
    }

    private mountStage(background?: string): void {
        const { route, viewport } = this;
        const { canvas } = viewport;
        const packet = route.packet!;
        const bounds = classicBoardBounds(viewport, packet.panel);
        const geometry = new ClassicPlayGeometry(route.keys, canvas, bounds);
        const panel = packet.panel;
        if (background) this.mountBackground(packet.roundId, background);
        if (packet.backgroundVideo) {
            const sprite = this.picture('ClassicVideoBackground');
            this.positionPicture(sprite, stageRect(viewport, canvas, panel, 'background'));
            sprite.node.addComponent(UIOpacity).opacity = Math.round(stageTransform(panel, 'background').opacity * 255 / 100);
            this.video = new ClassicVideoBackground(sprite, packet.roundId);
        }
        const roleRect = (x: number, y: number, w: number, h: number): Rect => classicRoleBase(viewport, panel, x, y, w, h);
        const roleScale = roleRect(0, 0, 1, 1).width;
        if (packet.selectedRole) {
            const { x, y, width, height } = classicGameplayPortrait(viewport, panel);
            const portrait = this.portrait = this.entryView.mountGameplayPortrait(this.root!, packet.selectedRole,
                [480 - canvas.width / 2 + x, 320 - canvas.height / 2 + y, width, height], false);
            portrait.node.addComponent(UIOpacity).opacity = Math.round(stageTransform(panel, 'role').opacity * 255 / 100);
        }
        this.stage = this.art.mount(this.root!, geometry,
            packet.panelRoleId === undefined ? undefined : this.roleArt(packet.panelRoleId));
        this.stage.root.addComponent(UIOpacity).opacity = Math.round(stageTransform(panel, 'board').opacity * 255 / 100);
        this.effects = new ClassicEffectsView(this.stage.root, this.stage.boardGlow, this.root!, geometry, this.art.effects,
            () => { route.activateSuperTime(); this.present(viewport); });
        this.effects.layoutSuperTime(canvas, classicSuperTimeRect(viewport, panel), stageTransform(panel, 'st').opacity);
        this.hudRoot = this.box(this.root!, 'ClassicHud', viewport.canvas);
        this.mountGameHud();
        if (packet.pkOpponent) {
            const { safe } = viewport;
            const sx = safe.width / 960, sy = safe.height / 640;
            const box = { x: safe.x + 759 * sx, y: safe.y + 125 * sy, width: 201 * sx, height: 75 * sy };
            this.fill(this.box(this.hudRoot, 'PkRivalPlate', box), box, new Color(9, 24, 44, 220));
            this.label(this.box(this.hudRoot, 'PkRivalName', { x: box.x + 10 * sx, y: box.y + 5 * sy,
                width: box.width - 20 * sx, height: 26 * sy }), packet.pkOpponent.name || '对手', 19 * sy,
                TEXT, Label.HorizontalAlign.RIGHT);
            this.rivalScore = this.label(this.box(this.hudRoot, 'PkRivalScore', {
                x: box.x + 10 * sx, y: box.y + 34 * sy, width: box.width - 20 * sx, height: 32 * sy,
            }), '', 23 * sy, new Color(255, 213, 122), Label.HorizontalAlign.RIGHT);
        }
        if (packet.selectedRole) this.mountRoleSkills(roleRect, roleScale);
        this.judge = this.picture('JudgementSprite');
        this.judge.node.active = false;
        this.judge.node.addComponent(UIOpacity);
        this.finish = new ClassicFinishView(this.root!, viewport, this.art.finish);
    }

    private mountGameControls(): void {
        const { route, viewport } = this;
        const packet = route.packet!;
        const control = classicPauseRect(viewport, packet.panel);
        if (route.session.countdownAction === 'resume') {
            this.pauseView.mountResumeCountdown(this.root!, viewport);
        } else if (packet.state === 'playing') {
            const pause = this.picture('pause');
            this.controls = pause.node;
            this.placePicture(pause, CLASSIC_PLAY_FRAMES.pause, control);
            pause.node.addComponent(UIOpacity).opacity = Math.round(stageTransform(packet.panel, 'pause').opacity * 255 / 100);
            const button = pause.node.addComponent(Button);
            button.transition = Button.Transition.SPRITE;
            button.target = pause.node;
            button.normalSprite = pause.spriteFrame;
            button.pressedSprite = this.art.frame(CLASSIC_PLAY_FRAMES.pausePressed);
            pause.node.on(Button.EventType.CLICK, () => { route.pause(); this.present(viewport, true); });
        } else if (packet.state === 'paused' || packet.state === 'pausing') {
            this.pauseView.mount(this.root!, viewport, packet.state === 'paused', {
                canResume: true,
                resume: () => { route.resume(classicBoardBounds(viewport, packet.panel)); this.present(viewport, true); },
                restart: route.isPk ? undefined : () => { route.session.command('confirmButton'); route.restart(); this.present(viewport, true); },
                leaveLabel: route.isPk ? '退出对战' : undefined,
                leave: () => {
                    route.session.command('backButton');
                    route.leaveRound();
                    if (route.isPk) this.presentRoute();
                    else if (route.page === 'detail' && !route.error) this.back();
                    else this.present(viewport, true);
                },
                delay: {
                    valueMs: packet.classicOptions.judgeOffsetMs,
                    error: route.judgeOffsetError,
                    set: valueMs => { route.session.command('confirmButton'); route.setJudgeOffset(valueMs); this.present(viewport); },
                },
            });
        }
    }

    private mountRoleSkills(rect: (x: number, y: number, w: number, h: number) => Rect, scale: number): void {
        const sheet = this.art.roleSkills;
        const group = this.box(this.hudRoot!, 'PanelRoleSkill', this.viewport.canvas);
        for (let slot = 1; slot <= 3; ++slot) {
            const icon = this.picture(`RoleSkillIcon:${slot}`, group);
            this.positionPicture(icon, rect(...sheet.rect('PanelRoleSkill', `Icon${slot}`)));
            const [effectX, effectY] = ROLE_RING[slot - 1];
            const pulse = this.mountConsumptionRing(group, `SkillUse:${slot}`, rect(effectX, effectY, 50, 50));
            const badge = this.picture(`RoleSkillBadge:${slot}`, group);
            const control = sheet.control('PanelRoleSkill', `Badge${slot}`);
            const badgeRect = rect(...control.rect);
            sheet.setPicture(badge, control.image!);
            this.positionPicture(badge, badgeRect);
            const count = this.label(this.box(group, `RoleSkillCount:${slot}`, badgeRect), '', 12 * scale, TEXT,
                Label.HorizontalAlign.CENTER);
            count.isBold = true;
            icon.node.active = badge.node.active = count.node.active = false;
            this.roleSkills.push({ icon, badge, count, pulse });
        }
    }

    private paintRoleSkills(core: RoundCore): void {
        for (const [index, { icon, badge, count, pulse }] of this.roleSkills.entries()) {
            const skill = this.videoActive ? undefined : core.roleSkills?.[index];
            const at = skill === undefined ? undefined : this.effectsState.skillConsumedAt.get(skill.id);
            const age = at === undefined ? -1 : core.chartUs - at;
            const flashing = age >= 0 && age < pulse.durationUs;
            icon.node.active = badge.node.active = count.node.active = !!skill && (skill.remaining > 0 || flashing);
            if (skill && icon.node.active) {
                this.art.roleSkills.setPicture(icon, `Item:${ROLE_ICON[skill.id]}`);
                const text = String(skill.remaining);
                if (count.string !== text) count.string = text;
            }
            pulse.paint(age);
        }
    }

    private mountConsumptionRing(parent: Node, name: string, rect: Rect): ReturnType<ClassicEffectsArt['clip']> {
        const root = this.box(parent, name, { x: rect.x, y: rect.y, width: 0, height: 0 });
        root.setScale(rect.width / 50, rect.height / 50, 1);
        return this.art.effects.clip(root, 'item_50pix', [0, 0]);
    }

    private mountBackground(roundId: number, ref: string, slot?: Sprite): void {
        this.backgroundSprite = slot ?? this.picture('ClassicSongBackground');
        if (!slot) this.backgroundSprite.node.addComponent(UIOpacity).opacity =
            Math.round(stageTransform(this.route.packet!.panel, 'background').opacity * 255 / 100);
        const current = this.background;
        if (current?.roundId === roundId && current.ref === ref) {
            if (current.frame) this.applyBackground(current.frame);
            return;
        }
        this.clearBackground();
        const pending: NonNullable<ClassicView['background']> = { roundId, ref };
        this.background = pending;
        assetManager.loadRemote<ImageAsset>(ref, { cacheAsset: false }, (error, image) => {
            if (this.background !== pending) return;
            pending.settled = true;
            if (error) {
                console.warn('[RM64_CLASSIC_BACKGROUND_FAILED]', roundId, error.message);
                return;
            }
            const texture = new Texture2D();
            texture.image = image;
            const frame = new SpriteFrame();
            frame.texture = texture;
            pending.texture = texture;
            pending.frame = frame;
            this.applyBackground(frame);
        });
    }

    private applyBackground(frame: SpriteFrame): void {
        const sprite = this.backgroundSprite;
        if (!sprite) return;
        const panel = sprite.node.name === 'ClassicSongBackground' ? this.route.packet!.panel : undefined;
        const { width, height } = frame.originalSize;
        sprite.spriteFrame = frame;
        this.positionPicture(sprite, classicBackdropRect(this.viewport, panel ?? DEFAULT_CLASSIC_PANEL, width, height));
    }

    private clearBackground(): void {
        const background = this.background;
        this.background = undefined;
        background?.frame?.destroy();
        background?.texture?.destroy();
    }

    private mountGameHud(): void {
        const { safe, canvas } = this.viewport;
        const scaleX = safe.width / 960;
        const scaleY = safe.height / 640;
        const backplate = this.lifeBackplate = this.art.hud.picture(this.hudRoot!, 'GamingHud', 'PictureBG');
        this.positionPicture(backplate, { x: safe.x, y: safe.y, width: safe.width, height: 125 * scaleY });
        const panel = this.box(this.hudRoot!, 'PanelLife', {
            x: safe.x + 19 * scaleX, y: safe.y + 20 * scaleY, width: 320 * scaleX, height: 35 * scaleY,
        });
        for (let i = 0; i < 23; ++i) {
            const slot = this.art.hud.sprite(panel, `LifeSlot:${i}`, [0, 0, 11 * scaleX, 34 * scaleY],
                `Gaming:${i === 0 ? 4 : i}`);
            slot.node.active = false;
            slot.node.setPosition((13 * i + 5.5 - 160) * scaleX, 0.5 * scaleY);
            this.lifeSlots.push(slot);
        }
        const refill = this.box(this.hudRoot!, 'PictureEffectLifefill', {
            x: safe.x + 28 * scaleX, y: safe.y + 12 * scaleY, width: 0, height: 0,
        });
        refill.setScale(scaleX, scaleY);
        this.lifeRefill = this.art.effects.clip(refill, 'life_fill', [0, 0], { additive: false });
        const rail = this.art.hud.picture(this.hudRoot!, 'Progress', 'SongProgressRail');
        rail.type = Sprite.Type.FILLED;
        rail.fillType = Sprite.FillType.HORIZONTAL;
        const progressY = canvas.height / 640;
        this.positionPicture(rail, { x: 0, y: 2 * progressY, width: canvas.width, height: 2 * progressY });
        const cursor = this.art.hud.picture(this.hudRoot!, 'Progress', 'SongProgressCursor');
        rail.node.active = cursor.node.active = false;
        this.songProgress = { rail, cursor };
    }

    private paintGameHud(core: RoundCore): void {
        const { canvas } = this.viewport;
        const fill = Math.min(23, Math.max(0, Math.trunc(23 * core.stats.life / core.stats.maxLife)));
        this.lifeBackplate!.node.active = !this.videoActive;
        this.lifeSlots.forEach((slot, index) => { slot.node.active = !this.videoActive && index < fill; });
        this.paintLifeRefill(core);

        const { rail, cursor } = this.songProgress!;
        const progress = core.songProgress;
        if (!progress?.visible) {
            rail.node.active = cursor.node.active = false;
            return;
        }
        const { numeratorUs, denominatorUs } = progress;
        const xInDesign = Math.trunc(Math.fround(960 * Math.fround(numeratorUs / denominatorUs)));
        const start = Math.min(960, Math.max(0, xInDesign));
        const x = Math.min(947, start) * canvas.width / 960;
        rail.node.active = start < 960;
        rail.fillStart = start / 960;
        rail.fillRange = 1 - rail.fillStart;
        cursor.node.active = true;
        this.positionPicture(cursor, { x, y: -2 * canvas.height / 640,
            width: 13 * canvas.width / 960, height: 10 * canvas.height / 640 });
    }

    private paintLifeRefill(core: RoundCore): void {
        const effect = core.lifeEffect;
        const ageUs = effect ? core.chartUs - effect.startedChartUs : -1;
        this.lifeRefill!.paint(!this.videoActive && effect && ageUs < effect.durationUs ? ageUs : -1);
        if (effect?.source === 'item' && effect.sourceId === 2 && !this.itemUse) {
            const { safe } = this.viewport;
            const sx = safe.width / 960, sy = safe.height / 640;
            const icon = this.entryView.paintItemIcon(this.hudRoot!, effect.sourceId);
            this.positionPicture(icon, { x: safe.x + 648 * sx, y: safe.y + 74 * sy, width: 50 * sx, height: 50 * sy });
            const pulse = this.mountConsumptionRing(this.hudRoot!, 'ItemUse:2', {
                x: safe.x + 650 * sx, y: safe.y + 75 * sy, width: 50 * sx, height: 50 * sy,
            });
            this.itemUse = { icon, pulse };
        }
        if (this.itemUse) {
            const age = this.videoActive ? -1 : ageUs;
            this.itemUse.icon.node.active = age >= 0 && age < this.itemUse.pulse.durationUs;
            this.itemUse.pulse.paint(age);
        }
    }

    private paint(core: RoundCore): void {
        const { route } = this;
        const packet = route.packet!;
        this.stage!.drawNotes(core.notes, core.judgeUs, packet.travelUs, packet.classicOptions.gameEffect, packet.customScroll === true);
        const playing = packet.state === 'playing';
        if (this.portrait) this.portrait.node.active = !this.videoActive;
        // While paused, the core keeps the accepted chain lanes frozen.
        const held = playing ? packet.heldLanes : core.highlightLanes;
        this.stage!.setLaneLights(held, this.videoActive);
        this.stage!.setFoldKeys(core.foldKeyLanes);
        this.effects!.paint(core, this.effectsState, playing, this.videoActive);
        this.paintRoleSkills(core);
        if (core.roundId !== this.lastRound || core.generation !== this.lastGeneration) {
            this.lastRound = core.roundId;
            this.lastGeneration = core.generation;
            this.lastEvent = 0;
            this.grade = -1;
            this.gradeEntranceMs = undefined;
        }
        const event = core.events[core.events.length - 1];
        if (event && event[0] > this.lastEvent) {
            this.lastEvent = event[0];
            this.gradeAtUs = event[1];
            this.grade = event[6];
            this.gradeEntranceMs = undefined;
        }
        const resumeCountdown = route.session.countdownAction === 'resume';
        const remaining = route.session.remainingCountdownMs;
        if (resumeCountdown) this.pauseView.paintResumeCountdown(remaining ?? 0);
        this.finish!.paint(playing && !resumeCountdown ? route.finishPresentation : undefined);
        this.paintHud(core);
    }

    private paintHud(core: RoundCore): void {
        const { safe } = this.viewport;
        const panel = this.route.packet!.panel;
        const score = String(core.stats.score);
        const scoreX = safe.width / 960;
        const scoreY = safe.height / 640;
        const first = 745 - Math.floor(score.length / 2) * 28 - (score.length % 2 ? 14 : 0);
        this.digits(this.scoreDigits, 'ScoreDigit', score, CLASSIC_PLAY_FRAMES.scoreDigitStart,
            safe.x + first * scoreX, safe.y + 23 * scoreY, 30 * scoreX, 33 * scoreY, 255, 28 * scoreX);

        this.paintGameHud(core);
        const rival = this.route.packet!.pkOpponent;
        if (this.rivalScore && rival) {
            const next = rival.stale ? (rival.score === undefined ? '同步中' : `${rival.score} · 同步中`) :
                (rival.score?.toString() ?? '—');
            if (this.rivalScore.string !== next) this.rivalScore.string = next;
        }

        const judge = this.judge!;
        const age = (core.chartUs - this.gradeAtUs) / 1000;
        judge.node.active = !this.route.finishPresentation && this.route.session.countdownAction !== 'resume' &&
            this.grade >= 0 && this.grade <= 5 && age >= 0 && age < 650;
        if (!judge.node.active) {
            this.comboDigits.forEach(digit => { digit.node.active = false; });
            return;
        }
        const key = this.grade === 0 ? CLASSIC_PLAY_FRAMES.judgement.bestPerfect :
            this.grade === 4 ? CLASSIC_PLAY_FRAMES.judgement.great :
            this.grade === 5 ? CLASSIC_PLAY_FRAMES.judgement.miss : CLASSIC_PLAY_FRAMES.judgement.perfect;
        const [, , width, height] = this.art.bounds(key);
        if (age < 150) this.gradeEntranceMs = Math.trunc(age);
        const combo = this.grade === 5 || !core.stats.combo ? '' : String(core.stats.combo);
        const rects = classicFeedbackRects(this.viewport, panel, this.gradeEntranceMs ?? 149, width, height,
            combo.length, this.grade === 0);
        const alpha = Math.min(1, (650 - age) / 500) * 255 / 100;
        this.placePicture(judge, key, rects.judgement);
        const opacity = (layer: 'judgement' | 'combo') =>
            Math.round(alpha * stageTransform(panel, layer).opacity * (this.videoActive ? 0.72 : 1));
        judge.node.getComponent(UIOpacity)!.opacity = opacity('judgement');
        this.digits(this.comboDigits, 'ComboDigit', combo, CLASSIC_PLAY_FRAMES.comboDigitStart,
            rects.combo.x, rects.combo.y, combo ? rects.combo.width / combo.length : 0, rects.combo.height,
            opacity('combo'));
    }

    private picture(name: string, parent = this.root!): Sprite {
        const sprite = this.box(parent, name, { x: 0, y: 0, width: 1, height: 1 }).addComponent(Sprite);
        sprite.sizeMode = Sprite.SizeMode.CUSTOM;
        sprite.trim = false;
        return sprite;
    }

    private placePicture(sprite: Sprite, frame: string, { x, y, width, height }: Rect): void {
        sprite.spriteFrame = this.art.frame(frame);
        this.positionPicture(sprite, { x, y, width, height });
    }

    private positionPicture(sprite: Sprite, { x, y, width, height }: Rect): void {
        sprite.node.getComponent(UITransform)!.setContentSize(width, height);
        sprite.node.setPosition(x + width / 2 - this.viewport.canvas.width / 2,
            this.viewport.canvas.height / 2 - y - height / 2);
    }

    private digits(pool: Sprite[], name: string, text: string, first: number,
        x: number, y: number, width: number, height: number, alpha = 255, step = width): void {
        for (let i = 0; i < text.length; ++i) {
            if (!pool[i]) {
                pool[i] = this.picture(`${name}:${i}`, this.hudRoot!);
                pool[i].node.addComponent(UIOpacity);
            }
            const sprite = pool[i];
            sprite.node.active = true;
            sprite.node.getComponent(UIOpacity)!.opacity = alpha;
            this.placePicture(sprite, `board:${first + Number(text[i])}`, { x: x + i * step, y, width, height });
        }
        for (let i = text.length; i < pool.length; ++i) pool[i].node.active = false;
    }

    private box(parent: Node, name: string, { x, y, width, height }: Rect): Node {
        const node = new Node(name);
        node.layer = Layers.Enum.UI_2D;
        parent.addChild(node);
        node.addComponent(UITransform).setContentSize(width, height);
        node.setPosition(x + width / 2 - this.viewport.canvas.width / 2,
            this.viewport.canvas.height / 2 - y - height / 2);
        return node;
    }

    private fill(node: Node, { width, height }: Rect, color: Color): void {
        const graphic = node.addComponent(Graphics);
        graphic.fillColor = color;
        graphic.rect(-width / 2, -height / 2, width, height);
        graphic.fill();
    }

    private label(node: Node, value: string, font: number, color: Color, align: Label['horizontalAlign']): Label {
        const text = node.addComponent(Label);
        text.string = value;
        text.fontFamily = 'sans-serif';
        text.color = color;
        text.fontSize = font;
        text.lineHeight = font + 4;
        text.horizontalAlign = align;
        text.verticalAlign = Label.VerticalAlign.CENTER;
        text.overflow = Label.Overflow.SHRINK;
        text.enableWrapText = false;
        return text;
    }

}
