import { _decorator, BlockInputEvents, Button, Color, Component, Label, Mask, Node, ScrollView, Sprite, UITransform, Vec2 } from 'cc';
import type { Viewport } from '../../shell/ShellLayout';
import { loadPageResources, OriginalPage } from '../OriginalPage';
import type { RectData } from '../OriginalPage';
import type { PkMatch, PkPlayer, PkRoom } from './pk-port';
import type { PkRoute } from './pk-route';
import { ClassicEffectsArt } from './classic-effects';
import type { ClassicMotionLayout } from './classic-effects';

/** The shared navigation's Back action should dispatch to the current PK route. */
export type PkMountNav = (parent: Node, viewport: Viewport) => void;
export type PkStateMedia = {
    self: () => { name?: string; avatarPath?: string } | undefined;
    avatar: (node: Node, path: string) => void;
    role: (node: Node, id: number) => void;
    speed?: () => 1 | 2 | 3 | 4 | undefined;
    onSpeed?: () => void;
};

const ROOM_PITCH = 198;
const HISTORY_PITCH = 117;
const GOLD = new Color(255, 209, 132);
const SOFT = new Color(215, 231, 250);
const DIM = new Color(167, 187, 210);
const ERROR = new Color(255, 182, 148);
const COIN = 'NewCommon_4:26';
const DIAMOND = 'NewCommon_4:78';
const CLASSIC_ROOMS = new Set(['coin_88', 'coin_398', 'diamond_20', 'no_items', 'diamond_20_no_items']);
const DIFFICULTY_NAME: Readonly<Record<string, string>> = {
    ez: '简单', nm: '一般', hd: '困难', mx: '大师', sp: '特殊',
};
const LEVEL_BAND_ENDS = [4, 6, 7, 9, 10, 12, 15, 65535];
const STATE_SPEED: Record<1 | 2 | 3 | 4, [RectData, string]> = {
    1: [[1, 437, 87, 95], 'PvpState:13'],
    2: [[75, 441, 94, 103], 'PvpState:12'],
    3: [[117, 475, 113, 109], 'PvpState:10'],
    4: [[146, 550, 105, 91], 'PvpState:11'],
};

const MATCH_STATUS: Readonly<Record<string, string>> = {
    matched: '已匹配', preparing: '准备中', ready: '已就绪', starting: '即将开始',
    playing: '对局中', settling: '等待结果', completed: '已结束',
    cancelled: '已取消', timeout: '已超时', no_contest: '无有效赛果',
};

function within(width: number, height: number, [x, y, w, h]: RectData): RectData {
    return [480 - width / 2 + x, 320 - height / 2 + y, w, h];
}

function currency(coins?: number, diamonds?: number): [string, number][] {
    const values: [string, number][] = [];
    if (coins !== undefined && (coins !== 0 || !diamonds)) values.push([COIN, coins]);
    if (diamonds !== undefined && (diamonds !== 0 || coins === undefined)) values.push([DIAMOND, diamonds]);
    return values;
}

function slot(match: PkMatch): string {
    const rating = match.rating === undefined ? '' : ` · Lv ${match.rating}`;
    return `${match.keys}K · ${match.difficulty.toUpperCase()}${rating}`;
}

function result(match: PkMatch): string {
    if (match.state === 'cancelled' || match.state === 'timeout') return MATCH_STATUS[match.state];
    if (match.outcome === 'draw') return '平局';
    if (match.outcome === 'no_contest') return '无有效赛果';
    if (match.outcome === 'decisive' && match.winner) {
        const winner = match.players.find(player => player.id === match.winner);
        if (winner) return winner.you ? '胜利' : '失败';
    }
    return MATCH_STATUS[match.state] ?? '状态待确认';
}

function sideOutcome(match: PkMatch, player?: PkPlayer): 'win' | 'loss' | 'draw' | undefined {
    if (match.outcome === 'draw') return 'draw';
    if (match.outcome === 'decisive' && match.winner && player) return match.winner === player.id ? 'win' : 'loss';
}

function numeric(value?: number): string {
    return value === undefined ? '—' : String(value);
}

type PkMotion = ClassicEffectsArt<ClassicMotionLayout>;

@_decorator.ccclass('PkTimeline')
class PkTimeline extends Component {
    readonly clips: ReturnType<PkMotion['clip']>[] = [];
    elapsed = 0;
    private roleEntry?: { node: Node; x: number; y: number };

    enterRole(node: Node): void {
        this.roleEntry = { node, x: node.position.x, y: node.position.y };
        this.paintRole();
    }

    update(dt: number): void {
        this.elapsed += dt * 1_000_000;
        for (const clip of this.clips) clip.paint(this.elapsed);
        this.paintRole();
    }

    private paintRole(): void {
        if (!this.roleEntry) return;
        const { node, x, y } = this.roleEntry;
        const left = Math.max(0, 1 - this.elapsed / 500_000);
        node.setPosition(x + (962 - 753) * left, y);
        if (!left) this.roleEntry = undefined;
    }
}

export class PkView {
    private art?: { selection: OriginalPage; panels: OriginalPage; rooms: OriginalPage; motion: PkMotion;
        levels: OriginalPage; defaults: OriginalPage };
    private loading?: Promise<void>;
    private disposed = false;
    private root?: Node;
    private motion?: PkTimeline;
    private motionKey = '';
    private motionAgeUs = 0;
    private waitingSurface?: { route: PkRoute; key: string };
    private scrollRoute?: PkRoute;
    private scrollEpoch?: number;
    private roomsOffset = 0;
    private historyOffset = 0;
    private historyPage = 0;

