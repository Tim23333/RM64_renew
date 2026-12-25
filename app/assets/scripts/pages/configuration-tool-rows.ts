import { EditBox } from 'cc';
import { ConfigurationTools, verificationSummary } from './configuration-tools';
import type { ConfigurationRoute } from './configuration-route';

export type ConfigurationField = {
    value: string; mode: EditBox['inputMode']; length: number; update: (value: string) => void; enabled?: boolean;
};
export type ConfigurationRow = { id: string; title: string; text: string; field?: ConfigurationField; image?: string;
    wide?: boolean; height?: number;
    buttons?: readonly { text: string; run: () => void; enabled?: boolean }[] };

const field = (value: string, update: (text: string) => void, length = 120, number = false): ConfigurationField => ({
    value, update, length, mode: number ? EditBox.InputMode.NUMERIC : EditBox.InputMode.SINGLE_LINE,
});

function paginator(total: number, offset: number, size: number, move: (offset: number) => void): ConfigurationRow {
    return { id: 'page', title: '第 ' + (Math.floor(offset / size) + 1) + ' / ' + Math.max(1, Math.ceil(total / size)) + ' 页',
        text: '共 ' + total + ' 项', buttons: [
            { text: '上一页', enabled: offset > 0, run: () => move(offset - size) },
            { text: '下一页', enabled: offset + size < total, run: () => move(offset + size) },
        ] };
}

function songs(t: ConfigurationTools): ConfigurationRow[] {
    if (t.songId) {
        const song = t.song, draft = t.songDraft;
        const back: ConfigurationRow = { id: 'song-back', title: song?.title ?? '曲目详情', text: song?.trashed ? '回收区' : '曲库',
            buttons: [{ text: '返回列表', run: () => t.leaveDetail() }, { text: '校验媒体', run: () => t.verifySong(), enabled: !!song }] };
        if (!song || !draft) return [back];
        const identity = { songId: song.songId };
        const ask = (action: 'trash' | 'purge', title: string, text: string): void =>
            t.ask(title, text, () => { void t.write('song.' + action, identity, true, title + '完成'); });
        const rows: ConfigurationRow[] = [back,
            { id: 'song-state', title: '歌曲状态', text: song.trashed ? '已移入回收区' : '可在本地选曲',
                buttons: song.trashed ? [
                    { text: '恢复到曲库', run: () => { void t.write('song.restore', identity, true, '已恢复到曲库'); } },
                    { text: '彻底删除', run: () => ask('purge', '彻底删除', '永久移除这首歌曲及谱面登记，并保留删除记录。此操作无法撤销。') },
                ] : [{ text: '移入回收区', run: () => ask('trash', '移入回收区', '歌曲将从本地选曲隐藏，可在回收区恢复。保留谱面媒体和成绩。') }] },
            { id: 'song-title', title: '显示名称', text: '', field: field(draft.title, text => { draft.title = text; }, 160) },
            { id: 'song-artist', title: '歌曲作者', text: '', field: field(draft.artist, text => { draft.artist = text; }, 160) },
            { id: 'song-delay', title: '开局静音前奏', text: '毫秒', field: field(draft.delay, text => { draft.delay = text; }, 5, true),
                buttons: [{ text: '保存曲目信息', enabled: !song.trashed, run: () => { void t.write('song.edit',
                    { ...identity, title: draft.title, artist: draft.artist, delayMs: Number(draft.delay) }, true); } }] },
            { id: 'song-artwork', title: '题图与背景', text: '系统选图后裁切，保存到当前曲目',
                buttons: [{ text: '更换题图', enabled: !song.trashed, run: () => { void t.write('song.artwork', { ...identity, kind: 'title' }); } },
                    { text: '更换背景', enabled: !song.trashed, run: () => { void t.write('song.artwork', { ...identity, kind: 'background' }); } }] },
        ];
        for (const chart of song.charts) {
            const ids = { ...identity, chartId: chart.chartId };
            rows.push({ id: 'chart-' + chart.chartId, title: chart.slot.toUpperCase() + ' · ' + chart.format.toUpperCase(),
                text: chart.sourceName,
                field: field(t.ratings.get(chart.chartId) ?? String(chart.rating), text => t.ratings.set(chart.chartId, text), 5, true),
                buttons: [{ text: chart.selected ? '当前默认谱' : '设为默认谱', enabled: !song.trashed && !chart.selected, run: () => {
                    void t.write('song.default', ids, true, '已设为默认谱');
                } }, { text: '保存等级', enabled: !song.trashed, run: () => {
                    void t.write('song.rating', { ...ids, rating: Number(t.ratings.get(chart.chartId) ?? chart.rating) }, true);
                } }],
            });
        }
        if (t.songVerification?.length) rows.push({ id: 'verification', title: '媒体校验结果',
            text: t.songVerification.slice(0, 20).join('\n'), wide: true, height: 480 });
        rows.push(paginator(song.chartTotal, song.offset, 30, offset => t.openSong(song.songId, offset)));
        return rows;
    }
    const rows: ConfigurationRow[] = [
        { id: 'song-scope', title: t.trash ? '回收区' : '歌曲库', text: t.songs ? t.songs.total + ' 首' : '',
            buttons: [{ text: '歌曲库', enabled: t.trash, run: () => t.showSongs(false) },
                { text: '回收区', enabled: !t.trash, run: () => t.showSongs(true) }] },
        { id: 'song-query', title: '搜索曲目', text: '', field: field(t.songQuery, text => { t.songQuery = text; }),
            buttons: [{ text: '搜索', run: () => t.showSongs() }, { text: '刷新', run: () => { void t.refresh(); } }] },
    ];
    if (!t.songs) return rows;
    for (const song of t.songs.entries) {
        rows.push({ id: 'song-' + song.songId, title: song.title,
            text: (song.artist ? song.artist + ' · ' : '') + song.chartCount + ' 张谱面',
            buttons: [{ text: '查看详情', run: () => t.openSong(song.songId) }] });
    }
    if (!t.songs.total) rows.push({ id: 'song-empty', title: t.songFilter ? '没有匹配的歌曲' : t.trash ? '回收区为空' : '尚无曲目', text: '' });
    rows.push(paginator(t.songs.total, t.songs.offset, 20, offset => t.showSongs(t.trash, offset)));
    return rows;
}

