import type { AndroidCall } from './android-call';
import type { ClassicFilters, ClassicKeys } from './classic-route';
import type { ConfigurationPort, LibraryOverview } from './configuration-route';

const classic = 'com/cocos/game/Rm64ClassicRound';
const importer = 'com/cocos/game/Rm64LibraryImport';
const overview = 'com/cocos/game/Rm64LibraryOverview';

export function platformPort(call: AndroidCall) {
    return {
        targetFps(): number {
            return call('com/cocos/game/Rm64DisplayRate', 'targetFps', '()I') as number;
        },
        abiVersion(): number {
            const abi = call('com/cocos/game/Rm64ClassicProbe', 'abiVersion', '()I');
            if (typeof abi !== 'number' || !Number.isInteger(abi) || abi <= 0) throw new Error(`经典接口版本无效 ${abi}`);
            return abi;
        },
        shareResult(text: string): void {
            call(classic, 'shareResult', '(Ljava/lang/String;)V', text);
        },
        catalogFilters(keys: ClassicKeys): ClassicFilters {
            const raw = call(classic, 'catalogFilters', '(I)Ljava/lang/String;', keys);
            if (typeof raw !== 'string') throw new Error('曲库筛选未返回 JSON');
            return JSON.parse(raw) as ClassicFilters;
        },
        cue(clip: 1 | 2): void {
            call('com/cocos/game/Rm64MenuAudio', 'cue', '(I)Ljava/lang/String;', clip);
        },
    };
}

interface LibraryPort extends ConfigurationPort {
    status(): { state: string; detail: string };
}

export function libraryPort(call?: AndroidCall, onPick?: () => void): LibraryPort {
    function pick(method: 'pick' | 'pickDirectory'): void {
        if (!call) throw new Error(method === 'pick' ? '系统文件选择器当前不可用' : '系统文件夹选择器当前不可用');
        call(importer, method, '()V');
        onPick?.();
    }
    return {
        summary(): LibraryOverview {
            if (!call) throw new Error('本机曲库概要服务不可用');
            const raw = call(overview, 'summary', '()Ljava/lang/String;');
            if (typeof raw !== 'string') throw new Error('曲库概要未返回 JSON');
            return JSON.parse(raw) as LibraryOverview;
        },
        pick: () => pick('pick'),
        pickDirectory: () => pick('pickDirectory'),
        authorizeStorage(): void {
            if (!call) throw new Error('本机存储授权服务不可用');
            call(overview, 'authorizeDefaultStorage', '()V');
        },
        status() {
            if (!call) throw new Error('本机曲库导入服务不可用');
            const raw = call(importer, 'status', '()Ljava/lang/String;');
            if (typeof raw !== 'string') throw new Error('曲库导入未返回状态');
            const [state, detail] = raw.split('\n', 2);
            return { state, detail };
        },
    };
}