    constructor(private readonly parent: Node, private readonly mountNav?: PkMountNav,
        private readonly media?: PkStateMedia) {}

    load(): Promise<void> {
        if (this.disposed) return Promise.reject(new Error('PkView is disposed'));
        if (this.art) return Promise.resolve();
        return this.loading ??= this.loadArt();
    }

    private async loadArt(): Promise<void> {
        try {
            const [selection, panels, rooms, motion, levels, defaults] = await loadPageResources(own => Promise.all([
                own(OriginalPage.open('selection'), page => page.close()),
                own(OriginalPage.open('pk-visual'), page => page.close()),
                own(OriginalPage.open('pk-original'), page => page.close()),
                own(ClassicEffectsArt.load<ClassicMotionLayout>('pk-original-motion'), art => art.dispose()),
                own(OriginalPage.open('song-level-digits'), page => page.close()),
                own(OriginalPage.open('pk-stage46'), page => page.close()),
            ]));
            if (this.disposed) {
                selection.close();
                panels.close();
                rooms.close();
                motion.dispose();
                levels.close();
                defaults.close();
            } else this.art = { selection, panels, rooms, motion, levels, defaults };
        } finally {
            this.loading = undefined;
        }
    }

    present(viewport: Viewport, route: PkRoute): void {
        const { canvas, safe } = viewport;
        const access = route.state.enabled && route.state.auth.phase === 'authenticated' && route.state.authenticatedCaps.pk;
        const waiting = access && route.page === 'waiting';
        // Keep avatar and search motion across polling with unchanged visual facts.
        const queue = route.admission;
        const identity = waiting ? this.media?.self() : undefined;
        const surface = waiting && !route.error && queue
            ? { route, key: JSON.stringify([route.state.auth.epoch, queue.state, queue.launchable, queue.roomId,
                route.admissionRoom?.id, this.media?.speed?.(), queue.self?.roleId, queue.match?.id,
                queue.match?.title, queue.match?.artist, queue.match?.keys,
                queue.match?.difficulty, queue.match?.rating, queue.match?.players,
                route.profile?.name, identity?.name, identity?.avatarPath, canvas.width, canvas.height,
                safe.x, safe.y, safe.width, safe.height]) } : undefined;
        if (surface && this.waitingSurface?.route === route && surface.key === this.waitingSurface.key) return;

        this.hide();
        this.waitingSurface = surface;
        if (route.page === 'closed') {
            this.scrollRoute = undefined;
            return;
        }
        if (!this.art) throw new Error('PkView.load() must complete before present');
        if (this.scrollRoute !== route || this.scrollEpoch !== route.state.auth.epoch) {
            this.scrollRoute = route;
            this.scrollEpoch = route.state.auth.epoch;
            this.roomsOffset = this.historyOffset = 0;
            this.historyPage = route.historyPage;
        }
        if (route.historyPage !== this.historyPage) {
            this.historyPage = route.historyPage;
            this.historyOffset = 0;
        }

        const art = this.art.selection;
        const root = this.root = art.box(this.parent, 'PkRoot',
            within(canvas.width, canvas.height, [0, 0, canvas.width, canvas.height]));
        root.addComponent(BlockInputEvents);
        const cover = Math.max(canvas.width / 960, canvas.height / 640);
        art.sprite(root, 'PkBackground', [480 - 480 * cover, 320 - 320 * cover, 960 * cover, 640 * cover], 'NewCommon_2:2');

        const scale = Math.min(safe.width / 960, safe.height / 640);
        const stage = art.box(root, 'PkStage', [0, 0, 960, 640]);
        stage.setScale(scale, scale);
        stage.setPosition(safe.x + safe.width / 2 - canvas.width / 2, canvas.height / 2 - safe.y - safe.height / 2);
        const extra = Math.max(0, safe.width / scale - 960);
        const match = route.page === 'waiting' ? route.admission?.match : route.match;
        const motionKey = `${route.state.auth.epoch}/${route.page}/${match?.id ?? ''}/${match?.outcome ?? ''}`;
        if (this.motionKey !== motionKey) {
            this.motionKey = motionKey;
            this.motionAgeUs = 0;
        }
        if (!access || route.page === 'rooms') this.rooms(stage, route, extra, !!access);
        else if (route.page === 'waiting' || route.page === 'settling') this.battleState(stage, route, extra);
        else if (route.page === 'history') this.history(stage, route);
        else if (route.page === 'match' && route.match) this.match(stage, route, route.match);

        const usesSharedNav = !access || route.page === 'rooms';
        if (usesSharedNav && this.mountNav) this.mountNav(root, viewport);
        else if (usesSharedNav) {
            const place = (rect: RectData) => within(canvas.width, canvas.height, rect);
            const titleHeight = 96 * scale;
            art.sprite(root, 'PkTopBar', place([0, 0, canvas.width, safe.y + titleHeight]), 'NewCommon_2:3');
            const back = art.sprite(root, 'PkBack', place([safe.x + 12 * scale, safe.y, 79 * scale, 71 * scale]),
                'NewCommon_2:4');
            this.press(back, () => route.back(), pressed => art.setPicture(back, pressed ? 'NewCommon_2:5' : 'NewCommon_2:4'));
        }
    }

