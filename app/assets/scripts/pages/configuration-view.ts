import { assetManager, BlockInputEvents, Button, Color, EditBox, ImageAsset, isValid,
    Label, Layers, Mask, Node, ScrollView, Sprite, SpriteFrame, Texture2D, UITransform, Vec2 } from 'cc';
import type { Rect, Viewport } from '../../shell/ShellLayout';
import type { OnlineRoute } from './online-route';
import { configurationLayout, configurationNavigation, configurationButton } from './configuration-layout';
import { CONFIGURATION_PAGES, ConfigurationRoute } from './configuration-route';
import { configurationLibraryRows, configurationToolRows } from './configuration-tool-rows';
import type { ConfigurationField as Field, ConfigurationRow as Row } from './configuration-tool-rows';

/** PNG/JSON intake adapter. The painter supplies a Sprite for each semantic piece; no business text is baked in. */
export type ConfigurationPiece = 'backdrop' | 'rail' | 'pane' | 'pane-header' | 'nav-normal' | 'nav-selected' |
    'card' | 'row' | 'button-normal' | 'button-pressed' | 'button-disabled';
export type ConfigurationPainter = (node: Node, piece: ConfigurationPiece) => Sprite;
export class ConfigurationView {
    private root?: Node;
    private scroll?: ScrollView;
    private activeScope?: string;
    private route?: ConfigurationRoute;

    constructor(private readonly parent: Node, private readonly paint: ConfigurationPainter,
        private readonly chrome: (root: Node, viewport: Viewport) => void, private readonly changed: () => void,
        private readonly previewPanel: () => void,
        private readonly paintAvatar?: (node: Node, path: string) => void) {}

    present(viewport: Viewport, route: ConfigurationRoute, online: OnlineRoute | undefined): void {
        this.hide();
        this.route = route;
        const scope = this.activeScope = route.tools?.scrollScope() ?? route.page;
        const root = this.root = this.box(this.parent, 'ConfigurationCenter', viewport.canvas);
        root.addComponent(BlockInputEvents);
        this.paint(root, 'backdrop');
        this.chrome(root, viewport);
        const layout = configurationLayout(viewport);
        this.label(root, 'ConfigurationTitle', layout.title, '配置中心', 30);
        this.paint(this.box(root, 'ConfigurationRail', layout.rail), 'rail');
        this.paint(this.box(root, 'ConfigurationPane', layout.pane), 'pane');
        this.paint(this.box(root, 'ConfigurationHeading', { ...layout.pane, height: layout.body.y - layout.pane.y }), 'pane-header');
        this.label(root, 'ConfigurationPageTitle', layout.heading, CONFIGURATION_PAGES.find(p => p[0] === route.page)![1], 28);
        const navigation = configurationNavigation(viewport);
        for (const group of navigation.groups) this.label(root, `ConfigGroup-${group.title}`, group.rect, group.title, 15, new Color(154, 183, 213));
        for (const tab of navigation.tabs) this.button(root, `ConfigPage-${tab.id}`, tab.rect,
            tab.title, () => { route.select(tab.id); this.changed(); }, true, route.page === tab.id);
        const rows = this.rows(route, online);
        const tools = route.tools;
        if (tools && (tools.busy || tools.error || tools.message))
            rows.unshift({ id: 'config-status', wide: true, height: 74,
                title: tools.busy ? '正在处理' : tools.error || tools.message,
                text: '', buttons: tools.error && !tools.busy ? [{ text: '重试读取', run: () => { void tools.refresh(); } }] : undefined });
        const body = layout.body;
        const list = this.box(root, 'ConfigurationBody', body);
        // Inactive construction avoids Mask's default Graphics renderer, including the transient onLoad path.
        list.active = false;
        const stencil = this.paint(list, 'pane');
        stencil.type = Sprite.Type.SIMPLE;
        const mask = list.addComponent(Mask); mask.type = Mask.Type.SPRITE_STENCIL;
        const scroll = this.scroll = list.addComponent(ScrollView);
        scroll.horizontal = false; scroll.vertical = true; scroll.inertia = false; scroll.elastic = false;
        const rects = cardRects(body.width, rows);
        const last = rects[rects.length - 1];
        const contentHeight = Math.max(body.height, last ? last.y + last.height + 14 : 0);
        const content = this.box(list, 'ConfigurationRows', { x: 0, y: 0, width: body.width, height: contentHeight });
        content.getComponent(UITransform)!.setAnchorPoint(0, 1);
        content.setPosition(-body.width / 2, body.height / 2);
        scroll.content = content;
        rows.forEach((row, index) => {
            const rect = rects[index], width = rect.width;
            const card = this.box(content, `ConfigRow-${row.id}`, rect, true);
            this.paint(card, 'card');
            this.label(card, `${row.id}-title`, { x: 14, y: 10, width: width - 28, height: 33 }, row.title, 24);
            if (row.field) this.field(card, row.id, width, tools?.busy ? { ...row.field, enabled: false } : row.field);
            if (row.image) this.paintAvatar?.(this.box(card, row.id + '-photo', { x: width - 90, y: 20, width: 72, height: 72 }), row.image);
            if (row.text) this.label(card, `${row.id}-value`,
                { x: 14, y: row.field ? 82 : 46, width: width - (row.image ? 110 : 28), height: row.field ? 25 : row.buttons ? 52 : rect.height - 55 },
                row.text, 19, new Color(179, 205, 230), true);
            const buttons = row.buttons;
            if (buttons) {
                buttons.forEach((button, i) => this.button(card, `${row.id}-action-${i}`,
                    row.height === 74 ? { x: width - 180, y: 13, width: 166, height: 48 } : configurationButton(rect, i, buttons.length),
                    button.text, () => { button.run(); this.changed(); }, !tools?.busy && button.enabled !== false));
            }
        });
        list.active = true;
        scroll.scrollToOffset(new Vec2(0, route.offsets.get(scope) ?? 0), 0);
        if (tools?.confirmation) this.confirm(root, viewport, tools);
    }

