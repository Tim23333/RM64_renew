import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { stripTypeScriptTypes } from 'node:module';
import { test } from 'node:test';

const source = readFileSync(new URL('../assets/scripts/OriginalPage.ts', import.meta.url), 'utf8');
const loader = source.slice(source.indexOf('type OwnPageResource'), source.indexOf('/** Draws selected source'));
const loadPages = new Function(stripTypeScriptTypes(loader.replace('export async', 'async'), { mode: 'transform' })
    + '\nreturn loadPageResources;')();

test('页面组任一加载失败，先等迟到成功，再各释放一次资源', async () => {
    const early = Promise.withResolvers(), missing = Promise.withResolvers(), late = Promise.withResolvers();
    const reason = new Error('Missing atlas');
    const closed = [];
    let settled = false;
    const load = loadPages(own => Promise.all([
        own(early.promise, resource => closed.push(resource)),
        own(missing.promise, resource => closed.push(resource)),
        own(late.promise, resource => closed.push(resource)),
    ]));
    const completes = assert.rejects(load, error => error === reason).then(() => { settled = true; });
    early.resolve('earlier frame');
    missing.reject(reason);
    await Promise.resolve();
    assert.deepEqual(closed, []);
    assert.equal(settled, false);
    late.resolve('later texture');
    await completes;
    assert.deepEqual(closed, ['later texture', 'earlier frame']);
});

test('加载成功交给页面持有，失败后允许下一次取得新对象', async () => {
    const closed = [];
    const load = async (path, rejected) => loadPages(own => Promise.all([
        own(Promise.resolve(path), resource => closed.push(resource)),
        own(rejected ? Promise.reject(new Error('failed')) : Promise.resolve('texture'), resource => closed.push(resource)),
    ]));
    await assert.rejects(load('old', true), /failed/);
    assert.deepEqual(await load('current', false), ['current', 'texture']);
    assert.deepEqual(closed, ['old']);
});