    hide(): void {
        this.waitingSurface = undefined;
        if (this.motion) this.motionAgeUs = this.motion.elapsed;
        this.motion = undefined;
        this.root?.removeFromParent();
        this.root?.destroy();
        this.root = undefined;
    }

    dispose(): void {
        this.disposed = true;
        this.hide();
        this.scrollRoute = undefined;
        this.art?.selection.close();
        this.art?.panels.close();
        this.art?.rooms.close();
        this.art?.motion.dispose();
        this.art?.levels.close();
        this.art?.defaults.close();
        this.art = undefined;
    }

    private rooms(stage: Node, route: PkRoute, extra: number, access: boolean): void {
        const scaleX = (960 + extra) / 960;
        const place = ([x, y, w, h]: RectData): RectData => [x * scaleX - extra / 2, y, w * scaleX, h];
        const { rooms: art } = this.art!;
        art.sprite(stage, 'PkRoomPanel', place([35, 101, 600, 514]), 'NewCommon_2:71/window-600x514');
        art.sprite(stage, 'PkRoomsTitleLeft', place([223, 106, 38, 40]), 'PvpMain:11');
        art.sprite(stage, 'PkRoomsTitleCenter', place([260, 106, 154, 40]), 'PvpMain:12');
        art.sprite(stage, 'PkRoomsTitleRight', place([413, 106, 37, 40]), 'PvpMain:13');
        this.label(stage, 'PkRoomsTitle', place([243, 109, 184, 33]), '世界对战', 26);
        if (access) {
            this.originalButton(stage, 'PkHistory', place([473, 109, 152, 50]),
                'PvpMain:0', 'PvpMain:1', () => route.history());
        }

        if (!access) {
            const { enabled, auth, endpointError, error, accountStorageError } = route.state;
            const canSignIn = enabled && (auth.phase === 'guest' || auth.phase === 'expired');
            let status = '当前账号或服务未开放世界对战';
            if (!enabled) status = '请先在联网设置中启用联网';
            else if (auth.phase === 'signing-in') status = '正在登录…';
            else if (auth.phase === 'refreshing') status = '正在恢复联网登录…';
            else if (auth.phase === 'expired') status = '登录已失效，请重新登录';
            else if (auth.phase === 'guest') status = '登录后可查看房间与战绩';
            this.label(stage, 'PkAccessStatus', place([65, 252, 540, 44]), status, 27, SOFT);
            const detail = route.error ?? accountStorageError?.message ?? endpointError ?? error?.message;
            if (detail) this.label(stage, 'PkAccessError', place([65, 307, 540, 45]), detail, 20, ERROR);
            if (canSignIn) this.button(stage, 'PkSignIn', place([235, 370, 200, 60]), '联网登录',
                route.busy ? undefined : () => { void route.signIn(); });
            return;
        }

        const rooms = route.rooms?.filter(room => room.matching || CLASSIC_ROOMS.has(room.mode));
        this.pointsPanel(stage, route.profile?.pkPoints, place);
        art.sprite(stage, 'PkInformation', place([658, 435, 291, 180]), 'PvpMain:5');
        const note = this.label(stage, 'PkInformationBody', place([674, 449, 259, 149]),
            '送积分，得金币，还可以赢钻石！全球玩家排队等待您的挑战！更有尊贵的“大师”称号等你来拿！',
            22, Color.WHITE, true);
        note.enableWrapText = true;
        note.lineHeight = 27;
        const listBounds = place([51, 163, 564, 440]);
        const tileWidth = listBounds[2] / 2;
        if (rooms?.length) {
            this.list(stage, 'PkRoomList', listBounds,
                Math.ceil(rooms.length / 2) * ROOM_PITCH, this.roomsOffset, rows => {
                    rooms.forEach((room, index) => {
                        const y = Math.floor(index / 2) * ROOM_PITCH;
                        const tile = this.art!.selection.box(rows, `PkRoomTile:${room.id}`,
                            [480 + index % 2 * tileWidth, 320 + y, tileWidth, ROOM_PITCH]);
                        const eligible = route.canEnter(room);
                        this.roomTile(tile, tileWidth, room, eligible,
                            eligible && !route.busy ? () => route.enter(room.id) : undefined);
                    });
                }, offset => { this.roomsOffset = offset; });
        } else {
            const status = route.error ? '房间读取失败' : rooms?.length === 0 && !route.busy ? '暂无可用房间' : '正在读取房间…';
            this.label(stage, 'PkRoomListStatus', place([69, 282, 532, 45]), status, 26, SOFT);
        }

        if (route.error || route.busy) this.label(stage, 'PkRoomsStatus', place([669, 376, 268, 23]),
            route.error ?? '正在读取…', 18, route.error ? ERROR : DIM);
        if (route.error) this.button(stage, 'PkRefreshRooms', place([745, 397, 117, 31]),
            '重试', route.busy ? undefined : () => route.showRooms(), 'small');
    }

    private pointsPanel(stage: Node, points: number | undefined, place: (rect: RectData) => RectData): void {
        const art = this.art!.rooms;
        art.sprite(stage, 'PkPointsIllustration', place([645, 89, 292, 301]), 'PvpMain:3');
        art.sprite(stage, 'PkPointsPanel', place([706, 294, 171, 81]), 'PvpMain:8');
        art.sprite(stage, 'PkPointsTitle', place([731, 302, 129, 35]), 'PvpMain:7');
        this.label(stage, 'PkPointsLabel', place([732, 341, 80, 31]), '积分:', 21, SOFT, true);
        this.label(stage, 'PkPointsBalance', place([776, 342, 98, 28]), numeric(points), 22, GOLD);
    }

