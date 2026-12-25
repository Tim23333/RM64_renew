import type { Viewport } from '../../shell/ShellLayout';
import type { RectData } from '../OriginalPage';

export type OnlineCanvas = {
    readonly width: number; readonly height: number; readonly safe: RectData;
    readonly title: RectData; readonly body: RectData; readonly signinPanel: RectData;
    readonly rankSummary: RectData; readonly rankStatus: RectData; readonly rankList: RectData;
    readonly variantPanel: RectData; readonly variantTitle: RectData; readonly variantList: RectData;
    readonly footer: RectData; readonly rowHeight: number; readonly variantRowHeight: number;
};

export type OnlineCatalogCanvas = OnlineCanvas & {
    readonly account: RectData; readonly search: RectData; readonly searchExpanded: RectData;
    readonly searchAction: RectData; readonly searchClose: RectData; readonly searchToggle: RectData;
    readonly filters: readonly [RectData, RectData, RectData]; readonly refresh: RectData;
    readonly rail: RectData; readonly speedWheel: RectData; readonly speedButton: RectData;
    readonly keys: readonly RectData[]; readonly difficulties: readonly RectData[];
    readonly catalogList: RectData; readonly catalogStatus: RectData;
    readonly toolbarRule: RectData; readonly footerShelf: RectData; readonly rowGap: number;
};

function reference(width: 2608 | 3008, height: 1200 | 1880, [sx, sy, sw, sh]: RectData): OnlineCanvas {
    const phone = height === 1200;
    const bx = sx + (phone ? 24 : 28);
    const bw = width - 2 * bx;
    const top = phone ? 235 : 350;
    const bottom = sy + sh;
    const titleHeight = phone ? 72 : 99;
    const controlHeight = phone ? 66 : 90;
    const px = bx + (phone ? 22 : 28);
    const contentW = bw - 2 * (px - bx);
    const footerY = bottom - controlHeight - (phone ? 9 : 15);
    const listBottom = footerY - (phone ? 13 : 21);
    const choiceW = Math.round(contentW * .65);
    const choiceX = (width - choiceW) / 2;
    const choiceY = top + titleHeight + (phone ? 22 : 34);
    const choiceHead = phone ? 109 : 143;
    const rankB = top + titleHeight + (phone ? 15 : 25);
    const rankStatus = rankB + (phone ? 101 : 148);
    const navY = sy + (phone ? 9 : 12);
    const titleW = phone ? 414 : 552;
    const signW = Math.round(contentW * .55), signH = phone ? 420 : 567;
    return {
        width, height, safe: [sx, sy, sw, sh],
        title: [sx + (phone ? 166 : 266), navY + 3, titleW, phone ? 73 : 94],
        body: [bx, top, bw, bottom - top],
        rankSummary: [px, rankB, contentW, rankStatus - rankB],
        rankStatus: [px, rankStatus, contentW, phone ? 60 : 74],
        rankList: [px, rankStatus + (phone ? 62 : 79), contentW, listBottom - rankStatus - (phone ? 62 : 79)],
        variantPanel: [choiceX, choiceY, choiceW, bottom - choiceY - 12],
        variantTitle: [choiceX + 32, choiceY + 18, choiceW - 64, choiceHead - 28],
        variantList: [choiceX + 32, choiceY + choiceHead, choiceW - 64, listBottom - (choiceY + choiceHead)],
        signinPanel: [(width - signW) / 2, (sy + bottom - signH) / 2, signW, signH],
        footer: [px, footerY, contentW, controlHeight],
        rowHeight: phone ? 145 : 208, variantRowHeight: phone ? 88 : 122,
    };
}

export const ONLINE_CANVAS = {
    phone: reference(2608, 1200, [144, 50, 2320, 1090]),
    tablet: reference(3008, 1880, [132, 82, 2744, 1694]),
};

export function projectOnline(viewport: Viewport) {
    const { canvas, safe } = viewport;
    const design = ONLINE_CANVAS[viewport.profile];
    const [, top, safeWidth, safeHeight] = design.safe;
    const left = Math.max(safe.x, canvas.width - safe.x - safe.width);
    const scale = Math.min(canvas.width / design.width, canvas.height / design.height,
        (canvas.width - 2 * left) / safeWidth, safe.height / safeHeight);
    const centeredY = (canvas.height - design.height * scale) / 2;
    const y = Math.max(safe.y - top * scale, Math.min(centeredY, safe.y + safe.height - (top + safeHeight) * scale));
    return { design, scale, x: (canvas.width - design.width * scale) / 2, y };
}


