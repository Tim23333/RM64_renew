// Check the real Creator export using a muted, isolated Chromium instance.
import { spawn } from 'node:child_process';
import { createServer } from 'node:http';
import { createReadStream } from 'node:fs';
import { mkdir, readFile, rm, stat, writeFile } from 'node:fs/promises';
import { dirname, extname, join, relative, resolve } from 'node:path';
import { once } from 'node:events';
import { setTimeout as delay } from 'node:timers/promises';

const [webExport, chromium, receipt] = process.argv.slice(2);
if (!webExport || !chromium || !receipt) {
    throw new Error('Usage: node smoke_web.mjs <Creator web-desktop> <Edge or Chromium exe> <receipt.json>');
}
const webRoot = resolve(webExport);
const receiptDirectory = dirname(resolve(receipt));
const profile = join(receiptDirectory, 'smoke-browser');
await mkdir(profile);
const mime = new Map([['.html', 'text/html'], ['.js', 'text/javascript'], ['.json', 'application/json'],
    ['.css', 'text/css'], ['.wasm', 'application/wasm'], ['.png', 'image/png']]);
const server = createServer(async (request, response) => {
    const pathname = decodeURIComponent(new URL(request.url, 'http://127.0.0.1').pathname);
    if (pathname === '/favicon.ico') {
        response.writeHead(204).end();
        return;
    }
    const filename = resolve(webRoot, `.${pathname === '/' ? '/index.html' : pathname}`);
    if (relative(webRoot, filename).startsWith('..') || !(await stat(filename).catch(() => null))?.isFile()) {
        response.writeHead(404).end();
        return;
    }
    response.writeHead(200, { 'Content-Type': mime.get(extname(filename)) ?? 'application/octet-stream' });
    createReadStream(filename).pipe(response);
});
server.listen(0, '127.0.0.1');
await once(server, 'listening');
const browser = spawn(chromium, ['--headless=new', '--mute-audio', '--no-first-run', '--no-default-browser-check',
    '--disable-background-networking', '--use-angle=swiftshader', '--enable-unsafe-swiftshader',
    '--remote-debugging-port=0', `--user-data-dir=${profile}`, 'about:blank'], { stdio: 'ignore', windowsHide: true });
const closed = once(browser, 'close');
const marker = '[RM64_P0B_LAUNCH] platform=web classicAbi=not-linked';
const messages = [];
const errors = [];
const expires = Date.now() + 25000;
let connection;
let failure;

try {
    let port;
    while (!port && Date.now() < expires && browser.exitCode === null) {
        const address = await readFile(join(profile, 'DevToolsActivePort'), 'utf8').catch(() => '');
        port = address.split('\n')[0];
        if (!port) await delay(100);
    }
    if (!port) throw new Error('headless DevTools did not start');
    const tabs = await (await fetch(`http://127.0.0.1:${port}/json/list`)).json();
    connection = new WebSocket(tabs.find(tab => tab.type === 'page').webSocketDebuggerUrl);
    await once(connection, 'open');
    let nextId = 0;
    const replies = new Map();
    connection.addEventListener('message', ({ data }) => {
        const message = JSON.parse(data);
        const params = message.params;
        if (message.id === -1) return; // Browser.close is sent without a pending command.
        if (message.id !== undefined) {
            const [complete, fail] = replies.get(message.id);
            replies.delete(message.id);
            if (message.error) fail(new Error(message.error.message));
            else complete(message.result);
        } else if (message.method === 'Runtime.exceptionThrown') {
            errors.push(params.exceptionDetails.exception?.description ?? params.exceptionDetails.text);
        } else if (message.method === 'Runtime.consoleAPICalled') {
            const line = params.args.map(arg => arg.value ?? arg.description ?? '').join(' ');
            messages.push(line);
            if (params.type === 'error' || params.type === 'assert') errors.push(line);
        } else if (message.method === 'Log.entryAdded' && params.entry.level === 'error') {
            errors.push(params.entry.text);
        }
    });
    function command(method, params = {}) {
        const id = ++nextId;
        return new Promise((complete, fail) => {
            replies.set(id, [complete, fail]);
            connection.send(JSON.stringify({ id, method, params }));
        });
    }
    await Promise.all(['Runtime.enable', 'Page.enable', 'Log.enable'].map(method => command(method)));
    await command('Page.navigate', { url: `http://127.0.0.1:${server.address().port}/` });
    while (!errors.length && !messages.includes(marker) && Date.now() < expires) await delay(100);
    await delay(750);
    if (errors.length || !messages.includes(marker)) throw new Error('Creator did not render a clean first frame');
} catch (error) {
    failure = String(error);
} finally {
    if (connection?.readyState === WebSocket.OPEN) {
        connection.send(JSON.stringify({ id: -1, method: 'Browser.close' }));
        await Promise.race([closed, delay(2000)]);
    }
    connection?.close();
    if (browser.exitCode === null) browser.kill();
    await closed;
    server.close();
    // Only delete the unique profile this invocation created next to its receipt.
    if (relative(receiptDirectory, resolve(profile)) === 'smoke-browser') {
        await rm(profile, { recursive: true, maxRetries: 3 });
    }
}

await writeFile(receipt, JSON.stringify({ status: failure ? 'FAIL_WEB_SMOKE' : 'PASS_WEB_SMOKE',
    marker, messages, errors, failure }, null, 2) + '\n');
console.log(failure ? 'FAIL_WEB_SMOKE' : 'PASS_WEB_SMOKE', failure ?? marker);
if (failure) process.exitCode = 1;