    private roomTile(parent: Node, width: number, room: PkRoom, eligible: boolean, enter?: () => void): void {
        const scaleX = width / 282;
        const rect = ([x, y, w, h]: RectData) => within(width, ROOM_PITCH, [x * scaleX, y, w * scaleX, h]);
        const art = this.art!.rooms;
        art.sprite(parent, 'PkRoomCard', rect([13, 16, 267, 183]), 'NewCommon_2:67/card-267x183');
        if (CLASSIC_ROOMS.has(room.mode)) art.sprite(parent, 'PkRoomModePlate', rect([13, 18, 264, 33]), 'PvpMain:10');
        else this.label(parent, 'PkRoomLabel', rect([61, 17, 172, 33]), room.label, 22, SOFT);
        this.label(parent, 'PkRoomRewardLabel', rect([30, 66, 107, 26]), '胜利奖励', 20, SOFT);
        this.money(parent, 'PkRoomReward', rect([141, 62, 40, 36]), rect([189, 63, 80, 31]),
            currency(room.winCoins, room.winDiamonds), 24, GOLD);
        this.label(parent, 'PkRoomPointsLabel', rect([41, 100, 111, 31]), '赠送积分', 20, SOFT);
        this.label(parent, 'PkRoomPoints', rect([160, 99, 80, 31]), numeric(room.winPoints), 25, GOLD);

        const name = `PkRoom:${room.id}`;
        this.originalButton(parent, name, rect([41, 136, 210, 53]),
            enter ? 'NewCommon_4:32/entry-210x53' : 'NewCommon_4:48/entry-210x53', 'NewCommon_4:47/entry-210x53', enter);
        art.sprite(parent, `${name}PriceBG`, rect([84, 149, 94, 30]), 'PvpMain:2/fee-94x30');
        art.sprite(parent, `${name}Divider`, rect([186, 144, 2, 38]), 'PvpMain:4');
        this.money(parent, `${name}Fee`, rect([69, 146, 40, 36]), rect([108, 147, 63, 31]),
            currency(room.entryCoins, room.entryDiamonds), 24, SOFT);
        this.label(parent, `${name}Caption`, rect([190, 142, 57, 40]), eligible ? '入场' : '未开放', 23);
        if (eligible && !room.items) art.sprite(parent, 'PkRoomNoItems', rect([0, 0, 71, 70]), 'PvpMain:14');
    }

    private money(parent: Node, name: string, iconRect: RectData, valueRect: RectData, values: [string, number][],
        size: number, color: Color): void {
        if (values.length === 1) {
            const [[frame, value]] = values;
            const [x, y, w, h] = iconRect;
            const width = Math.min(w, h * (frame === DIAMOND ? 40 / 36 : 1));
            this.art!.rooms.sprite(parent, `${name}Icon0`, [x + (w - width) / 2, y, width, h], frame);
            this.label(parent, name, valueRect, String(value), size, color);
        } else {
            const [x, y, w, h] = iconRect;
            const total = valueRect[0] + valueRect[2] - x;
            const text = values.map(([frame, value]) => `${value}${frame === COIN ? '金币' : '钻石'}`).join(' + ');
            this.label(parent, name, [x, y, Math.max(total, w), h], text || '—', size, values.length ? color : DIM);
        }
    }

    private originalButton(parent: Node, name: string, rect: RectData,
        normal: string, down: string, action?: () => void, slice?: RectData): void {
        const art = this.art!.rooms;
        const sprite = art.sprite(parent, name, rect, normal);
        this.originalFrame(sprite, normal, slice);
        this.press(sprite, action, pressed => this.originalFrame(sprite, pressed ? down : normal, slice));
    }

    private originalFrame(sprite: Sprite, key: string, slice?: RectData): void {
        const art = this.art!.rooms;
        if (!slice) {
            art.setPicture(sprite, key);
            return;
        }
        const [left, top, right, bottom] = slice;
        sprite.type = Sprite.Type.SLICED;
        art.setPicture(sprite, key, [left, right]);
        sprite.spriteFrame!.insetTop = top;
        sprite.spriteFrame!.insetBottom = bottom;
    }

