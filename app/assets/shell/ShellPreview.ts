import {
    _decorator, Camera, Canvas, Color, Component, director, Director, Layers, Node, ResolutionPolicy,
    screen, UITransform, view,
} from 'cc';
import { createViewport, NO_INSETS } from './ShellLayout';
import { layoutShell, screenRect } from '../../tests/fixtures/ShellFixtureLayout';
import type { Action, Insets, Mode, ShellState, Viewport } from './ShellLayout';
import { ShellFixtureView as ShellView } from '../../tests/fixtures/ShellFixtureView';

const { ccclass } = _decorator;
const AVAILABLE: Readonly<Record<Mode, boolean>> = {
    'classic-4': true, 'classic-5': true, 'classic-6': true, papa: true, weekly: false, online: true,
};

/** Isolated host fixture. Production supplies its own readiness, insets and route controller. */
@ccclass('Rm64ShellPreview')
export class ShellPreview extends Component {
    private canvas!: Node;
    private shell!: ShellView;
    private viewport?: Viewport;
    private pixels: [number, number] = [0, 0];
    private insets: Insets = NO_INSETS;
    private state: ShellState = { page: 'startup', startup: 'preparing' };
    private lastAction: Action | null = null;
    private revision = 0;
    private frames = 0;

    start(): void {
        const params = new URLSearchParams(window.location.search);
        const fixture = params.get('startup');
        const padding = params.get('insets');
        if (padding) {
            const [left, top, right, bottom] = padding.split(',').map(Number);
            this.insets = { left, top, right, bottom };
        }
        if (fixture === 'failed') {
            this.state = { page: 'startup', startup: 'failed', detail: '曲库读取失败。' };
        } else if (fixture === 'empty') {
            this.state = { page: 'startup', startup: 'empty' };
        }

        this.canvas = new Node('ShellPreviewCanvas');
        this.canvas.layer = Layers.Enum.UI_2D;
        this.node.addChild(this.canvas);
        this.canvas.addComponent(UITransform);
        const cameraNode = new Node('ShellPreviewCamera');
        this.canvas.addChild(cameraNode);
        cameraNode.setPosition(0, 0, 1000);
        const camera = cameraNode.addComponent(Camera);
        camera.projection = Camera.ProjectionType.ORTHO;
        camera.near = 0;
        camera.far = 2000;
        camera.visibility = Layers.Enum.UI_2D;
        camera.clearColor = new Color(16, 23, 41, 255);
        this.canvas.addComponent(Canvas).cameraComponent = camera;
        this.shell = new ShellView(this.canvas, action => this.route(action));
        Object.assign(globalThis, { __rm64ShellPreview: () => this.receipt() });
        view.on('canvas-resize', this.resize, this);
        this.resize();
        if (!fixture) {
            director.once(Director.EVENT_AFTER_DRAW, () => this.show({ page: 'lobby' }));
        }
    }

    onDestroy(): void {
        view.off('canvas-resize', this.resize, this);
        this.shell?.dispose();
    }

    private resize(): void {
        const { width, height } = screen.windowSize;
        if (width <= 0 || height <= 0 || (this.pixels[0] === width && this.pixels[1] === height)) return;
        this.pixels = [width, height];
        this.viewport = createViewport(width, height, this.insets);
        const { canvas } = this.viewport;
        view.setDesignResolutionSize(canvas.width, canvas.height, ResolutionPolicy.EXACT_FIT);
        this.canvas.getComponent(UITransform)!.setContentSize(canvas.width, canvas.height);
        this.render();
    }

    private route(action: Action): void {
        this.lastAction = action;
        if (action === 'modes') this.show({ page: 'modes', enabled: AVAILABLE });
        else if (action === 'back') this.show({ page: 'lobby' });
        else if (action === 'retry') this.show({ page: 'startup', startup: 'preparing' });
    }

    private show(state: ShellState): void {
        this.state = state;
        this.render();
    }

    private render(): void {
        if (!this.viewport) return;
        this.shell.present(this.viewport, this.state);
        const revision = ++this.revision;
        const state = this.state;
        director.once(Director.EVENT_AFTER_DRAW, () => {
            if (revision !== this.revision) return;
            ++this.frames;
            console.info(`[RM64_SHELL_PREVIEW] page=${state.page} profile=${this.viewport?.profile}`);
        });
    }

    private receipt(): object | null {
        if (!this.viewport) return null;
        const layout = layoutShell(this.viewport, this.state);
        return {
            state: this.state, lastAction: this.lastAction, frames: this.frames,
            profile: this.viewport.profile, viewport: this.pixels, insets: this.insets,
            safe: screenRect(this.viewport, this.viewport.safe),
            actions: layout.controls.map(({ action, enabled, rect }) => ({
                action, enabled, rect: screenRect(this.viewport!, rect),
            })),
        };
    }
}
