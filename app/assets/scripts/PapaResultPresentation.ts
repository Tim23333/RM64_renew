/** Display-only projection of the existing PaPa result packet; no scene or native ownership. */
export type PapaResult = {
    outcome: number;
    recordScore: number;
    score: number;
    amazing: number;
    perfect: number;
    great: number;
    miss: number;
    maxCombo: number;
    stars: number;
    hitPercent: number;
    perfectAdded: number;
    missReduced: number;
};

export type PapaRecordState = 'saved' | 'pending' | 'failed' | 'deleted' | 'restart' | 'verification';

export function papaRecordMessage(state: PapaRecordState | undefined): string | undefined {
    switch (state) {
    case 'pending': return '成绩已保留，曲库可写后恢复';
    case 'failed': return '本局成绩写入失败';
    case 'deleted': return '曲库已有删除标记';
    }
}

export function papaResultPresentation(chart: { readonly title: string; readonly difficulty: number }, result: PapaResult) {
    const difficulty = ['EASY', 'NORMAL', 'HARD'][chart.difficulty];
    return {
        difficulty,
        mode: `星动 · ${difficulty}`,
        score: String(result.score),
        stars: Array.from({ length: 5 }, (_, index) => index < result.stars),
        badge: result.miss ? undefined : result.great ? 'Picture82' : 'Picture81',
        labels: { PaPaComboTxt: String(result.maxCombo),
            Label6: String(result.amazing), Label3: String(result.perfect),
            Label4: String(result.great), Label5: String(result.miss) },
        preview: `${chart.title}\n星动 · ${difficulty} · ${result.score} 分`,
        roleEffects: result.perfectAdded || result.missReduced
            ? `Perfect +${result.perfectAdded}    Miss -${result.missReduced}` : undefined,
        hitPercent: `音符击中 ${result.hitPercent}%`,
    };
}