    private battleState(stage: Node, route: PkRoute, extra: number): void {
        const art = this.art!.rooms;
        const waiting = route.page === 'waiting';
        const admission = route.admission;
        const match = waiting ? admission?.match : route.match;
        const self = match?.players.find(player => player.you);
        const opponent = match?.players.find(player => !player.you);
        const local = this.media?.self();
        const room = route.admissionRoom ?? route.rooms?.find(candidate => candidate.mode === match?.mode);
        const mode = room?.mode ?? match?.mode;
        const left = ([x, y, w, h]: RectData): RectData => waiting ? [x + 12, y - 63, w, h] : [x, y, w, h];
        const status = route.error ?? (waiting
            ? match ? admission?.launchable ? '匹配成功，即将开始' : '对手已匹配，正在准备对局…'
                : admission?.state === 'queued' ? '努力寻找小伙伴中' :
                admission?.state === 'recovering' ? '正在恢复入场申请…' :
                    admission?.state === 'expired' ? '本次入场已过期' :
                        admission?.state === 'declined' ? '当前钱包不足以入场' : '正在确认入场…'
            : match?.outcome ? result(match) : route.hasSettlement
                ? '成绩已确认，等待对手' : '等待服务器确认本局成绩…');
        this.animate(stage, 'Key', [0, 0], true);
        if (!waiting) {
            this.originalButton(stage, 'PkSettlementRooms', [1, 1, 85, 84],
                'NewCommon_4:81', 'NewCommon_4:82', () => route.back());
            art.sprite(stage, 'PkStateHomeIcon', [14, 12, 53, 54], 'NewCommon_4:80');
        }
        const classic = mode === 'classic' || (mode && CLASSIC_ROOMS.has(mode));
        if (classic)
            art.sprite(stage, 'PkStateMode', [728, 2, 250, 119], room?.roles === false ? 'NewCommon_4:85' : 'NewCommon_4:76');
        else if (mode === 'star' || mode === 'papa')
            art.sprite(stage, 'PkStateMode', [728, 2, 250, 119], 'NewCommon_4:75');
        if (match) this.stateSong(stage, match, waiting);
        art.sprite(stage, 'PkStateSelfPanel', left([43, 198, 411, 171]), 'PvpState:1');
        art.sprite(stage, 'PkStateOpponentPanel', [561, 218, 380, 171], 'PvpState:2');
        this.stateRole(stage, 'Self', left([5, 194, 202, 300]), self?.roleId ?? admission?.self?.roleId);
        const roleClip = art.box(stage, 'PkStateOpponentRoleClip', [0, 0, 960, 640]);
        roleClip.addComponent(Mask).type = Mask.Type.GRAPHICS_RECT;
        const opponentRole = this.stateRole(roleClip, 'Opponent', [753, 224, 202, 300], opponent?.roleId);
        if (opponentRole && waiting) this.motion?.enterRole(opponentRole);
        art.sprite(stage, 'PkStateSelfAvatarBorder', left([264, 221, 101, 103]), 'PvpState:0');
        art.sprite(stage, 'PkStateOpponentAvatarBorder', [642, 240, 101, 103], 'PvpState:0');
        const selfAvatar = left([268, 225, 93, 94]);
        this.art!.defaults.sprite(stage, 'PkStateSelfAvatarDefault', selfAvatar, 'wxicon');
        this.art!.defaults.sprite(stage, 'PkStateOpponentAvatarDefault', [647, 244, 93, 94], 'wxicon');
        if (local?.avatarPath && this.media) {
            this.media.avatar(art.box(stage, 'PkStateSelfAvatar', selfAvatar), local.avatarPath);
        }
        art.sprite(stage, 'PkStateVersus', [425, 233, 192, 81], 'PvpState:4');
        this.statePlayer(stage, 'Self', self, left([193, 330, 237, 26]), [160, 369, 294, 38],
            route.profile?.name || local?.name);
        this.statePlayer(stage, 'Opponent', opponent, [574, 346, 237, 26], [561, 391, 297, 38]);
        if (!waiting && match) {
            const badges = { win: 'PvpState:19', loss: 'PvpState:20', draw: 'PvpState:18' };
            const leftResult = sideOutcome(match, self);
            const rightResult = sideOutcome(match, opponent);
            if (leftResult === 'win') {
                this.animate(stage, 'eff_pvp_win_01_add', [0, 0], true);
                this.animate(stage, 'eff_pvp_win_01', [0, 0], false);
            }
            if (leftResult) art.sprite(stage, 'PkStateSelfOutcome',
                leftResult === 'draw' ? [226, 126, 192, 106] : [178, 125, 290, 106], badges[leftResult]);
            if (rightResult) art.sprite(stage, 'PkStateOpponentOutcome', [609, 188, 158, 58], badges[rightResult]);
        }
        if (waiting && !match && admission?.state === 'queued') this.animate(stage, 'eff_pvp_search', [717, 317], false);
        if (waiting && classic) this.stateSpeed(stage, extra);
        this.label(stage, waiting ? 'PkWaitingStatus' : 'PkSettlementStatus',
            waiting ? [315, 403, 440, 37] : [285, 435, 475, 47],
            status, 24, route.error ? ERROR : GOLD);
        if (!waiting && route.hasSettlement) {
            this.originalButton(stage, 'PkSettlementDetail', [402, 559, 196, 73],
                'NewCommon_4:32', 'NewCommon_4:47', () => route.openSettlement(), [35, 25, 35, 26]);
            this.label(stage, 'PkSettlementDetailCaption', [402, 559, 196, 73], '查看详情', 26);
        } else if (route.error) {
            this.button(stage, waiting ? 'PkWaitingRetry' : 'PkSettlementDetail', [402, 559, 196, 73], '重试',
                route.busy ? undefined : () => waiting ? route.poll() : route.refreshMatch(), 'small');
        }
    }

    private stateSpeed(stage: Node, extra: number): void {
        const speed = this.media?.speed?.();
        if (speed === undefined) return;
        const art = this.art!.rooms;
        const [bounds, frame] = STATE_SPEED[speed];
        const corner = ([x, y, w, h]: RectData): RectData => [Math.max(0, x) - extra / 2, y, w, h];
        art.sprite(stage, 'PkStateSpeedBase', corner([-1, 429, 261, 210]), 'PvpState:9');
        this.originalButton(stage, 'PkStateSpeedAction', corner([-1, 507, 189, 132]), 'NewCommon_4:62', 'NewCommon_4:63',
            this.media?.onSpeed);
        art.sprite(stage, 'PkStateSpeedValue', corner(bounds), frame);
    }

