export type Rect = Readonly<{ x: number; y: number; width: number; height: number }>;
export type Point = Readonly<{ x: number; y: number }>;
export type Insets = Readonly<{ left: number; top: number; right: number; bottom: number }>;
export type Profile = 'tablet' | 'phone';

export const NO_INSETS: Insets = { left: 0, top: 0, right: 0, bottom: 0 };
export const LANDSCAPE = {
    tablet: { width: 3008, height: 1880 },
    phone: { width: 2608, height: 1200 },
} as const;

export type Viewport = Readonly<{
    profile: Profile;
    scale: number;
    canvas: Rect;
    safe: Rect;
}>;

export function createViewport(width: number, height: number, insets: Insets): Viewport {
    if ([width, height, insets.left, insets.top, insets.right, insets.bottom].some(value =>
        !Number.isFinite(value) || value < 0) ||
        width <= insets.left + insets.right || height <= insets.top + insets.bottom) {
        throw new RangeError('Invalid window or safe-area dimensions');
    }
    const breakpoint = (LANDSCAPE.tablet.width / LANDSCAPE.tablet.height +
        LANDSCAPE.phone.width / LANDSCAPE.phone.height) / 2;
    const scale = height / 800;
    return {
        profile: width / height < breakpoint ? 'tablet' : 'phone',
        scale,
        canvas: { x: 0, y: 0, width: width / scale, height: height / scale },
        safe: {
            x: insets.left / scale,
            y: insets.top / scale,
            width: (width - insets.left - insets.right) / scale,
            height: (height - insets.top - insets.bottom) / scale,
        },
    };
}

/** Cocos reports a bottom-origin rectangle in current design coordinates. */
export function withSafeArea(viewport: Viewport, reported: Rect): Viewport {
    const { canvas } = viewport;
    const left = Math.max(0, reported.x);
    const right = Math.min(canvas.width, reported.x + reported.width);
    const bottom = Math.max(0, reported.y);
    const top = Math.min(canvas.height, reported.y + reported.height);
    // An inset report can be empty while Android is relaying out the surface.
    if (!(right > left && top > bottom) || ![left, right, bottom, top].every(Number.isFinite)) return viewport;
    return { ...viewport, safe: { x: left, y: canvas.height - top, width: right - left, height: top - bottom } };
}

/** Fits an authored group without changing its proportions, leaving spare width available. */
export function fitSafeFrame({ safe }: Viewport, width: number, height: number) {
    const scale = Math.min(safe.width / width, safe.height / height);
    return { scale, x: safe.x, y: safe.y + (safe.height - height * scale) / 2, width: safe.width / scale };
}

export type Mode = 'classic-4' | 'classic-5' | 'classic-6' | 'papa' | 'weekly' | 'online';
export type Action = Mode | 'retry' | 'library' | 'announcement' | 'roles' | 'settings' | 'modes' | 'back';
export type ShellState =
    | { page: 'startup'; startup: 'preparing' | 'empty'; detail?: string }
    | { page: 'startup'; startup: 'failed'; detail: string }
    | { page: 'lobby'; profile?: { name: string; level: number } }
    | { page: 'modes'; enabled: Readonly<Record<Mode, boolean>> };

export type Control = Readonly<{
    action: Action;
    rect: Rect;
    title: string;
    detail?: string;
    accent: string;
    enabled: boolean;
}>;
