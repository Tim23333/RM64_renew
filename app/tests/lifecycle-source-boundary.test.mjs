import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { ConfigurationRoute } from '../assets/scripts/pages/configuration-route.ts';
import { libraryPort } from '../assets/scripts/pages/platform-port.ts';

const source = path => readFileSync(new URL(path, import.meta.url), 'utf8');
const hash = value => createHash('sha256').update(value).digest('hex');

test('configuration uses the current library and canonical import operations only', () => {
    const calls = [];
    const overview = 'com/cocos/game/Rm64LibraryOverview';
    const importer = 'com/cocos/game/Rm64LibraryImport';
    let picks = 0;
    const port = libraryPort((owner, method, signature) => {
        calls.push([owner, method, signature]);
        if (method === 'summary') return JSON.stringify({ status: 'ready', path: 'library', songs: 3 });
        if (method === 'status') return 'ready\n导入完成';
    }, () => picks++);
    const route = new ConfigurationRoute(undefined, port);
    route.open('library');
    assert.equal(route.overview.value.songs, 3);
    route.authorizeStorage();
    route.pick();
    route.pick(true);
    assert.equal(picks, 1);
    const { state, detail } = port.status();
    route.acceptImport(state, detail);
    assert.equal(route.importMessage, '导入完成');
    route.pick(true);
    assert.equal(picks, 2);
    assert.deepEqual(calls, [
        [overview, 'summary', '()Ljava/lang/String;'],
        [overview, 'authorizeDefaultStorage', '()V'],
        [importer, 'pick', '()V'],
        [importer, 'status', '()Ljava/lang/String;'],
        [overview, 'summary', '()Ljava/lang/String;'],
        [importer, 'pickDirectory', '()V'],
    ]);
});

test('PaPa removes only the obsolete draw export and retains the original presentation serializer', () => {
    const java = source('../../bridge/jsb/android/src/com/cocos/game/Rm64Papa.java');
    const cpp = source('../../bridge/jsb/android/rm64papa_bridge.cpp');
    assert.doesNotMatch(java, /native String draw\(/);
    assert.doesNotMatch(cpp, /Java_com_cocos_game_Rm64Papa_draw\(/);
    assert.match(java, /String presentation\(\)\s*\{\s*return presentationNative\(\);/);
    assert.match(cpp, /Java_com_cocos_game_Rm64Papa_presentationNative/);
    const begin = cpp.indexOf('std::string presentation_packet()');
    const end = cpp.indexOf('void close()', begin);
    assert.equal(hash(cpp.slice(begin, end)), 'fb818c2b4e6343f807fc9f4860b75656a6d3296a4b3562c9134aa1d5e28d3fe2');
});

test('the production shell has no generic lobby/modes renderer or layout dependency', () => {
    const shell = source('../assets/shell/ShellView.ts');
    assert.match(shell, /Extract<ShellState, \{ startup: 'failed' \}>/);
    assert.doesNotMatch(shell, /layoutShell|drawLobbyMeter|state\.page === '(modes|lobby)'/);
    const fixture = source('./fixtures/ShellFixtureView.ts');
    assert.match(fixture, /state\.page === 'modes'/);
    assert.match(fixture, /state\.page === 'lobby'/);
});