    private stateSong(stage: Node, match: PkMatch, waiting: boolean): void {
        const art = this.art!.rooms;
        art.sprite(stage, 'PkStateSongBar', [90, 0, 678, 128], 'PvpState:3');
        // Android suppresses the jacket before the selected song is bound.
        if (!waiting) art.sprite(stage, 'PkStateSongCover', [142, 30, 148, 60], 'NewCommon_4:65');
        this.label(stage, 'PkWaitingSong', [290, 32, 150, 32], match.title, 25, Color.WHITE, true);
        this.label(stage, 'PkStateSongArtist', [290, 66, 172, 24], match.artist, 18, SOFT, true);
        art.sprite(stage, 'PkStateKeyPanel', [455, 44, 99, 38], 'PvpState:14');
        art.sprite(stage, 'PkStateDifficultyPanel', [559, 44, 99, 38], 'PvpState:14');
        art.sprite(stage, 'PkStateLevelPanel', [663, 44, 101, 36], 'PvpState:15');
        this.label(stage, 'PkWaitingSlot', [470, 47, 68, 31], `${match.keys}Key`, 21);
        this.label(stage, 'PkStateDifficulty', [574, 47, 68, 31],
            DIFFICULTY_NAME[match.difficulty] ?? match.difficulty.toUpperCase(), 22);
        const rating = match.rating;
        if (rating === undefined || !Number.isInteger(rating) || rating < 1 || rating > 65535) return;
        const digits = String(rating);
        const band = LEVEL_BAND_ENDS.findIndex(end => rating <= end);
        const width = Math.min(24, 80 / (1 + (digits.length - 1) * .82));
        const step = width * .82;
        const left = 663 + (101 - width - step * (digits.length - 1)) / 2;
        for (let index = 0; index < digits.length; index++) this.art!.levels.sprite(stage,
            `PkStateLevelDigit:${index}`, [left + index * step, 62 - width * 2 / 3, width, width * 4 / 3],
            `${band}:${digits[index]}`);
    }

    private stateRole(stage: Node, side: 'Self' | 'Opponent', bounds: RectData, id?: number): Node | undefined {
        // The registered portrait atlas contains only the original roster.
        if (!this.media || id === undefined || !Number.isInteger(id) || id < 1001 || id > 1017) return;
        const slot = this.art!.rooms.box(stage, `PkState${side}Role`, bounds);
        this.media.role(slot, id);
        return slot;
    }

    private statePlayer(stage: Node, side: 'Self' | 'Opponent', player: PkPlayer | undefined,
        name: RectData, score: RectData, knownName?: string): void {
        const displayName = player?.name || (player?.bot ? '电脑' : knownName);
        if (displayName) this.label(stage, `PkState${side}Name`, name, displayName, 25);
        if (player?.score !== undefined) this.label(stage, `PkState${side}Score`, score, String(player.score), 31, GOLD);
    }

    private animate(stage: Node, name: string, origin: readonly [number, number], additive: boolean): void {
        if (!this.motion) {
            this.motion = stage.addComponent(PkTimeline);
            this.motion.elapsed = this.motionAgeUs;
        }
        const host = this.art!.selection.box(stage, `PkEffect:${name}`, [0, 0, 0, 0]);
        const clip = this.art!.motion.clip(host, name, origin, { additive });
        clip.paint(this.motion.elapsed);
        this.motion.clips.push(clip);
    }

    private history(stage: Node, route: PkRoute): void {
        const art = this.art!.rooms;
        art.sprite(stage, 'PkHistoryWindow', [116, 91, 645, 549], 'NewCommon_2:71/window-645x555');
        const title = art.sprite(stage, 'PkHistoryTitleBar', [116, 90, 645, 53], 'NewCommon_2:50');
        this.originalFrame(title, 'NewCommon_2:50', [18, 0, 15, 0]);
        this.label(stage, 'PkHistoryTitle', [162, 102, 555, 33], '我的世界对战列表', 26);
        this.originalButton(stage, 'PkHistoryClose', [701, 94, 64, 57], 'NewCommon_2:53', 'NewCommon_2:54', () => route.back());
        const matches = route.matches;
        if (matches?.length) {
            this.list(stage, 'PkHistoryList', [131, 146, 627, 489], matches.length * HISTORY_PITCH,
                this.historyOffset, rows => matches.forEach((match, index) => {
                    this.historyRow(rows, 627, index, match, route.busy ? undefined : () => route.openMatch(match));
                }), offset => { this.historyOffset = offset; });
        } else {
            const status = route.error ? '战绩读取失败' : matches?.length === 0 && !route.busy ? '没有对战列表' : '正在读取战绩…';
            this.label(stage, 'PkHistoryListStatus', [128, 338, 622, 33], status, 25, SOFT);
        }

        if (route.error || route.busy) this.label(stage, 'PkHistoryStatus', [778, 371, 162, 45],
            route.error ?? '正在读取…', 17, route.error ? ERROR : DIM);
        const go = (page: number) => () => route.historyAt(page);
        this.label(stage, 'PkHistoryPage', [782, 398, 152, 33], `第 ${route.historyPage + 1} 页`, 21, SOFT);
        this.button(stage, 'PkHistoryPrevious', [786, 434, 145, 37], '上一页',
            !route.busy && route.historyPage > 0 ? go(route.historyPage - 1) : undefined, 'small');
        this.button(stage, 'PkHistoryNext', [786, 477, 145, 37], '下一页',
            !route.busy && route.hasNext ? go(route.historyPage + 1) : undefined, 'small');
        this.button(stage, 'PkHistoryRefresh', [786, 520, 145, 37], route.error ? '重试' : '刷新',
            route.busy ? undefined : go(route.historyPage), 'small');
        this.button(stage, 'PkRecover', [786, 571, 145, 37], '恢复对局',
            route.busy ? undefined : () => route.readActive(), 'small');
    }