    hide(): void {
        if (this.scroll && this.route && this.activeScope) this.route.offsets.set(this.activeScope, Math.abs(this.scroll.getScrollOffset().y));
        this.scroll = undefined;
        this.root?.removeFromParent(); this.root?.destroy(); this.root = undefined;
    }

    private rows(route: ConfigurationRoute, online: OnlineRoute | undefined): Row[] {
        if (route.page === 'game') {
            const draft = route.speedDraft, options = route.options.value;
            return [
                { id: 'speed', title: '新版调速', text: route.speed.error ?? '0.5–10.0 · 保存后下一首生效',
                    field: draft && { value: draft.text, mode: EditBox.InputMode.DECIMAL, length: 32,
                        update: text => { draft.text = text; }, enabled: draft.enabled },
                    buttons: draft && [{ text: draft.enabled ? '已启用' : '已关闭', run: () => { draft.enabled = !draft.enabled; } },
                        { text: '保存', run: () => route.saveSpeed() }] },
                { id: 'stage-layout', title: '游戏配置', text: '调整舞台中的面板、角色与显示 · 保存后下一局生效',
                    buttons: [{ text: '打开编辑器', run: this.previewPanel }] },
                { id: 'judge-offset', title: '经典延迟', text: route.options.error ?? (options ? `${options.judgeOffsetMs} ms · 下一局生效` : '读取失败'),
                    buttons: options ? [{ text: '−10 ms', run: () => route.setOffset(Math.max(-200, options.judgeOffsetMs - 10)), enabled: options.judgeOffsetMs > -200 },
                        { text: '+10 ms', run: () => route.setOffset(Math.min(200, options.judgeOffsetMs + 10)), enabled: options.judgeOffsetMs < 200 }] : undefined },
            ];
        }
        if (route.page === 'library' || route.page === 'import') {
            const value = route.overview.value;
            const number = (n: number | undefined) => n === undefined ? '未提供' : String(n);
            const rows: Row[] = [
                { id: 'library-state', title: '目录状态', text: route.overview.error ?? (value ? value.status === 'error' ? `读取失败：${value.error ?? '未提供原因'}` : value.status === 'empty' ? '尚未导入曲库' : '曲库可用' : '正在读取'), buttons: [{ text: '刷新目录', run: () => route.refreshLibrary() }] },
                { id: 'library-default-path', title: '默认存储目录', text: value?.defaultPath ?? '未取得默认目录',
                    buttons: value?.storagePermissionRequired
                        ? [{ text: '授权文件访问', run: () => route.authorizeStorage() }] : undefined },
                { id: 'library-path', title: '当前目录', text: value?.path || '当前没有可读取的曲库目录' },
                { id: 'library-counts', title: '真实统计', text: value ? `歌曲 ${number(value.songs)} · 谱面 ${number(value.charts)}\n记录 ${number(value.runs)} · 回收 ${number(value.recycled)}` : '统计不可用' },
                { id: 'library-keys', title: '键型与版本', text: value ? `4K ${number(value.keys?.['4'])} · 5K ${number(value.keys?.['5'])} · 6K ${number(value.keys?.['6'])}\nSchema ${number(value.schemaVersion)}` : '统计不可用' },
            ];
            const imports: Row[] = [
                { id: 'library-conversion', title: '导入旧版曲库',
                    text: (route.importKind === 'directory' && route.importMessage)
                        || '迁入歌曲、成绩和删除记录。已有 v5 曲库时保留现有数据。',
                    buttons: [{ text: '选择 BlueCat3 文件夹', run: () => route.pick(true), enabled: !route.importing }] },
                { id: 'library-import', title: '导入曲包',
                    text: (route.importKind === 'song' && route.importMessage) || '将曲目加入当前曲库。',
                    buttons: [{ text: '选择文件', run: () => route.pick(), enabled: !route.importing }] },
            ];
            if (route.page === 'library' && route.tools) rows.push(...configurationLibraryRows(route.tools));
            return route.page === 'import' ? [...imports, ...rows] : [...rows, ...imports];
        }
        if (route.page === 'account') {
            const state = online?.state, phase = state?.auth.phase;
            const endpointEditable = state?.serverHost !== undefined && state.serverPort !== undefined;
            const busy = online?.busy || phase === 'refreshing' || phase === 'signing-in';
            const active = phase === 'authenticated';
            return [
                { id: 'account-origin', title: '服务器地址', text: endpointEditable ? '' : '联网服务不可用',
                    field: endpointEditable ? {
                        value: route.endpointDraft.host ?? state.serverHost ?? '', mode: EditBox.InputMode.SINGLE_LINE,
                        length: 300, update: host => { route.endpointDraft.host = host; }, enabled: !online?.busy,
                    } : undefined },
                { id: 'account-port', title: '端口', text: route.endpointError ?? '',
                    field: endpointEditable ? {
                        value: route.endpointDraft.port ?? String(state.serverPort ?? ''), mode: EditBox.InputMode.NUMERIC,
                        length: 5, update: port => { route.endpointDraft.port = port; }, enabled: !online?.busy,
                    } : undefined,
                    buttons: online && endpointEditable ? [{ text: '保存', run: () => route.saveEndpoint(online), enabled: !online.busy }] : undefined },
                { id: 'account-name', title: '当前账号', text: state?.auth.username || state?.auth.displayName || '未登录' },
                { id: 'account-actions', title: '登录与退出', text: online?.error?.message ?? state?.accountStorageError?.message ?? state?.error?.message ??
                    (phase ? { guest: '未登录', authenticated: '已登录', expired: '会话已失效', 'signing-in': '正在登录', refreshing: '正在恢复会话' }[phase] : '账号服务不可用'),
                    buttons: online && state?.enabled ? [
                    { text: active ? '已登录' : '登录', run: () => { void online.login('settings'); }, enabled: !busy && !active },
                    { text: active ? '退出登录' : '清除账号', run: () => { void online.logout(); }, enabled: !busy && (active || !!state.auth.username) },
                ] : undefined },
            ];
        }
        return configurationToolRows(route);
    }

