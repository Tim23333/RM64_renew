import type { ClassicPlayGeometry, PlayRect } from './classic-play-art';
import type { ClassicEffectOptions, RoundNote } from './round-session';

export const CLASSIC_PLAY_SPACE = Object.freeze({ width: 960, height: 640, separatorEndY: 521, noteLockY: 558 });

const TAP_FRAMES = { 4: [16, 17, 18, 19], 5: [38, 39, 40, 41, 42], 6: [54, 55, 56, 57, 58, 59] } as const;
export const CLASSIC_HOLD_HEAD_FRAMES = { 4: [12, 13, 14, 15], 5: [33, 34, 35, 36, 37], 6: [48, 49, 50, 51, 52, 53] } as const;
export const CLASSIC_HOLD_STRIP = 'NoteBoard1:11';
const GRAY_HEAD_START = { 4: 24, 5: 43, 6: 60 } as const;
type VisibilityEffect = ClassicEffectOptions['gameEffect'];
// 1.8.4-personal, assets/Table/mrock_SysParam_client.bin, Table23 rows 148–155.
const EFFECT_RANGES = { 1: [100, 427], 2: [213, 427], 3: [96, 512] } as const;

export function classicNoteAlpha(effect: VisibilityEffect, y: number): number {
    if (effect === 0) return 255;
    const [low, high] = EFFECT_RANGES[effect];
    const mid = (low + high) / 2;
    const rising = effect === 1 || (effect === 3 && y < mid);
    const start = effect === 3 && !rising ? mid : low;
    const end = effect === 3 && rising ? mid : high;
    const remaining = Math.min(1, Math.max(0, 1 - Math.trunc(y - start) / (end - start)));
    return Math.trunc((rising ? 1 - remaining : remaining) * 255);
}

const LOCK = CLASSIC_PLAY_SPACE.noteLockY;
const BOTTOM = CLASSIC_PLAY_SPACE.height;

export interface ClassicRibbonEdge {
    readonly x: number;
    readonly y: number;
    readonly width: number;
}

export interface ClassicHoldPose {
    readonly noteId: number;
    readonly head: ClassicRibbonEdge;
    readonly tail: ClassicRibbonEdge;
    readonly successorId: number | null;
    readonly horizontal?: true;
    readonly visibilityY: number;
    readonly gray: boolean;
}

export interface ClassicNoteSprite {
    readonly id: string;
    readonly frame: string;
    readonly rect: PlayRect;
    readonly visibilityY: number;
    readonly gray: boolean;
}

interface PrimaryPose {
    readonly x: number;
    readonly y: number;
    readonly visible: boolean;
    readonly visibilityY: number;
}

const extent = (depth: number, near: number, atLock: number) => near + (atLock - near) * depth / LOCK;
const centered = (x: number, y: number, width: number, height: number): PlayRect =>
    ({ x: x - width / 2, y: y - height / 2, width, height });

// An interleaved IMD can store a same-tick tail before its head. Only
// primary pose calculation depends on predecessor order. Keep the snapshot intact.
function poseOrder(notes: readonly RoundNote[]): readonly RoundNote[] {
    if (!notes.some(note => note[9] > note[0])) return notes;
    const visible = new Map<number, RoundNote>();
    for (const note of notes) visible.set(note[0], note);
    const ordered: RoundNote[] = [];
    for (const note of notes) {
        if (visible.has(note[9])) continue;
        let member: RoundNote | undefined = note;
        while (member) {
            ordered.push(member);
            member = visible.get(member[10]);
        }
    }
    return ordered;
}

/** The snapshot lists notes in original IMD ID order. Project all primary
 * actors first so a connector can consume the same pose used to draw its neighbor. */