    private historyRow(parent: Node, width: number, index: number, match: PkMatch, open?: () => void): void {
        const row = this.art!.selection.box(parent, `PkHistoryRow:${match.id}`,
            [480, 320 + index * HISTORY_PITCH, width, HISTORY_PITCH]);
        const rect = (box: RectData) => within(width, HISTORY_PITCH, box);
        const art = this.art!.rooms;
        art.sprite(row, 'PkHistoryRowBackground', rect([0, 0, 613, 110]), 'NewCommon_2:67/card-613x110');
        art.sprite(row, 'PkHistoryAvatarBorder', rect([24, 20, 75, 75]), 'NewCommon_2:66');
        const rival = match.players.find(player => !player.you);
        const opponent = rival?.name || (rival?.bot ? '电脑' : '');
        if (opponent) this.label(row, 'PkHistoryOpponent', rect([113, 22, 337, 32]), opponent, 23, Color.WHITE, true);
        this.label(row, 'PkHistorySong', rect([113, 61, 190, 32]), match.title, 20, SOFT, true);
        this.label(row, 'PkHistoryChart', rect([310, 61, 154, 32]), slot(match), 17, SOFT, true);
        const outcome = sideOutcome(match, match.players.find(player => player.you));
        if (outcome) art.sprite(row, 'PkHistoryOutcome', rect([471, 1, 63, 77]),
            { draw: 'PvpList:0', win: 'PvpList:1', loss: 'PvpList:2' }[outcome]);
        else this.label(row, 'PkHistoryOutcomeText', rect([459, 34, 74, 42]), result(match), 16, GOLD);
        this.originalButton(row, `PkMatch:${match.id}`, rect([537, 7, 73, 95]), 'PvpList:4', 'PvpList:3', open);
    }

    private match(stage: Node, route: PkRoute, match: PkMatch): void {
        const art = this.art!.rooms;
        this.animate(stage, 'Key', [-3, 12], true);
        art.sprite(stage, 'PkMatchTop', [0, 0, 960, 101], 'PvpCompare:12');
        this.originalButton(stage, 'PkMatchBack', [12, 0, 79, 71], 'NewCommon_2:4', 'NewCommon_2:5', () => route.back());
        this.label(stage, 'PkMatchTitle', [91, 11, 225, 45], '对战详情', 27, Color.WHITE, true);
        art.sprite(stage, 'PkMatchCover', [461, 27, 148, 60], 'NewCommon_4:65');
        this.label(stage, 'PkMatchSong', [610, 29, 133, 25], match.title, 21, Color.WHITE, true);
        this.label(stage, 'PkMatchArtist', [610, 61, 133, 24], match.artist, 17, SOFT, true);
        art.sprite(stage, 'PkMatchChartPanel', [745, 46, 99, 38], 'PvpCompare:2');
        this.label(stage, 'PkMatchChart', [745, 46, 99, 38], `${match.keys}K ${match.difficulty.toUpperCase()}`, 19);
        art.sprite(stage, 'PkMatchLevelPanel', [845, 45, 101, 36], 'PvpCompare:0');
        this.label(stage, 'PkMatchLevel', [845, 45, 101, 36], numeric(match.rating), 22, GOLD);
        this.comparePlayer(stage, 'Self', match.players.find(player => player.you), match);
        this.comparePlayer(stage, 'Opponent', match.players.find(player => !player.you), match);
        this.animate(stage, 'comparison_01', [0, -6], true);
        this.animate(stage, 'comparison_02', [-7, -6], true);
        this.animate(stage, 'top_light', [-3, 7], true);
        this.label(stage, 'PkMatchOutcome', [44, 574, 426, 55], result(match), 22, GOLD, true);
        if (route.error || route.busy) this.label(stage, 'PkMatchStatus', [85, 557, 594, 37],
            route.error ?? '正在读取详情…', 20, route.error ? ERROR : DIM, true);
        if (route.error) this.button(stage, 'PkMatchRefresh', [732, 584, 161, 40], '重试',
            route.busy ? undefined : () => route.refreshMatch(), 'small');
    }

