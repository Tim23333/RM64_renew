import { nextOnlineTicket } from './online-port';
import type { OnlineReply, OnlineState, OnlineTicket } from './online-port';
import type { PkActive, PkMatch, PkReadPort, PkRoom, PkRoomProfile } from './pk-port';

export type PkPage = 'closed' | 'rooms' | 'history' | 'match' | 'waiting' | 'settling';

/** Owns PK pages under the lobby. Transport tickets are invalidated when the page or account changes. */
export class PkRoute {
    page: PkPage = 'closed';
    state: OnlineState;
    rooms?: readonly PkRoom[];
    profile?: PkRoomProfile;
    matches?: readonly PkMatch[];
    match?: PkMatch;
    historyPage = 0;
    error?: string;
    admission?: PkActive;
    private timer?: ReturnType<typeof setTimeout>;
    private next?: string;
    private readonly cursors: (string | undefined)[] = [undefined];
    private pending?: OnlineTicket;
    private admissionExit?: 'requested' | 'cancelling';
    private enteringRoomId?: number;
    private matchParent: 'rooms' | 'history' = 'history';

    constructor(private readonly port: PkReadPort, private readonly changed: () => void,
            private readonly start?: (match: PkMatch) => void) {
        this.state = port.state();
    }

    get busy(): boolean { return !!this.pending; }
    get hasNext(): boolean { return !!this.next; }
    get admissionRoom(): PkRoom | undefined {
        if (this.page !== 'waiting') return undefined;
        const id = this.admission?.roomId ?? this.enteringRoomId;
        return this.rooms?.find(room => room.id === id);
    }

    applyState(next: OnlineState): void {
        const prior = this.state;
        this.state = next;
        if (next.auth.epoch !== prior.auth.epoch || !next.enabled || next.auth.phase === 'guest' || next.auth.phase === 'expired') {
            this.clearData();
            if (this.page !== 'closed') this.page = 'rooms';
        }
        if (this.page === 'closed') return;
        if (next.auth.phase === 'authenticated' && next.authenticatedCaps.pk && this.page === 'rooms' && !this.rooms && !this.busy) {
            this.showRooms();
        } else this.changed();
    }

    open(): void {
        this.applyState(this.port.state());
        this.showRooms();
    }

    dispose(): void {
        this.clearData();
        this.page = 'closed';
    }

    async signIn(): Promise<void> {
        this.cancel();
        this.error = undefined;
        const ticket = this.pending = nextOnlineTicket(this.state.auth.epoch);
        this.changed();
        try {
            const reply = await this.port.openLogin({ ...ticket, from: 'online' });
            if (this.pending !== ticket) return;
            this.pending = undefined;
            if (reply.state) this.applyState(reply.state);
            else if (reply.error) this.error = reply.error.message;
        } catch {
            if (this.pending !== ticket) return;
            this.pending = undefined;
            this.error = '无法打开联网登录';
        }
        this.changed();
    }

    showRooms(): void {
        this.changePage('rooms');
        if (this.available()) {
            void this.read(ticket => this.port.pkRooms(ticket), data => {
                this.rooms = data.rooms;
                this.profile = data.profile;
            });
        }
    }

    canEnter(room: PkRoom): boolean {
        if (!this.available() || !room.matching) return false;
        if (room.id === 1 || room.id === 2 || room.id === 3) return room.roles && room.items && room.superTime;
        return (room.id === 6 || room.id === 7) && !room.roles && !room.items && !room.superTime;
    }

    enter(roomId: number): void {
        if (this.page !== 'rooms' || this.busy) return;
        const room = this.rooms?.find(room => room.id === roomId);
        if (!room || !this.canEnter(room)) return;
        this.admission = undefined;
        this.enteringRoomId = roomId;
        this.changePage('waiting');
        void this.read(ticket => this.port.pkEnter({ ...ticket, roomId }), reply => this.acceptAdmission(reply));
    }

    poll(): void {
        if (this.page !== 'waiting' || !this.available() || this.busy) return;
        void this.read(ticket => this.port.pkPoll(ticket), reply => this.acceptAdmission(reply));
    }

    cancelAdmission(): void {
        if (this.page !== 'waiting' || !this.available() || this.admissionExit === 'cancelling') return;
        this.stopTimer();
        if (this.busy) {
            this.admissionExit = 'requested';
            return;
        }
        this.admissionExit = 'cancelling';
        void this.read(ticket => this.port.pkCancel(ticket), reply => {
            this.admission = reply;
            if (reply.state === 'released' || reply.state === 'idle') this.showRooms();
            else this.acceptAdmission(reply);
        }).finally(() => {
            if (this.admissionExit === 'cancelling') this.admissionExit = undefined;
        });
    }

    private acceptAdmission(reply: PkActive): void {
        this.admission = reply;
        if (reply.match && reply.launchable) {
            this.timer = setTimeout(() => {
                this.timer = undefined;
                if (this.page !== 'waiting' || this.admission !== reply || !this.available()) return;
                try {
                    this.start?.(reply.match!);
                } catch (error) {
                    this.error = error instanceof Error ? error.message : '无法进入本局对战';
                    this.changed();
                }
            }, 3000);
        } else if (reply.match && reply.state === 'matched') {
            this.error = '本局当前无法进入，请返回房间';
        } else if (reply.state === 'awaiting_debit' || reply.state === 'queued' || reply.state === 'recovering') {
            this.timer = setTimeout(() => {
                this.timer = undefined;
                this.poll();
            }, 1000);
        }
    }

