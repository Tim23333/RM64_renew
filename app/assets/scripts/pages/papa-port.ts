import type { AndroidCall } from './android-call';
import type { EntryRole } from './round-session';
import type { PapaHitFeedback } from '../PapaEffects';
import type { PapaRecordState, PapaResult as Result } from '../PapaResultPresentation';

const owner = 'com/cocos/game/Rm64Papa';

export type Chart = {
    id: string;
    title: string;
    artist: string;
    difficulty: number;
    rating: number;
    cover?: string;
    available: boolean;
};

export type Detail = {
    seconds: number;
    notes: number;
    judgements: number;
    history: { runs: number; best: number | null };
};

export type Frame = {
    phase: number;
    stage: number;
    score: number;
    life: number;
    combo: number;
    stars: number;
    countdown: number;
    withdraw: number;
    round: string;
    updated: number;
    offsetMs: number;
    feedback: Feedback[];
    events: [type: number, a: number, b: number, c: number][];
    entry?: { role: EntryRole; items: [] };
    notice?: number;
    recordState?: PapaRecordState;
    restartRecordState?: Frame['recordState'];
    result?: Result;
    hud: { life: number; capacity: number; score: number; stars: number; starPoints: number; progress?: number };
};

export type Placement = { mode: number; frame: number; x: number; y: number; scale: number;
    alpha: number; rotation: number; pivotX: number; pivotY: number };
export type Mesh = { mode: number; frame: number; vertices: number[] };
type Note = { id: number; kind: number; head: Placement; approach?: Placement; arrow?: Placement;
    outer?: Placement; body?: Mesh; secondary?: Mesh; link?: { alpha: number; x: number; y: number;
        scale: number; vertices: number[] } };
export type Feedback = PapaHitFeedback & { raw: number; grade: number; comboBefore: number };

type Presentation = { round: string; stage: number; notes: Note[] };
// Values mirror rm64/papa_session_abi.h. The page supplies the visible control.
const controls = { pause: 2, resume: 3, quit: 4, forcePause: 7, roleIntroArrived: 9 } as const;
const gates = { items: 4, role: 8 } as const;
export type PapaAction = keyof typeof controls;

export function papaPort(call: AndroidCall) {
    // Catalog, start and settings replies have a value/error envelope.
    // The frame and presentation paths return unwrapped JSON from the core.
    function read<T>(method: string, signature: string, ...args: (string | number | boolean)[]): T {
        const raw = call(owner, method, signature, ...args);
        if (typeof raw !== 'string') throw new Error(`星动原生接口 ${method} 未返回回执`);
        return JSON.parse(raw) as T;
    }

    function value<T>(method: string, signature: string, ...args: (string | number | boolean)[]): T {
        const reply = read<{ value: T } | { error: string }>(method, signature, ...args);
        if ('error' in reply) throw new Error(reply.error);
        return reply.value;
    }

    return {
        catalog: () => value<Chart[]>('catalog', '()Ljava/lang/String;'),
        detail: (id: string) => value<Detail>('detail', '(Ljava/lang/String;)Ljava/lang/String;', id),
        start(id: string, auto: boolean, previousRound?: string): Frame {
            return previousRound === undefined
                ? value<Frame>('start', '(Ljava/lang/String;Z)Ljava/lang/String;', id, auto)
                : value<Frame>('startRestart', '(Ljava/lang/String;ZLjava/lang/String;)Ljava/lang/String;', id, auto, previousRound);
        },
        tick: (ms: number, gate?: keyof typeof gates) =>
            read<Frame>('tickWithPresentation', '(II)Ljava/lang/String;', ms, gate ? gates[gate] : 0),
        control: (action: PapaAction) => read<Frame>('control', '(I)Ljava/lang/String;', controls[action]),
        restart: () => read<Frame>('restart', '()Ljava/lang/String;'),
        adjustOffset: (delta: -10 | 10) => value<Frame>('adjustPausedOffset', '(I)Ljava/lang/String;', delta),
        notes(frame: Frame): Note[] {
            const snapshot = read<Presentation>('presentation', '()Ljava/lang/String;');
            if (snapshot.round !== frame.round || snapshot.stage !== frame.stage) {
                throw new Error('星动绘制快照与当前局不一致');
            }
            return snapshot.notes;
        },
        close(): void { call(owner, 'close', '()V'); },
    };
}

export type PapaPort = ReturnType<typeof papaPort>;