function classes(t: ConfigurationTools): ConfigurationRow[] {
    const group = t.classes?.find(entry => entry.playlistId === t.classId);
    if (t.classId) {
        const playlistId = t.classId;
        const editable = !!group && group.playlistId !== 'all';
        const rows: ConfigurationRow[] = [
            { id: 'class-back', title: group?.name ?? '分类成员', text: group ? group.count + ' 首' : '',
                buttons: [{ text: '返回分类', run: () => t.leaveDetail() }] },
            { id: 'member-query', title: '搜索歌曲', text: '', field: field(t.memberQuery, text => { t.memberQuery = text; }),
                buttons: [{ text: '搜索', run: () => {
                    t.memberFilter = t.memberQuery.trim(); t.memberOffset = 0; void t.refresh();
                } }] },
        ];
        if (group && !group.system) rows.push(
            { id: 'class-rename', title: '分类名称', text: '', field: field(t.className ?? group.name, text => { t.className = text; }, 36),
                buttons: [{ text: '改名', run: () => { void t.write('class.rename', { playlistId, name: t.className ?? group.name }, true); } },
                    { text: '删除分类', run: () => t.ask('删除分类', '移除分类及其成员关系。歌曲和成绩仍保留在本机。', () => {
                        void t.write('class.delete', { playlistId }, true, '分类已删除');
                    }) }] });
        if (editable) rows.push(
            { id: 'class-members-save', title: '批量成员', text: t.memberEdits.size + ' 项待保存',
                buttons: [{ text: '取消修改', enabled: !!t.memberEdits.size, run: () => t.memberEdits.clear() },
                    { text: '保存成员', enabled: !!t.memberEdits.size, run: () => {
                        const add: string[] = [], remove: string[] = [];
                        for (const [song, member] of t.memberEdits) (member ? add : remove).push(song);
                        void t.write('class.saveMembers', { playlistId, add, remove }, true);
                    } }] },
        );
        if (!t.members) return rows;
        for (const song of t.members.entries) {
            const member = t.memberEdits.get(song.songId) ?? song.member;
            rows.push({ id: 'member-' + song.songId, title: song.title, text: editable ? '' : '已归入分类',
                buttons: editable ? [{ text: member ? '移出分类' : '加入分类', run: () => {
                    if (t.memberEdits.has(song.songId)) t.memberEdits.delete(song.songId);
                    else t.memberEdits.set(song.songId, !song.member);
                } }] : undefined });
        }
        if (!t.members.total) rows.push({ id: 'member-empty', title: '没有匹配的歌曲', text: '' });
        rows.push(paginator(t.members.total, t.members.offset, 20, offset => {
            t.memberOffset = offset; void t.refresh();
        }));
        return rows;
    }
    const rows: ConfigurationRow[] = [{ id: 'class-create', title: '新建分类', text: '',
        field: field(t.className ?? '', text => { t.className = text; }, 36),
        buttons: [{ text: '创建', run: () => { void t.write('class.create', { name: t.className ?? '' }, true); } }] }];
    const custom = (t.classes ?? []).filter(group => !group.system && group.inGame);
    for (const group of t.classes ?? []) {
        const n = custom.indexOf(group), ids = { playlistId: group.playlistId };
        rows.push({ id: 'class-' + group.playlistId, title: group.name,
            text: (group.system ? '系统分类 · ' : group.inGame ? '已显示于选曲 · ' : '仅在管理页 · ') + group.count + ' 首',
            buttons: [{ text: '成员', run: () => t.openClass(group.playlistId) },
                ...(group.system ? [] : [
                    { text: group.inGame ? '移出选曲' : '加入选曲', run: () => { void t.write('class.publish', { ...ids, enabled: !group.inGame }, true); } },
                    { text: '上移', enabled: n > 0, run: () => { void t.write('class.move', { ...ids, delta: -1 }, true); } },
                    { text: '下移', enabled: n >= 0 && n < custom.length - 1, run: () => { void t.write('class.move', { ...ids, delta: 1 }, true); } },
                ])] });
    }
    return rows;
}

