import { Node } from 'cc';
import { ClassicEffectsArt } from './pages/classic-effects';
import type { ClassicMotionLayout } from './pages/classic-effects';

type Art = ClassicEffectsArt<ClassicMotionLayout>;
type Clip = ReturnType<Art['clip']>;
type Point = readonly [number, number];
type Hit = { uid: number; scale: number; rotation: number; repeatAfterMs: number };
export type PapaHitFeedback = { noteId: number; x: number; y: number; hit?: Hit | null };

type HitActor = { uid: number; clip: Clip; playedAt: number; boundAt: number; lastStart: number };

function stageOrigin(parent: Node, name: string): Node {
    const root = new Node(name);
    root.layer = parent.layer;
    root.setParent(parent);
    root.setPosition(-480, 320);
    return root;
}

/** Uses the scene clock for clips and the score clock for repeat and expiry. */
export class PapaEffects {
    private readonly hitRoot: Node;
    private readonly hits = new Map<number, HitActor>();
    private readonly allCombo: readonly Clip[];
    private readonly starReady: Clip;
    private readonly starLift: readonly [Clip, Clip];
    private noticeAt?: number;
    private nearStarAt?: number;
    private liftAt?: number;
    private sceneMs = 0;
    private points = 0;
    private stars = 0;

    constructor(private readonly art: Art, feedback: Node, board: Node, private readonly starCenters: readonly Point[]) {
        this.hitRoot = stageOrigin(feedback, 'PapaHitEffects');
        const stars = stageOrigin(board, 'PapaStarEffects');
        this.starReady = art.clip(stars, 'star01', [0, 0]);
        this.starLift = [art.clip(stars, 'star_open', [0, 0], { additive: false }),
            art.clip(stars, 'star_open_add', [0, 0])];

        const notice = stageOrigin(board, 'PapaAllCombo');
        this.allCombo = [art.clip(notice, 'allcombo_base_black', [0, 0], { additive: false }),
            art.clip(notice, 'allcombo_add_01', [0, 0]),
            art.clip(notice, 'allcombo_text', [0, 0], { additive: false }),
            art.clip(notice, 'allcombo_add_02', [0, 0])];
    }

    hit(feedback: PapaHitFeedback, stage: number): void {
        const { noteId, x, y, hit } = feedback;
        if (!hit) return;
        let actor = this.hits.get(noteId);
        if (!actor || actor.uid !== hit.uid) {
            actor?.clip.root.destroy();
            const clip = this.art.clip(this.hitRoot, `hit_${hit.uid}`, [0, 0]);
            actor = { uid: hit.uid, clip, playedAt: this.sceneMs, boundAt: stage, lastStart: stage };
            this.hits.set(noteId, actor);
        } else if (hit.repeatAfterMs > 0 && stage - actor.lastStart > hit.repeatAfterMs) {
            actor.playedAt = this.sceneMs;
            actor.lastStart = stage;
        }
        actor.boundAt = stage;
        const root = actor.clip.root;
        root.setPosition(x, -y);
        root.setScale(hit.scale, hit.scale, 1);
        root.angle = -hit.rotation;
    }

    setNotice(visible: boolean): void {
        this.noticeAt = visible ? this.noticeAt ?? this.sceneMs : undefined;
    }

    setStars(stars: number, points: number, animate: boolean): void {
        if (animate && stars > this.stars) {
            const [x, y] = this.starCenters[stars - 1];
            for (const clip of this.starLift) clip.root.setPosition(x, -y);
            this.liftAt = this.sceneMs;
            this.nearStarAt = undefined;
        } else if (animate && stars === this.stars && points !== this.points) {
            const remaining = stars * 36 - points;
            if (stars < this.starCenters.length && points > this.points && remaining >= 1 && remaining <= 3) {
                if (this.nearStarAt === undefined) {
                    const [x, y] = this.starCenters[stars];
                    this.starReady.root.setPosition(x, -y);
                    this.nearStarAt = this.sceneMs;
                }
            } else {
                this.nearStarAt = undefined;
            }
        }
        this.points = points;
        this.stars = stars;
    }

    advance(sceneDeltaMs: number): void { this.sceneMs += sceneDeltaMs; }

    paint(stage: number): void {
        for (const [id, actor] of this.hits) {
            if (stage - actor.boundAt > 500) {
                actor.clip.root.destroy();
                this.hits.delete(id);
            } else {
                actor.clip.paint(this.age(actor.playedAt));
            }
        }
        this.starReady.paint(this.age(this.nearStarAt));
        for (const clip of this.starLift) clip.paint(this.age(this.liftAt));
        for (const clip of this.allCombo) clip.paint(this.age(this.noticeAt));
    }

    private age(since?: number): number { return since === undefined ? -1 : (this.sceneMs - since) * 1000; }
}

/** The individual clips carry their authored reveal delays and final poses. */
export function papaResultStars(art: Art, parent: Node, stars: number): (ageUs: number) => void {
    const root = stageOrigin(parent, 'PapaResultStars');
    const bases: Clip[] = [];
    const flares: Clip[] = [];
    for (let number = stars; number >= 1; --number) {
        const name = `eff_finish_0${number}`;
        bases.push(art.clip(root, name, [0, 0], { hold: true, additive: false }));
        flares.push(art.clip(root, `${name}_add`, [0, 0]));
    }
    for (const flare of flares) flare.root.setSiblingIndex(root.children.length - 1);
    return age => {
        for (const base of bases) base.paint(age);
        for (const flare of flares) flare.paint(age);
    };
}