    private comparePlayer(stage: Node, name: 'Self' | 'Opponent', player: PkPlayer | undefined, match: PkMatch): void {
        const art = this.art!.rooms;
        const self = name === 'Self';
        const prefix = `Pk${name}`;
        art.sprite(stage, `${prefix}Panel`, self ? [34, 109, 445, 463] : [464, 106, 445, 463],
            self ? 'PvpCompare:14' : 'PvpCompare:13');
        if (player?.name || player?.bot) this.label(stage, `${prefix}Name`, self ? [194, 152, 163, 24] : [607, 147, 162, 24],
            player.name || '电脑', 23, Color.WHITE, true);
        if (player?.roleLevel !== undefined && player.roleId) this.label(stage, `${prefix}Role`,
            self ? [194, 182, 163, 20] : [608, 182, 159, 20], `Lv ${player.roleLevel}`, 17, DIM, true);
        const outcome = sideOutcome(match, player);
        if (outcome) art.sprite(stage, `${prefix}Outcome`, self
            ? (outcome === 'draw' ? [296, 137, 192, 106] : [248, 138, 230, 84])
            : (outcome === 'draw' ? [726, 137, 192, 106] : [678, 138, 230, 84]),
        { draw: 'PvpCompare:18', win: 'PvpCompare:16', loss: 'PvpCompare:15' }[outcome]);
        const labelRects: readonly RectData[] = self
            ? [[94, 241, 98, 31], [78, 299, 98, 31], [65, 357, 98, 31], [69, 424, 98, 31]]
            : [[528, 236, 98, 31], [512, 297, 98, 31], [504, 358, 98, 31], [513, 421, 98, 31]];
        const valueRects: readonly RectData[] = self
            ? [[197, 252, 65, 20], [190, 312, 63, 20], [184, 371, 61, 20], [176, 434, 70, 20]]
            : [[635, 249, 62, 20], [618, 307, 70, 20], [611, 367, 69, 20], [620, 430, 67, 20]];
        const values = [player?.perfect, player?.great, player?.miss, player?.maxCombo];
        ['NewCommon_2:25', 'NewCommon_2:26', 'NewCommon_2:27', 'PvpCompare:3'].forEach((frame, index) => {
            art.sprite(stage, `${prefix}StatLabel:${index}`, labelRects[index], frame);
            this.label(stage, `${prefix}StatValue:${index}`, valueRects[index], numeric(values[index]), 21, Color.WHITE, true);
        });
        art.sprite(stage, `${prefix}ScoreLabel`, self ? [191, 511, 98, 31] : [627, 507, 98, 31], 'PvpCompare:4');
        this.label(stage, `${prefix}Score`, self ? [291, 510, 125, 32] : [740, 507, 110, 32], numeric(player?.score), 30, GOLD, true);
    }

    private list(stage: Node, name: string, rect: RectData, height: number, offset: number,
        draw: (content: Node) => void, onScroll: (offset: number) => void): void {
        const art = this.art!.selection;
        const [, , width, visible] = rect;
        const owner = this.root;
        const view = art.box(stage, name, rect);
        view.addComponent(Mask).type = Mask.Type.GRAPHICS_RECT;
        const scroll = view.addComponent(ScrollView);
        scroll.horizontal = false;
        scroll.elastic = false;
        scroll.cancelInnerEvents = true;
        const content = art.box(view, `${name}Content`, [0, 0, width, Math.max(height, visible)]);
        content.getComponent(UITransform)!.setAnchorPoint(0, 1);
        content.setPosition(-width / 2, visible / 2);
        scroll.content = content;
        draw(content);
        scroll.scrollToOffset(new Vec2(0, Math.min(offset, Math.max(0, height - visible))), 0);
        const readOffset = () => {
            if (this.root === owner) onScroll(Math.max(0, scroll.getScrollOffset().y));
        };
        view.on(ScrollView.EventType.SCROLLING, readOffset);
        view.on(ScrollView.EventType.SCROLL_ENDED, readOffset);
    }

    private label(parent: Node, name: string, rect: RectData, text: string, size: number,
        color = Color.WHITE, left = false): Label {
        const label = this.art!.selection.caption(parent, name, rect, text, size);
        label.color = color;
        if (left) label.horizontalAlign = Label.HorizontalAlign.LEFT;
        return label;
    }

    private skin(parent: Node, name: string, rect: RectData, key: string): Sprite {
        const art = this.art!.panels;
        const sprite = art.sprite(parent, name, rect, key);
        // The atlas is 3×; the visible geometry and touch rectangle stay in layout units.
        sprite.node.getComponent(UITransform)!.setContentSize(rect[2] * 3, rect[3] * 3);
        sprite.node.setScale(1 / 3, 1 / 3);
        sprite.type = Sprite.Type.SLICED;
        this.skinFrame(sprite, key);
        return sprite;
    }

    private skinFrame(sprite: Sprite, key: string): void {
        const art = this.art!.panels;
        const [left, top, right, bottom] = art.rect('Slice', key);
        art.setPicture(sprite, key, [left, right]);
        sprite.spriteFrame!.insetTop = top;
        sprite.spriteFrame!.insetBottom = bottom;
    }

    private press(sprite: Sprite, action: (() => void) | undefined, paint: (pressed: boolean) => void): void {
        const button = sprite.node.addComponent(Button);
        button.transition = Button.Transition.NONE;
        button.interactable = !!action;
        if (action) {
            sprite.node.on(Node.EventType.TOUCH_START, () => paint(true));
            const restore = () => paint(false);
            sprite.node.on(Node.EventType.TOUCH_END, restore);
            sprite.node.on(Node.EventType.TOUCH_CANCEL, restore);
            sprite.node.on(Button.EventType.CLICK, action);
        }
    }

    private button(parent: Node, name: string, rect: RectData, caption: string, action?: () => void,
        kind: 'action' | 'small' = 'action', onPress?: (pressed: boolean) => void): void {
        const sprite = this.skin(parent, name, rect, action ? kind : `${kind}-disabled`);
        this.press(sprite, action, pressed => {
            this.skinFrame(sprite, pressed ? `${kind}-pressed` : kind);
            onPress?.(pressed);
        });
        if (caption) this.label(parent, `${name}Caption`, rect, caption,
            Math.min(24, Math.floor(rect[3] * .47)), action ? Color.WHITE : DIM);
    }
}
