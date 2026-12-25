import type { Rect, Viewport } from '../../shell/ShellLayout';
import { CONFIGURATION_PAGES } from './configuration-route';

/** Layout and hit rectangles use the same top-left canvas coordinates. Art can be replaced independently. */
export function configurationLayout({ safe, canvas, profile }: Viewport): {
    rail: Rect; pane: Rect; body: Rect; title: Rect; heading: Rect; scale: number;
} {
    const scale = Math.min(safe.width / 960, safe.height / 640);
    const gap = safe.width * .014;
    const top = safe.y + 96 * scale + gap;
    const rail = { x: safe.x + gap, y: top, width: safe.width * .185,
        height: safe.y + safe.height - gap - top };
    const pane = { x: rail.x + rail.width + gap, y: top,
        width: safe.x + safe.width - gap - (rail.x + rail.width + gap), height: rail.height };
    const head = profile === 'phone' ? 57 : 66;
    const body = { x: pane.x + gap, y: pane.y + head, width: pane.width - 2 * gap, height: pane.height - head - gap };
    return { rail, pane, body, scale,
        title: { x: safe.x + 100 * scale, y: safe.y, width: safe.width * .5, height: 89 * scale },
        heading: { x: pane.x + gap, y: pane.y + 7, width: pane.width - 2 * gap, height: head - 14 } };
}

export function configurationNavigation(viewport: Viewport): {
    groups: readonly { title: string; rect: Rect }[];
    tabs: readonly { id: typeof CONFIGURATION_PAGES[number][0]; title: string; rect: Rect }[];
} {
    const { rail } = configurationLayout(viewport);
    const pitch = Math.min(52, (rail.height - 18) / 10.5);
    const groups: { title: string; rect: Rect }[] = [], tabs = [];
    let y = rail.y + 8, group = '';
    for (const [id, title, category] of CONFIGURATION_PAGES) {
        if (category !== group) {
            groups.push({ title: category, rect: { x: rail.x + 10, y, width: rail.width - 20, height: pitch * .5 } });
            y += pitch * .5; group = category;
        }
        tabs.push({ id, title, rect: { x: rail.x + 8, y, width: rail.width - 16, height: pitch - 4 } });
        y += pitch;
    }
    return { groups, tabs };
}

export function configurationCard(body: Rect, index: number): Rect {
    const width = (body.width - 14) / 2;
    return { x: index % 2 * (width + 14), y: Math.floor(index / 2) * 172, width, height: 158 };
}

export function configurationButton(card: Rect, index: number, count: number): Rect {
    const width = (card.width - 28 - (count - 1) * 8) / count;
    return { x: 14 + index * (width + 8), y: 109, width, height: 38 };
}
