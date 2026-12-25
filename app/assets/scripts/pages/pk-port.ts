import type { OnlinePort, OnlineReply, OnlineTicket } from './online-port';

export type PkRoom = Readonly<{
    id: number;
    mode: string;
    label: string;
    matching: boolean;
    roles: boolean;
    items: boolean;
    superTime: boolean;
    ratingMin?: number;
    ratingMax?: number;
    entryCoins?: number;
    entryDiamonds?: number;
    winCoins?: number;
    winDiamonds?: number;
    winPoints?: number;
    reason?: string;
}>;

export type PkPlayer = Readonly<{
    id: string;
    you: boolean;
    bot: boolean;
    name?: string;
    roleId?: number;
    roleLevel?: number;
    score?: number;
    perfect?: number;
    great?: number;
    miss?: number;
    maxCombo?: number;
    submitted?: boolean;
}>;

export type PkMatch = Readonly<{
    id: string;
    state: string;
    mode: string;
    title: string;
    artist: string;
    difficulty: string;
    keys: number;
    rating?: number;
    entry?: Readonly<{
        songId: string;
        songVersionId: string;
        chartId: string;
        chartRevision: string;
        scoringProfile: string;
        judgementMode: string;
    }>;
    outcome?: string;
    winner?: string;
    players: readonly PkPlayer[];
}>;

export type PkHistory = Readonly<{ items: readonly PkMatch[]; next?: string }>;
export type PkActive = Readonly<{ state: string; match?: PkMatch; launchable?: boolean; owned?: boolean; roomId?: number;
    self?: Readonly<{ roleId: number; roleLevel: number }> }>;
export type PkRoomProfile = Readonly<{ name: string; energy?: number; coin?: number; diamond?: number; pkPoints?: number }>;

export interface PkReadPort extends Pick<OnlinePort, 'state' | 'openLogin' | 'cancel'> {
    pkRooms(request: OnlineTicket): Promise<OnlineReply<{ rooms: readonly PkRoom[]; profile?: PkRoomProfile }>>;
    pkHistory(request: OnlineTicket & { before?: string }): Promise<OnlineReply<PkHistory>>;
    pkMatch(request: OnlineTicket & { matchId: string }): Promise<OnlineReply<{ match: PkMatch }>>;
    pkActive(request: OnlineTicket): Promise<OnlineReply<PkActive>>;
    pkEnter(request: OnlineTicket & { roomId: number }): Promise<OnlineReply<PkActive>>;
    pkPoll(request: OnlineTicket): Promise<OnlineReply<PkActive>>;
    pkCancel(request: OnlineTicket): Promise<OnlineReply<PkActive>>;
}
