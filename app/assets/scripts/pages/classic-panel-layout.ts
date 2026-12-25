import type { Rect, Viewport } from '../../shell/ShellLayout';
import type { BoardBounds, ClassicPanelSettings, StageLayer, StageLayout, StageTransform, ViewBounds } from './round-session';

export const STAGE_LAYERS = ['st', 'judgement', 'combo', 'board', 'role', 'background', 'pause'] as const;
export const DEFAULT_STAGE_TRANSFORM: StageTransform = { x: 0, y: 0, size: 100, opacity: 100 };
export const DEFAULT_STAGE_LAYERS = Object.fromEntries(STAGE_LAYERS.map(key => [key, DEFAULT_STAGE_TRANSFORM])) as StageLayout;
export const DEFAULT_CLASSIC_PANEL: ClassicPanelSettings = { widthPercent: 100, verticalOffsetPercent: 0, skin: 'classic' };
export function stageTransform(panel: ClassicPanelSettings, layer: StageLayer): StageTransform {
    return panel.layers?.[layer] ?? DEFAULT_STAGE_TRANSFORM;
}

export function arrangeStageRect({ canvas }: Viewport, rect: Rect, transform: StageTransform): Rect {
    const scale = transform.size / 100;
    return { x: rect.x + rect.width * (1 - scale) / 2 + canvas.width * transform.x / 100,
        y: rect.y + rect.height * (1 - scale) / 2 + canvas.height * transform.y / 100,
        width: rect.width * scale, height: rect.height * scale };
}

export function stageRect(viewport: Viewport, rect: Rect, panel: ClassicPanelSettings, layer: StageLayer): Rect {
    return arrangeStageRect(viewport, rect, stageTransform(panel, layer));
}

export function classicBoardBase({ canvas }: Viewport, panel: ClassicPanelSettings): Rect {
    const width = canvas.width * (panel.widthPercent / 100);
    const height = canvas.height * (1 + panel.verticalOffsetPercent / 100);
    return { x: (canvas.width - width) / 2, y: 0, width, height };
}

export function classicBoard(viewport: Viewport, panel: ClassicPanelSettings): Rect {
    return stageRect(viewport, classicBoardBase(viewport, panel), panel, 'board');
}

export function classicBoardBounds(viewport: Viewport, panel: ClassicPanelSettings): BoardBounds {
    return { ...normalize(viewport, classicBoard(viewport, panel)),
        pause: normalize(viewport, classicPauseRect(viewport, panel)),
        st: normalize(viewport, classicSuperTimeRect(viewport, panel)) };
}

export function classicSuperTimeRect(viewport: Viewport, panel: ClassicPanelSettings): Rect {
    const rect = classicBoardBase(viewport, panel);
    return stageRect(viewport, { x: rect.x, y: rect.y + rect.height * 132 / 640,
        width: rect.width * 176 / 960, height: rect.height * 268 / 640 }, panel, 'st');
}

export function classicPauseRect(viewport: Viewport, panel = DEFAULT_CLASSIC_PANEL): Rect {
    const { safe } = viewport;
    const x = safe.width / 960;
    const y = safe.height / 640;
    return stageRect(viewport, { x: safe.x + 878 * x, y: safe.y + 11 * y, width: 82 * x, height: 70 * y }, panel, 'pause');
}

function normalize({ canvas }: Viewport, { x, y, width, height }: Rect): ViewBounds {
    return { left: x / canvas.width, top: y / canvas.height,
        right: (x + width) / canvas.width, bottom: (y + height) / canvas.height };
}

export function classicRoleBase(viewport: Viewport, panel: ClassicPanelSettings, x: number, y: number, w: number, h: number): Rect {
    const { safe, canvas } = viewport;
    const board = classicBoardBase(viewport, panel);
    const scaleX = safe.width / 960 * board.width / canvas.width;
    const scaleY = safe.height / 640;
    const scale = Math.min(scaleX, scaleY);
    return { x: board.x + safe.x * board.width / canvas.width + x * scaleX,
        y: safe.y + y * scaleY + board.height - canvas.height, width: w * scale, height: h * scale };
}

// The original Android renderer maps the 250 × 370 actor independently on X and Y.
export function classicGameplayPortrait(viewport: Viewport, panel: ClassicPanelSettings): Rect {
    const { safe } = viewport;
    const sx = safe.width / 960;
    const sy = safe.height / 640;
    return stageRect(viewport, {
        x: safe.x - 20 * sx,
        y: safe.y + 120 * sy,
        width: 250 * sx, height: 370 * sy,
    }, panel, 'role');
}

export function classicFeedbackRects(viewport: Viewport, panel: ClassicPanelSettings, entranceMs: number,
    imageWidth: number, imageHeight: number, digits: number, bestPerfect: boolean): { judgement: Rect; combo: Rect } {
    const { safe } = viewport;
    const sx = safe.width / 960, sy = safe.height / 640;
    const f = Math.fround;
    const elapsed = f(f(entranceMs / 150) * 150);
    const rise = f(f(f(elapsed * 0.5) + 75) / 150);
    // The original scales the best word, then recomputes the unscaled rise for the digits.
    const wordScale = bestPerfect ? f(rise * 1.2) : rise;
    const w = f(imageWidth * wordScale), h = f(imageHeight * wordScale);
    const wordX = Math.trunc(f(480 - w / 2)), wordY = Math.trunc(f(f(320 - h / 2) - 150));
    const comboY = Math.trunc(f(f(f(289.5 - f(180 * rise)) + h) + 30));
    return {
        judgement: stageRect(viewport, { x: safe.x + wordX * sx, y: safe.y + wordY * sy, width: w * sx, height: h * sy },
            panel, 'judgement'),
        combo: stageRect(viewport, { x: safe.x + (480 - digits * 26) * sx, y: safe.y + comboY * sy,
            width: digits * 52 * sx, height: 61 * sy }, panel, 'combo'),
    };
}

export function classicBackdropRect(viewport: Viewport, panel: ClassicPanelSettings, width: number, height: number): Rect {
    const { canvas } = viewport;
    const fit = Math.max(canvas.width / width, canvas.height / height);
    return stageRect(viewport, { x: (canvas.width - width * fit) / 2, y: (canvas.height - height * fit) / 2,
        width: width * fit, height: height * fit }, panel, 'background');
}