// The catalog follows the actual canvas edges. Other online pages keep their own layout.
export function projectOnlineCatalog(viewport: Viewport) {
    const { canvas, safe, profile } = viewport;
    const baseline = ONLINE_CANVAS[profile];
    const phone = profile === 'phone';
    const height = baseline.height;
    const scale = canvas.height / height;
    const width = canvas.width / scale;
    const edge = width * .0135;
    const left = Math.max(safe.x / scale, edge);
    const right = Math.min((safe.x + safe.width) / scale, width - edge);
    const top = safe.y / scale;
    const bottom = (safe.y + safe.height) / scale;
    const bar = height * (phone ? .104 : .088);
    const tool = height * (phone ? .086 : .072);
    const foot = height * (phone ? .078 : .07);
    const bodyTop = top + bar;
    const sidebar = Math.min(width * (phone ? .20 : .23), height * (phone ? .42 : .39), (right - left) * .28);
    const listX = left + sidebar + width * .0115;
    const listW = right - listX;
    const footerY = bottom - foot;
    const rowGap = height * (phone ? .0105 : .0072);
    const listY = bodyTop + tool + rowGap;
    const listH = footerY - listY;
    const gap = width * .0043;
    const control = tool * .62;
    const controlY = bodyTop + (tool - control) / 2;
    const keyW = tool * .93;
    const keys = [0, 1, 2].map(i => [listX + i * (keyW + gap), controlY, keyW, control] as RectData);
    const filterW = tool * 1.01;
    const filtersRight = right - gap;
    const filters = [0, 1, 2].map(i =>
        [filtersRight - (3 - i) * filterW - (2 - i) * gap, controlY, filterW, control] as RectData
    ) as [RectData, RectData, RectData];
    const searchX = listX + 3 * (keyW + gap) + gap;
    const searchRight = filters[0][0] - gap;
    const searchWidth = searchRight - searchX;
    const iconW = tool * .72;
    const closeW = control * .76;
    const diffH = Math.min(height * (phone ? .11 : .104), (bottom - bodyTop - height * .24) / 5);
    const wheelW = Math.min(sidebar * .82, height * .27);
    const wheelH = wheelW * 212 / 261;
    const wheelY = bottom - height * .007 - wheelH;
    const refreshW = filterW;
    const signW = Math.min((right - left) * .62, baseline.signinPanel[2]);
    const signH = baseline.signinPanel[3];
    const design: OnlineCatalogCanvas = {
        ...baseline, width, height,
        title: [left + bar * .99, top, width * .30, bar],
        account: [right - width * .103, top + bar * .23, width * .103, bar * .54],
        body: [left, bodyTop, right - left, bottom - bodyTop],
        signinPanel: [(left + right - signW) / 2, (bodyTop + bottom - signH) / 2, signW, signH],
        rail: [left + sidebar - width * .004, bodyTop + rowGap, width * .008, bottom - bodyTop - 2 * rowGap],
        speedWheel: [left, wheelY, wheelW, wheelH],
        speedButton: [left + wheelW / 261, wheelY + 78 * wheelW / 261, 189 * wheelW / 261, 132 * wheelW / 261],
        difficulties: [0, 1, 2, 3, 4].map(i =>
            [left, bodyTop + height * .0085 + i * diffH, sidebar * .86, diffH] as RectData),
        keys, filters,
        search: [searchX, controlY, searchWidth - iconW, control],
        searchExpanded: [searchX, controlY, searchWidth - iconW - closeW - gap, control],
        searchToggle: [searchRight - iconW, controlY, iconW, control],
        searchAction: [searchRight - iconW - closeW, controlY, iconW, control],
        searchClose: [searchRight - closeW + gap / 2, controlY, closeW - gap / 2, control],
        toolbarRule: [listX, bodyTop + tool - 1, listW, 1],
        catalogList: [listX, listY, listW, listH],
        catalogStatus: [listX, footerY, listW * .30, foot],
        footerShelf: [listX, footerY, listW, foot],
        refresh: [right - refreshW, footerY + (foot - control) / 2, refreshW, control],
        rowHeight: listH / (phone ? 6 : 8),
        rowGap,
    };
    return { design, scale, x: 0, y: 0, navigation: { height: bar * scale, left: left * scale } };
}
