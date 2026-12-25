import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { createReadStream } from 'node:fs';
import { mkdtemp, readFile, stat, writeFile } from 'node:fs/promises';
import { createServer } from 'node:http';
import { dirname, extname, join, relative, resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';

const [directory, chromium, receipt] = process.argv.slice(2);
if (!receipt) throw new Error('Usage: node shell-preview-web.mjs <web export> <Chromium exe> <receipt.json>');
const root = resolve(directory);
const profile = await mkdtemp(join(dirname(resolve(receipt)), 'shell-browser-'));
const mime = new Map([['.html', 'text/html'], ['.js', 'text/javascript'], ['.json', 'application/json'],
    ['.css', 'text/css'], ['.wasm', 'application/wasm'], ['.png', 'image/png']]);
// Creator's desktop template defines a fixed editor-sized subframe.
// Only the fixture's HTML host is adapted. The exported scene and scripts stay intact.
const exportedHtml = await readFile(join(root, 'index.html'), 'utf8');
assert.ok(exportedHtml.includes('cc_exact_fit_screen="false"'));
const fixtureSettings = JSON.parse(await readFile(join(root, 'src/settings.json'), 'utf8'));
assert.equal(fixtureSettings.screen.exactFitScreen, false);
fixtureSettings.screen.exactFitScreen = true;
const fullscreenHtml = exportedHtml.replace('cc_exact_fit_screen="false"', 'cc_exact_fit_screen="true"')
    .replace('</head>', `<style>
        body { overflow: hidden; }
        #GameDiv { border: 0 !important; border-radius: 0 !important; box-shadow: none !important; }
        .header, .footer { display: none; }
    </style></head>`);
const server = createServer(async (request, response) => {
    const path = decodeURIComponent(new URL(request.url, 'http://127.0.0.1').pathname);
    if (path === '/favicon.ico') return response.writeHead(204).end();
    if (path === '/' || path === '/index.html') return response.writeHead(200, { 'Content-Type': 'text/html' }).end(fullscreenHtml);
    if (path === '/src/settings.json') {
        return response.writeHead(200, { 'Content-Type': 'application/json' }).end(JSON.stringify(fixtureSettings));
    }
    const file = resolve(root, `.${path === '/' ? '/index.html' : path}`);
    if (relative(root, file).startsWith('..') || !(await stat(file).catch(() => null))?.isFile()) {
        return response.writeHead(404).end();
    }
    response.writeHead(200, { 'Content-Type': mime.get(extname(file)) ?? 'application/octet-stream' });
    createReadStream(file).pipe(response);
});
server.listen(0, '127.0.0.1');
await once(server, 'listening');
const browser = spawn(chromium, ['--headless=new', '--mute-audio', '--no-first-run', '--no-default-browser-check',
    '--disable-background-networking', '--use-angle=swiftshader', '--enable-unsafe-swiftshader',
    '--remote-debugging-port=0', `--user-data-dir=${profile}`, 'about:blank'],
{ stdio: 'ignore', windowsHide: true });
const exited = once(browser, 'close');
const errors = [], events = [], cases = [];
let socket, failed;

async function until(check, label) {
    const expires = Date.now() + 20_000;
    while (Date.now() < expires) {
        if (errors.length) throw new Error(errors.join('\n'));
        const result = await check();
        if (result) return result;
        await delay(80);
    }
    throw new Error(`Timed out waiting for ${label}`);
}

try {
    const port = await until(async () => (await readFile(join(profile, 'DevToolsActivePort'), 'utf8')
        .catch(() => '')).split('\n')[0], 'Chromium');
    const tabs = await (await fetch(`http://127.0.0.1:${port}/json/list`)).json();
    socket = new WebSocket(tabs.find(tab => tab.type === 'page').webSocketDebuggerUrl);
    await once(socket, 'open');
    let index = 0;
    const pending = new Map();
    socket.addEventListener('message', ({ data }) => {
        const response = JSON.parse(data);
        if (pending.has(response.id)) {
            const [done, reject] = pending.get(response.id);
            pending.delete(response.id);
            if (response.error) reject(new Error(response.error.message));
            else done(response.result);
        } else if (response.method === 'Runtime.exceptionThrown') {
            const { exceptionDetails } = response.params;
            errors.push(exceptionDetails.exception?.description ?? exceptionDetails.text);
        } else if (response.method === 'Runtime.consoleAPICalled') {
            const line = response.params.args.map(arg => arg.value ?? arg.description).join(' ');
            if (line.includes('[RM64_SHELL_PREVIEW]')) events.push(line);
            if (['error', 'assert'].includes(response.params.type)) errors.push(line);
        } else if (response.method === 'Log.entryAdded' && response.params.entry.level === 'error') {
            errors.push(response.params.entry.text);
        }
    });
    const command = (method, params = {}) => new Promise((done, reject) => {
        const id = ++index;
        pending.set(id, [done, reject]);
        socket.send(JSON.stringify({ id, method, params }));
    });
    const evaluate = async expression => (await command('Runtime.evaluate', { expression, returnByValue: true })).result.value;
    const snapshot = () => evaluate('globalThis.__rm64ShellPreview?.()');
    const render = (page, label, minimumFrames = 1) => until(async () => {
        const state = await snapshot();
        return state?.frames >= minimumFrames && state.state.page === page && state;
    }, label);
    const resize = (width, height) => command('Emulation.setDeviceMetricsOverride', {
        width, height, screenWidth: width, screenHeight: height, deviceScaleFactor: 1, mobile: false,
    });
    const navigate = query => command('Page.navigate', { url: `http://127.0.0.1:${server.address().port}/?${query}` });
    async function click(state, id) {
        const control = state.actions.find(item => item.action === id);
        assert.ok(control, id);
        const [left, top, width, height] = await evaluate(`(() => {
            const r = document.querySelector('canvas').getBoundingClientRect();
            return [r.left, r.top, r.width, r.height];
        })()`);
        const { rect } = control;
        const x = left + (rect.x + rect.width / 2) / state.viewport[0] * width;
        const y = top + (rect.y + rect.height / 2) / state.viewport[1] * height;
        const fields = { x, y, button: 'left', clickCount: 1 };
        await command('Input.dispatchMouseEvent', { ...fields, type: 'mousePressed' });
        await command('Input.dispatchMouseEvent', { ...fields, type: 'mouseReleased' });
    }

    await Promise.all(['Runtime.enable', 'Page.enable', 'Log.enable'].map(method => command(method)));
    for (const [label, width, height] of [['tablet', 3008, 1880], ['phone', 2608, 1200]]) {
        await resize(width, height);
        await navigate('insets=104,17,46,63');
        const lobby = await render('lobby', label + ' lobby', 2);
        assert.deepEqual(lobby.viewport, [width, height]);
        assert.equal(lobby.profile, label);
        assert.equal(lobby.frames, 2, 'fixture rendered startup and lobby');
        assert.deepEqual(await evaluate(
            'Array.from(["left", "top", "width", "height"], k => document.querySelector("canvas").getBoundingClientRect()[k])'),
        [0, 0, width, height]);
        for (const id of ['roles', 'settings', 'announcement']) {
            await click(lobby, id);
            await until(async () => (await snapshot())?.lastAction === id, id);
        }
        await click(lobby, 'modes');
        const modes = await render('modes', label + ' modes');
        assert.deepEqual(modes.actions.map(item => item.action),
            ['back', 'classic-4', 'classic-5', 'classic-6', 'papa', 'weekly', 'online']);
        for (const id of ['classic-4', 'classic-5', 'classic-6', 'papa', 'online']) {
            await click(modes, id);
            await until(async () => (await snapshot())?.lastAction === id, id);
        }
        await click(modes, 'weekly');
        assert.equal((await snapshot()).lastAction, 'online');
        await click(modes, 'back');
        await render('lobby', label + ' back to lobby');
        cases.push({ label, viewport: [width, height], safe: modes.safe, modeActions: modes.actions });
    }
    await navigate('startup=failed');
    const failedStartup = await render('startup', 'failed startup');
    assert.equal(failedStartup.state.startup, 'failed');
    await click(failedStartup, 'retry');
    await until(async () => (await snapshot())?.state.startup === 'preparing', 'retry');
    await navigate('startup=empty');
    const empty = await render('startup', 'empty startup');
    assert.equal(empty.state.startup, 'empty');
    await click(empty, 'library');
    await until(async () => (await snapshot())?.lastAction === 'library', 'library intent');
    assert.equal(errors.length, 0);
} catch (error) {
    failed = String(error);
} finally {
    if (socket?.readyState === WebSocket.OPEN) {
        socket.send(JSON.stringify({ id: -1, method: 'Browser.close' }));
        await Promise.race([exited, delay(2000)]);
    }
    socket?.close();
    if (browser.exitCode === null) browser.kill();
    await exited;
    server.close();
}

const status = failed ? 'FAIL_SHELL_PREVIEW_WEB' : 'PASS_SHELL_PREVIEW_WEB';
await writeFile(receipt, JSON.stringify({ status, muted: true, cases, events, errors, failed }, null, 2) + '\n');
console.log(status, failed ?? `${cases.length} windows, six controls, back, retry and library intents`);
if (failed) process.exitCode = 1;
