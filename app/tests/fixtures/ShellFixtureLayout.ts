import type { Action, Control, Mode, Point, Rect, ShellState, Viewport } from '../../assets/shell/ShellLayout';

export function screenRect(viewport: Viewport, rect: Rect): Rect {
    const { scale } = viewport;
    return { x: rect.x * scale, y: rect.y * scale, width: rect.width * scale, height: rect.height * scale };
}

export function localPoint(viewport: Viewport, screen: Point): Point {
    return { x: screen.x / viewport.scale, y: screen.y / viewport.scale };
}

export type ShellLayout = Readonly<{
    headline: Rect;
    panel?: Rect;
    controls: readonly Control[];
}>;

const MODES: ReadonlyArray<readonly [Mode, string, string, string]> = [
    ['classic-4', '4 键', '经典', '#83A4FF'],
    ['classic-5', '5 键', '经典', '#9B89FA'],
    ['classic-6', '6 键', '经典', '#D092ED'],
    ['papa', '星动', '圆点与滑轨', '#55D8C7'],
    ['weekly', 'S 周闯关', '挑战', '#F9B577'],
    ['online', '在线曲库', '联网', '#66C1F5'],
];

export function layoutShell(viewport: Viewport, state: ShellState): ShellLayout {
    const { safe, profile } = viewport;
    const gutter = Math.min(48, safe.width * 0.045, safe.height * 0.09);
    const headline = {
        x: safe.x + gutter, y: safe.y + gutter,
        width: safe.width - 2 * gutter, height: Math.min(64, safe.height * 0.16),
    };
    const body = {
        x: headline.x, y: headline.y + headline.height + gutter / 2, width: headline.width,
        height: safe.height - 2.5 * gutter - headline.height,
    };
    const gap = Math.min(18, body.width * 0.025, body.height * 0.055);
    const control = (action: Action, rect: Rect, title: string, accent: string,
        detail?: string, enabled = true): Control => ({ action, rect, title, accent, detail, enabled });

    switch (state.page) {
        case 'startup': {
            const width = Math.min(body.width, 680);
            const height = Math.min(body.height, 366);
            const panel = { x: body.x + (body.width - width) / 2, y: body.y + (body.height - height) / 2, width, height };
            const button = {
                x: panel.x + width * 0.09, y: panel.y + height * 0.72, width: width * 0.49, height: height * 0.17,
            };
            const controls = state.startup === 'preparing' ? [] :
                [state.startup === 'failed' ? control('retry', button, '重试', '#F9B577') :
                    control('library', button, '曲库管理', '#83A4FF')];
            return { headline, panel, controls };
        }
        case 'lobby': {
            const width = body.width * (profile === 'tablet' ? 0.61 : 0.64) - gap;
            const panel = { ...body, width };
            const secondary = { x: body.x + width + gap, width: body.width - width - gap };
            const secondaryHeight = (body.height - 2 * gap) / 3;
            return {
                headline, panel,
                controls: [
                    control('modes', {
                        x: body.x + width * 0.09, y: body.y + body.height * 0.72,
                        width: width * 0.72, height: body.height * 0.16,
                    }, '选择模式', '#83A4FF'),
                    ...([
                        ['roles', '角色', '#D092ED'],
                        ['settings', '设置', '#55D8C7'],
                        ['announcement', '公告', '#F9B577'],
                    ] as const).map(([action, title, accent], index) => control(action, {
                        ...secondary, y: body.y + index * (secondaryHeight + gap), height: secondaryHeight,
                    }, title, accent)),
                ],
            };
        }
        case 'modes': {
            const columns = profile === 'tablet' ? 2 : 3;
            const rows = MODES.length / columns;
            const width = (body.width - (columns - 1) * gap) / columns;
            const height = (body.height - (rows - 1) * gap) / rows;
            const backWidth = Math.min(190, headline.width * 0.2);
            return {
                headline,
                controls: [
                    control('back', { ...headline, width: backWidth }, '返回大厅', '#83A4FF'),
                    ...MODES.map(([action, title, detail, accent], index) => {
                        const column = columns === 2 ? Math.floor(index / rows) : index % columns;
                        const row = columns === 2 ? index % rows : Math.floor(index / columns);
                        return control(action, {
                            x: body.x + column * (width + gap), y: body.y + row * (height + gap), width, height,
                        }, title, accent, state.enabled[action] ? detail : '暂未开放', state.enabled[action]);
                    }),
                ],
            };
        }
    }
}

export function hitControl(viewport: Viewport, controls: readonly Control[], screen: Point): Action | undefined {
    const point = localPoint(viewport, screen);
    return controls.find(({ enabled, rect }) => enabled &&
        point.x >= rect.x && point.x < rect.x + rect.width &&
        point.y >= rect.y && point.y < rect.y + rect.height)?.action;
}