export function configurationToolRows(route: ConfigurationRoute): ConfigurationRow[] {
    const t = route.tools;
    if (!t) return [{ id: 'platform-unavailable', title: '本机工具', text: '当前平台未连接本机设置服务' }];
    if (route.page === 'profile') {
        const profile = t.profile;
        return [
            { id: 'profile-name', title: '玩家名称', text: '最多 36 个 UTF-8 字节',
                field: profile && field(t.nameDraft ?? profile.nickname, value => { t.nameDraft = value; }, 36),
                buttons: profile && [{ text: '保存名称', run: () => { void t.write('profile.name', { nickname: t.nameDraft ?? profile.nickname }); } },
                    { text: '恢复默认名称', run: () => { void t.write('profile.resetName'); } }] },
            { id: 'profile-avatar', title: '头像', text: profile?.avatarPath ? '当前头像' : '默认头像', image: profile?.avatarPath,
                buttons: profile && [{ text: '选择并裁切', run: () => { void t.write('profile.pick'); } },
                    { text: '恢复默认头像', enabled: !!profile.avatarPath, run: () => { void t.write('profile.resetAvatar'); } }] },
        ];
    }
    if (route.page === 'songs') return songs(t);
    if (route.page === 'classes') return classes(t);
    if (route.page === 'system') {
        const status = t.diagnostics;
        const available = !!status?.archiveBytes && !status.pending;
        return [
            { id: 'system-version', title: '版本与设备', text: status ? status.version + ' (' + status.versionCode + ')\n' + status.device + ' · ' + status.android : '' },
            { id: 'system-display', title: '活动显示配置', text: status ? '实测 ' + status.refreshRate + ' Hz · 目标 ' + status.targetFps + ' fps' : '' },
            { id: 'system-actions', title: '运行日志', text: status?.error || status?.message || (status ? status.logLines + ' 行预览 · ' + Math.ceil(status.archiveBytes / 1024) + ' KB 已留存' : ''),
                wide: true, buttons: [{ text: '刷新', run: () => { void t.refresh(); } },
                    { text: '复制日志', enabled: available, run: () => { void t.write('system.copy', {}, false, '日志已复制'); } },
                    { text: '导出全部日志', enabled: available, run: () => { void t.write('system.export'); } },
                    { text: '清理日志', enabled: available, run: () => t.ask('清理日志', '删除本应用留存的日志，之后的新日志继续记录。', () => {
                        void t.write('system.clear', {}, false, '已清理');
                    }) }] },
            { id: 'system-report', title: '问题上报', wide: true,
                text: status?.uploadStatus || '手动上传本应用留存的完整日志，服务器默认保留 7 天。无需登录。',
                buttons: [{ text: '上传日志', enabled: available, run: () => { void t.write('system.upload', {}, false, ''); } }] },
            { id: 'system-log', title: '最近日志（预览）', text: status?.log || '暂无日志',
                wide: true, height: 1080 },
        ];
    }
    const status = t.apply;
    const save = (all: boolean): void => t.ask('应用并重启', '设置保存后会重新启动 RM64。', () => {
        t.applyRate(true, () => {
            if (!all || !route.speedDraft) return undefined;
            route.saveSpeed();
            return route.speed.error;
        });
    });
    return [
        { id: 'apply-refresh', title: '目标帧率（FPS）', wide: true,
            text: status ? '0 自动最高 · 当前屏幕 ' + status.measuredHz + ' Hz · 运行目标 ' + status.targetFps + ' FPS' : '',
            field: { ...field(t.rateDraft ?? '', value => { t.rateDraft = value; }, 10, true), enabled: !!status },
            buttons: [{ text: '恢复自动最高', enabled: !!status, run: () => { t.rateDraft = '0'; } }] },
        { id: 'apply-library', title: '曲库索引',
            text: status?.ready ? '当前曲库修订 ' + status.catalogRevision : status?.libraryError || '无可用曲库',
            buttons: [{ text: '刷新状态', run: () => { void t.refresh(); } }] },
        { id: 'apply-restart', title: '应用与重启', text: status?.message ?? '',
            buttons: [{ text: '应用帧率并重启', enabled: !!status, run: () => save(false) },
                { text: '应用全部并重启', enabled: !!status, run: () => save(true) }] },
    ];
}

export function configurationLibraryRows(t: ConfigurationTools): ConfigurationRow[] {
    const s = t.scan;
    return [{ id: 'library-scan', title: '校验曲库文件', wide: true,
        text: s ? verificationSummary(s) : '核对已登记谱面和媒体的实际文件',
        buttons: [{ text: '全量扫描', run: () => t.scanLibrary(), enabled: !t.busy },
            { text: '保留成绩并登记新版谱', run: () => t.ask('登记新版谱', '更新已变动且验证通过的谱面修订。保留以前的成绩。', () => t.applyScan('keep')),
                enabled: !!s?.changedCharts.length }] },
        ...(s?.issues.length ? [{ id: 'library-scan-details', title: '检查明细', wide: true, height: 510,
            text: s.issues.slice(0, 24).join('\n') }] : [])];
}
