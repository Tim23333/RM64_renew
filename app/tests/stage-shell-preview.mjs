import { randomUUID } from 'node:crypto';
import { copyFile, cp, mkdir, readFile, writeFile } from 'node:fs/promises';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

if (!process.argv[2]) throw new Error('Usage: node stage-shell-preview.mjs <new work directory>');
const app = fileURLToPath(new URL('../', import.meta.url));
const out = resolve(process.argv[2]);
const project = join(out, 'creator-project');
const json = async path => JSON.parse(await readFile(path, 'utf8'));
const save = (path, data) => writeFile(path, JSON.stringify(data, null, 2) + '\n');
const creatorPath = path => path.replaceAll('\\', '/');

await mkdir(out);
await mkdir(join(project, 'assets'), { recursive: true });
await cp(join(app, 'assets/shell'), join(project, 'assets/shell'), { recursive: true });
await copyFile(join(app, 'assets/shell.meta'), join(project, 'assets/shell.meta'));
for (const fixture of ['ShellFixtureLayout.ts', 'ShellFixtureView.ts']) {
    await writeFile(join(project, 'assets/shell', fixture),
        (await readFile(join(app, 'tests/fixtures', fixture), 'utf8'))
            .replaceAll('../../assets/shell/ShellLayout', './ShellLayout'));
}
await writeFile(join(project, 'assets/shell/ShellPreview.ts'),
    (await readFile(join(app, 'assets/shell/ShellPreview.ts'), 'utf8'))
        .replace('../../tests/fixtures/ShellFixtureView', './ShellFixtureView')
        .replace('../../tests/fixtures/ShellFixtureLayout', './ShellFixtureLayout'));

await cp(join(app, 'settings'), join(project, 'settings'), { recursive: true });
await copyFile(join(app, 'tsconfig.json'), join(project, 'tsconfig.json'));
await save(join(project, 'package.json'), {
    ...await json(join(app, 'package.json')), name: 'rm64-shell-preview', uuid: randomUUID(),
});
const { uuid } = await json(join(app, 'assets/shell/ShellPreview.scene.meta'));
await save(join(out, 'creator-config.json'), {
    ...await json(join(app, 'build-config/web-desktop.json')),
    name: 'RM64ShellPreview', buildPath: creatorPath(join(out, 'creator')),
    logDest: creatorPath(join(out, 'creator-detail.log')),
    startScene: uuid, scenes: [{ url: 'db://assets/shell/ShellPreview.scene', uuid }],
});
console.log('PASS_SHELL_PREVIEW_STAGE', out, uuid);