    finished(match: PkMatch): void {
        this.admission = undefined;
        this.match = match;
        this.matchParent = 'rooms';
        this.changePage('settling');
        this.refreshMatch();
    }

    get hasSettlement(): boolean {
        const match = this.match;
        return !!match && (['completed', 'cancelled', 'no_contest', 'timeout'].includes(match.state) ||
            match.players.some(player => player.you && player.submitted));
    }

    openSettlement(): void {
        const match = this.match;
        if (this.page === 'settling' && match && this.hasSettlement) this.openMatch(match, 'rooms');
    }

    history(): void {
        this.changePage('history');
        if (this.matches === undefined) this.historyAt(0);
    }

    historyAt(page: number): void {
        if (!this.available() || page < 0 || page >= this.cursors.length) return;
        void this.read(ticket => this.port.pkHistory({ ...ticket, before: this.cursors[page] }), result => {
            this.historyPage = page;
            this.matches = result.items;
            this.next = result.next;
            this.cursors.length = page + 1;
            if (result.next) this.cursors.push(result.next);
        });
    }

    openMatch(match: PkMatch, parent: 'rooms' | 'history' = 'history'): void {
        this.matchParent = parent;
        this.match = match;
        this.changePage('match');
        this.refreshMatch();
    }

    refreshMatch(): void {
        const match = this.match;
        if (match && this.available()) {
            this.stopTimer();
            void this.read(ticket => this.port.pkMatch({ ...ticket, matchId: match.id }),
                result => {
                    this.match = result.match;
                    if (this.page === 'settling' && !['completed', 'cancelled', 'no_contest', 'timeout'].includes(result.match.state)) {
                        this.timer = setTimeout(() => {
                            this.timer = undefined;
                            this.refreshMatch();
                        }, 2000);
                    }
                });
        }
    }

    readActive(): void {
        if (this.available()) void this.read(ticket => this.port.pkActive(ticket), result => {
            if (result.owned && (result.launchable || result.state === 'awaiting_debit' || result.state === 'queued' || result.state === 'recovering')) {
                this.changePage('waiting');
                this.acceptAdmission(result);
            } else if (result.match) this.openMatch(result.match, 'rooms');
            else if (result.state === 'awaiting_debit' || result.state === 'queued') this.error = '该申请属于另一台设备';
            else this.error = '暂无进行中的对局';
        });
    }

    back(): void {
        if (this.page === 'waiting') {
            this.cancelAdmission();
        } else if (this.page === 'match') {
            if (this.matchParent === 'history') this.history();
            else this.showRooms();
        } else if (this.page === 'history' || this.page === 'settling') this.showRooms();
        else { this.dispose(); this.changed(); }
    }

    private available(): boolean {
        return this.state.enabled && this.state.auth.phase === 'authenticated' && this.state.authenticatedCaps.pk === true;
    }

    private changePage(page: PkPage): void {
        this.stopTimer();
        this.cancel();
        this.admissionExit = undefined;
        if (page !== 'waiting') this.enteringRoomId = undefined;
        this.page = page;
        this.error = undefined;
        this.changed();
    }

    private stopTimer(): void {
        if (this.timer !== undefined) clearTimeout(this.timer);
        this.timer = undefined;
    }

    private cancel(): void {
        const ticket = this.pending;
        this.pending = undefined;
        if (ticket) this.port.cancel(ticket.requestId);
    }

    private clearData(): void {
        this.stopTimer();
        this.cancel();
        this.admissionExit = undefined;
        this.enteringRoomId = undefined;
        this.admission = undefined;
        this.rooms = undefined;
        this.profile = undefined;
        this.matches = undefined;
        this.match = undefined;
        this.next = this.error = undefined;
        this.historyPage = 0;
        this.cursors.length = 1;
    }

    private async read<T>(load: (ticket: OnlineTicket) => Promise<OnlineReply<T>>, accept: (data: T) => void): Promise<void> {
        this.cancel();
        const ticket = this.pending = nextOnlineTicket(this.state.auth.epoch);
        this.error = undefined;
        this.changed();
        try {
            const reply = await load(ticket);
            if (this.pending !== ticket) return;
            this.pending = undefined;
            if (reply.requestId !== ticket.requestId || reply.epoch !== ticket.epoch || reply.epoch !== this.state.auth.epoch) {
                this.error = '对战回执已失效';
            } else if ('error' in reply) this.error = reply.error.message;
            else accept(reply);
        } catch {
            if (this.pending !== ticket) return;
            this.error = '对战数据读取失败';
        } finally {
            if (this.pending === ticket) this.pending = undefined;
        }
        if (this.page === 'waiting' && this.admissionExit === 'requested') {
            this.cancelAdmission();
            return;
        }
        this.changed();
    }
}