    private confirm(parent: Node, viewport: Viewport, tools: NonNullable<ConfigurationRoute['tools']>): void {
        const confirmation = tools.confirmation!;
        const overlay = this.box(parent, 'ConfigurationConfirmation', viewport.canvas);
        overlay.addComponent(BlockInputEvents);
        this.paint(overlay, 'backdrop');
        const safe = viewport.safe, width = Math.min(740, safe.width * .8), height = 250;
        const dialog = this.box(overlay, 'ConfigurationDialog', { x: safe.x + (safe.width - width) / 2,
            y: safe.y + (safe.height - height) / 2, width, height });
        this.paint(dialog, 'card');
        this.label(dialog, 'ConfigurationConfirmTitle', { x: 24, y: 12, width: width - 48, height: 48 }, confirmation.title, 31);
        this.label(dialog, 'ConfigurationConfirmText', { x: 24, y: 68, width: width - 48, height: 88 }, confirmation.text, 24, Color.WHITE, true);
        const buttonWidth = (width - 68) / 2;
        this.button(dialog, 'ConfigurationCancel', { x: 24, y: 174, width: buttonWidth, height: 48 }, '取消',
            () => { tools.confirmation = undefined; this.changed(); });
        this.button(dialog, 'ConfigurationAccept', { x: 44 + buttonWidth, y: 174, width: buttonWidth, height: 48 }, '确认',
            () => { tools.confirm(); this.changed(); });
    }

