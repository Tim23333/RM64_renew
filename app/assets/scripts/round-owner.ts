/** Shell ownership only; core rules and platform input ownership remain native. */
export interface OwnedRound {
    readonly packet?: { readonly roundId: number; readonly state: string; readonly core: { readonly generation: number } | null };
    dispose(): void;
}
export interface OwnedPapa { shutdown(): void; }
export type CurrentOwner<R, P, E> =
    | { readonly kind: 'classic'; readonly route: R }
    | { readonly kind: 'online'; readonly route: R; readonly entry: E;
        rank?: { readonly roundId: number; readonly generation: number } }
    | { readonly kind: 'pk'; readonly route: R; readonly entry: E; }
    | { readonly kind: 'papa'; readonly page: P };

export class RoundOwner<R extends OwnedRound, P extends OwnedPapa, E extends { readonly epoch: number }> {
    current?: CurrentOwner<R, P, E>;
    private releasing = false;

    get route(): R | undefined { return this.current?.kind === 'papa' ? undefined : this.current?.route; }
    get papa(): P | undefined { return this.current?.kind === 'papa' ? this.current.page : undefined; }
    get online() { return this.current?.kind === 'online' ? this.current : undefined; }

    get pk() { return this.current?.kind === 'pk' ? this.current : undefined; }

    classic(route: R): void { this.claim({ kind: 'classic', route }); }
    onlineClassic(route: R, entry: E): void { this.claim({ kind: 'online', route, entry }); }
    pkClassic(route: R, entry: E): void { this.claim({ kind: 'pk', route, entry }); }
    openPapa(page: P): void { this.claim({ kind: 'papa', page }); }

    private claim(owner: CurrentOwner<R, P, E>): void {
        if (this.current || this.releasing) throw new Error(`Round already owned by ${this.current?.kind ?? 'release'}`);
        this.current = owner;
    }

    pinRank(epoch: number): boolean {
        const owner = this.online, packet = owner?.route.packet;
        if (!owner || owner.entry.epoch !== epoch || (packet?.state !== 'result' || !packet.core)) return false;
        owner.rank = { roundId: packet.roundId, generation: packet.core.generation };
        return true;
    }

    rankMatches(epoch: number): boolean {
        const owner = this.online, packet = owner?.route.packet, rank = owner?.rank;
        return !!owner && owner.entry.epoch === epoch && !!rank && packet?.state === 'result' &&
            packet.roundId === rank.roundId && packet.core?.generation === rank.generation;
    }

    release(): void {
        if (this.releasing) return;
        const owner = this.current;
        this.releasing = true;
        try {
            if (owner?.kind === 'papa') owner.page.shutdown();
            else owner?.route.dispose();
            this.current = undefined;
        } finally {
            this.releasing = false;
        }
    }
}