export function projectClassicNotes(notes: readonly RoundNote[], chartUs: number, travelUs: number,
    board: Pick<ClassicPlayGeometry, 'keys' | 'lane'>, customScroll = false): { sprites: ClassicNoteSprite[]; holds: ClassicHoldPose[] } {
    const elapsed = (stamp: number) => (chartUs - stamp + travelUs) / travelUs;
    const depthAt = (time: number) => {
        const u = Math.max(0, time);
        return LOCK * (customScroll ? u * (3 + u * (3 + u)) / 7 : u ** 2);
    };
    const primary = new Map<number, PrimaryPose>();
    const sprites: ClassicNoteSprite[] = [];
    const holds: ClassicHoldPose[] = [];
    const add = (id: number, part: string, frame: number, rect: PlayRect, gray: boolean, visibilityY = rect.y + rect.height) => {
        if (rect.width > 0 && rect.y < BOTTOM && rect.y + rect.height > 0) {
            sprites.push({ id: `${part}:${id}`, frame: `NoteBoard1:${frame}`, rect, visibilityY, gray });
        }
    };

    for (const [id, stamp, , kind, , lane, , state, flag, previous, next, completedHold, tapHit, hiddenByFold, grayNote] of poseOrder(notes)) {
        const time = elapsed(stamp);
        let depth = state === 0 ? LOCK : depthAt(time);
        let y = depth;
        const predecessor = primary.get(previous);
        if (predecessor && state !== 1 && (flag & 0x20)) {
            if ((flag & 0x42) === 2) {
                y = predecessor.y;
                if (Math.abs(y - LOCK) < 1) depth = LOCK;
            } else if (kind === 1 && y > predecessor.y) {
                y = predecessor.y;
                depth = LOCK;
            }
        }
        const rail = board.lane(lane, depth);
        // In this core only terminal Slide transitions write slid. Its active
        // primary still supplies spatial data if a preceding ribbon references it.
        const terminalSlideEnded = kind === 1 && next < 0 && state === 3;
        const visible = time >= 0 && !terminalSlideEnded && !completedHold && !tapHit && !hiddenByFold;
        // A linked note samples the visibility effect once at the first available
        // member, so its horizontal strip, joints and Hold bodies fade together.
        const visibilityY = predecessor?.visibilityY ?? y;
        primary.set(id, { x: rail.center, y, visible, visibilityY });
        if (!visible) continue;
        const joint = (flag & 0x60) === 0x20;
        const gray = grayNote === true;
        const headFrame = kind === 0 ? TAP_FRAMES[board.keys][lane] : CLASSIC_HOLD_HEAD_FRAMES[board.keys][lane];
        const frame = joint ? (gray ? 7 : 6) : gray ? GRAY_HEAD_START[board.keys] + lane : headFrame;
        const part = joint ? 'joint' : kind === 0 ? 'tap' : kind === 1 ? 'slide-head' : 'hold-head';
        const width = joint ? extent(depth, 5, 125) : rail.width;
        const height = joint ? extent(depth, 3, 100) : extent(depth, 8, 66);
        add(id, part, frame, centered(rail.center, y, width, height), gray, kind === 0 ? undefined : visibilityY);
    }

    for (const [id, stamp, duration, kind, , lane, target, state, flag, , next, , , , grayNote] of notes) {
        const head = primary.get(id)!;
        if (!head.visible) continue;
        const gray = grayNote === true;
        if (kind === 1) {
            const rebase = (state === 0 || Math.abs(head.y - LOCK) < 1) && (!(flag & 0x20) || state !== 1);
            const depth = rebase ? LOCK : depthAt(elapsed(stamp));
            const start = board.lane(lane, depth).center;
            const end = board.lane(target, depth).center;
            const thickness = extent(depth, 3, 60);
            if (start !== end && head.y - thickness / 2 < BOTTOM && head.y + thickness / 2 > 0) {
                holds.push({ noteId: id, successorId: next < 0 ? null : next, horizontal: true,
                    tail: { x: Math.max(start, end), y: head.y, width: thickness },
                    head: { x: Math.min(start, end), y: head.y, width: thickness }, visibilityY: head.visibilityY, gray });
            }
            if (next < 0) {
                const size = extent(depth, 5, 105);
                const arrow = target < lane ? 0 : 2;
                add(id, 'slide-arrow', gray ? arrow + 1 : arrow, centered(end, head.y, size, size), gray, head.visibilityY);
            }
        } else if (kind === 2) {
            const tailTime = elapsed(stamp + duration);
            const freeDepth = depthAt(tailTime);
            const headDepth = state === 0 ? LOCK : depthAt(elapsed(stamp));
            const tailDepth = freeDepth > head.y ? headDepth : freeDepth;
            const linked = primary.get(next);
            const tailY = next >= 0 ? (linked?.y ?? 0) : Math.min(head.y, freeDepth);
            const tailX = linked?.x ?? board.lane(lane, tailDepth).center;
            if (head.y !== tailY && Math.min(head.y, tailY) < BOTTOM && Math.max(head.y, tailY) > 0) {
                holds.push({ noteId: id, successorId: next < 0 ? null : next, visibilityY: head.visibilityY, gray,
                    head: { x: head.x, y: head.y, width: extent(headDepth, 3, 60) },
                    tail: { x: tailX, y: tailY, width: extent(tailDepth, 3, 60) } });
            }
            if (next < 0 && tailTime >= 0) {
                add(id, 'hold-tail', gray ? 5 : 4,
                    centered(tailX, tailY, extent(tailDepth, 5, 135), extent(tailDepth, 4, 94)), gray, head.visibilityY);
            }
        }
    }
    return { sprites, holds };
}