    private field(card: Node, id: string, width: number, field: Field): void {
        const rect = { x: 14, y: 44, width: width - 28, height: 38 };
        const node = this.box(card, id + '-input', rect);
        this.paint(node, field.enabled === false ? 'button-disabled' : 'row');
        const value = this.label(node, id + '-input-text',
            { x: 8, y: 0, width: rect.width - 16, height: rect.height }, field.value, 21);
        if (field.enabled === false) return;
        // EditBox initializes its own labels when enabled. Bind ours before activating it.
        node.active = false;
        const placeholder = this.label(node, id + '-input-placeholder',
            { x: 8, y: 0, width: rect.width - 16, height: rect.height }, '', 21);
        for (const label of [value, placeholder]) label.node.getComponent(UITransform)!.setAnchorPoint(0, 1);
        const editor = node.addComponent(EditBox);
        editor.textLabel = value;
        editor.placeholderLabel = placeholder;
        editor.inputMode = field.mode;
        value.verticalAlign = Label.VerticalAlign.CENTER;
        editor.maxLength = field.length;
        editor.returnType = EditBox.KeyboardReturnType.DONE;
        editor.string = field.value;
        node.on(EditBox.EventType.TEXT_CHANGED, () => field.update(editor.string));
        node.on(EditBox.EventType.EDITING_DID_ENDED, () => field.update(editor.string));
        node.active = true;
    }

    private box(parent: Node, id: string, rect: Rect, topLeft = false): Node {
        const node = new Node(id); node.layer = Layers.Enum.UI_2D; parent.addChild(node);
        const size = parent.getComponent(UITransform)!.contentSize;
        node.setPosition(rect.x + rect.width / 2 - (topLeft ? 0 : size.width / 2),
            (topLeft ? 0 : size.height / 2) - rect.y - rect.height / 2);
        node.addComponent(UITransform).setContentSize(rect.width, rect.height); return node;
    }
    private label(parent: Node, id: string, rect: Rect, text: string, size: number, color = Color.WHITE, wrap = false): Label {
        const label = this.box(parent, id, rect).addComponent(Label);
        label.string = text; label.fontSize = size; label.lineHeight = size * 1.25; label.color = color;
        label.horizontalAlign = Label.HorizontalAlign.LEFT; label.verticalAlign = Label.VerticalAlign.CENTER;
        label.enableWrapText = wrap; label.overflow = Label.Overflow.SHRINK;
        return label;
    }
    private button(parent: Node, id: string, rect: Rect, text: string, run: () => void, enabled = true, selected = false): void {
        const node = this.box(parent, id, rect);
        const normal = selected ? 'nav-selected' : enabled ? 'button-normal' : 'button-disabled';
        this.paint(node, normal);
        this.label(node, id + '-caption', { x: 8, y: 0, width: rect.width - 16, height: rect.height }, text, 21);
        if (!enabled) return;
        const button = node.addComponent(Button); button.transition = Button.Transition.NONE;
        node.on(Node.EventType.TOUCH_START, () => this.paint(node, 'button-pressed'));
        node.on(Node.EventType.TOUCH_CANCEL, () => this.paint(node, normal));
        node.on(Node.EventType.TOUCH_END, () => this.paint(node, normal));
        node.on(Button.EventType.CLICK, run);
    }
}

function cardRects(width: number, rows: readonly Row[]): Rect[] {
    const column = (width - 14) / 2;
    let y = 0, x = 0, band = 0;
    return rows.map(row => {
        if (row.wide && x > 0) { y += band + 14; x = band = 0; }
        const height = row.height ?? 158;
        const rect = { x, y, width: row.wide ? width : column, height };
        band = Math.max(band, height);
        if (row.wide || x > 0) { y += band + 14; x = band = 0; }
        else x = column + 14;
        return rect;
    });
}

export class ConfigurationAvatar {
    private entry?: { path: string; frame?: SpriteFrame; texture?: Texture2D; ready: Promise<SpriteFrame | undefined> };

    paint(node: Node, path: string): void {
        if (this.entry?.path !== path) {
            this.dispose();
            const entry: NonNullable<ConfigurationAvatar['entry']> = { path, ready: Promise.resolve(undefined) };
            this.entry = entry;
            entry.ready = new Promise(resolve => assetManager.loadRemote<ImageAsset>(path, { cacheAsset: false, ext: '.png' }, (error, image) => {
                if (error || this.entry !== entry) { resolve(undefined); return; }
                const texture = entry.texture = new Texture2D();
                texture.image = image;
                const frame = entry.frame = new SpriteFrame();
                frame.texture = texture;
                resolve(frame);
            }));
        }
        const add = (frame?: SpriteFrame): void => {
            if (!frame || !isValid(frame) || !isValid(node, true)) return;
            const sprite = node.addComponent(Sprite);
            sprite.sizeMode = Sprite.SizeMode.CUSTOM;
            sprite.spriteFrame = frame;
        };
        if (this.entry.frame) add(this.entry.frame);
        else void this.entry.ready.then(add);
    }

    dispose(): void {
        this.entry?.frame?.destroy();
        this.entry?.texture?.destroy();
        this.entry = undefined;
    }
}
