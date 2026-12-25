import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';

const source = path => readFileSync(new URL(path, import.meta.url), 'utf8');
const hash = value => createHash('sha256').update(value).digest('hex');

test('configuration exposes the current library and canonical import only', () => {
    const launch = source('../assets/scripts/LaunchSmoke.ts');
    const begin = launch.indexOf('        if (!this.configuration) this.configuration = new ConfigurationRoute');
    const end = launch.indexOf('        this.onlineRoute?.setAccountSettings(true);', begin);
    assert.ok(begin > 0 && end > begin);
    const port = launch.slice(begin, end);
    assert.match(port, /'summary', '\(\)Ljava\/lang\/String;'/);
    assert.match(port, /'pick', '\(\)V'/);
    assert.match(port, /'authorizeDefaultStorage', '\(\)V'/);
    assert.doesNotMatch(port, /migrateLegacy|selectShared/);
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
