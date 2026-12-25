import { Button, Color, Graphics, Label, Layers, Node, UITransform } from 'cc';
import { layoutShell } from './ShellFixtureLayout';
import type { Action, Control, Rect, ShellState, Viewport } from '../../assets/shell/ShellLayout';

const INK = '#F1F4FF';
const SECONDARY = '#BDC9E0';
const NIGHT = '#101729';
const SURFACE = '#1A2640';
const LINE = '#2E3E60';

function color(value: string): Color {
    return Color.fromHEX(new Color(), value);
}

/** Render the owning route's snapshot. Layout and UITransform use the same rectangles. */
export class ShellFixtureView {
    private root: Node | null = null;

    constructor(private readonly canvas: Node, private readonly submit: (action: Action) => void) {}

    present(viewport: Viewport, state: ShellState): void {
        this.dispose();
        const root = new Node('Rm64Shell');
        root.layer = Layers.Enum.UI_2D;
        this.canvas.addChild(root);
        root.addComponent(UITransform).setContentSize(viewport.canvas.width, viewport.canvas.height);
        this.root = root;
        const { canvas } = viewport;
        this.drawBackdrop(root, canvas);
        const layout = layoutShell(viewport, state);
        const { headline, panel } = layout;

        if (state.page === 'modes') {
            const back = layout.controls[0].rect;
            this.text(root, '选择模式', { ...headline, x: back.x + back.width + 24, width: headline.width - back.width - 24 },
                canvas, 38, INK);
        } else {
            this.text(root, 'RM64', { ...headline, width: headline.width * 0.42 }, canvas, 36, INK);
        }

        if (state.page === 'lobby' && state.profile) {
            const { name, level } = state.profile;
            this.text(root, `${name}  Lv.${level}`, { ...headline, x: headline.x + headline.width * 0.5,
                width: headline.width * 0.5 }, canvas, 26, SECONDARY, Label.HorizontalAlign.RIGHT);
        }

        if (state.page === 'startup' && panel) {
            const title = state.startup === 'failed' ? '曲库暂不可用' : state.startup === 'empty' ? '曲库为空' : '正在准备曲库';
            this.panel(root, panel, canvas, state.startup === 'failed' ? '#F9B577' : '#83A4FF');
            this.text(root, title, this.inside(panel, 0.09, 0.15, 0.81, 0.23), canvas, 41, INK);
            if (state.detail) {
                this.text(root, state.detail, this.inside(panel, 0.09, 0.40, 0.81, 0.24), canvas, 27, SECONDARY,
                    Label.HorizontalAlign.LEFT, true);
            }
        } else if (state.page === 'lobby' && panel) {
            this.panel(root, panel, canvas, '#83A4FF');
            this.drawLobbyMeter(root, this.inside(panel, 0.10, 0.39, 0.80, 0.20), canvas);
            this.text(root, '大厅', this.inside(panel, 0.09, 0.10, 0.82, 0.21), canvas, 66, INK);
        }

        for (const control of layout.controls) {
            this.drawControl(root, control, canvas);
        }
    }

    dispose(): void {
        if (this.root) {
            this.root.removeFromParent();
            this.root.destroy();
            this.root = null;
        }
    }

    private inside(rect: Rect, x: number, y: number, w: number, h: number): Rect {
        return { x: rect.x + x * rect.width, y: rect.y + y * rect.height, width: w * rect.width, height: h * rect.height };
    }

    private node(parent: Node, name: string, rect: Rect, canvas: Rect): Node {
        const node = new Node(name);
        node.layer = Layers.Enum.UI_2D;
        parent.addChild(node);
        node.setPosition(rect.x + rect.width / 2 - canvas.width / 2, canvas.height / 2 - rect.y - rect.height / 2);
        node.addComponent(UITransform).setContentSize(rect.width, rect.height);
        return node;
    }

    private text(parent: Node, value: string, rect: Rect, canvas: Rect, size: number, tint: string,
        align = Label.HorizontalAlign.LEFT, wrap = false): void {
        const label = this.node(parent, 'Text', rect, canvas).addComponent(Label);
        label.string = value;
        label.useSystemFont = true;
        label.fontFamily = 'sans-serif';
        label.color = color(tint);
        label.fontSize = Math.floor(Math.min(size, rect.height * 0.79));
        label.lineHeight = Math.ceil(label.fontSize * 1.18);
        label.horizontalAlign = align;
        label.verticalAlign = Label.VerticalAlign.CENTER;
        label.overflow = Label.Overflow.SHRINK;
        label.enableWrapText = wrap;
    }

    private drawBackdrop(root: Node, canvas: Rect): void {
        const graphic = this.node(root, 'Backdrop', canvas, canvas).addComponent(Graphics);
        const halfWidth = canvas.width / 2;
        const halfHeight = canvas.height / 2;
        graphic.fillColor = color(NIGHT);
        graphic.rect(-halfWidth, -halfHeight, canvas.width, canvas.height);
        graphic.fill();
        graphic.fillColor = color('#141F37');
        graphic.moveTo(-halfWidth * 0.62, -halfHeight);
        graphic.lineTo(halfWidth * 0.71, halfHeight);
        graphic.lineTo(halfWidth, halfHeight);
        graphic.lineTo(halfWidth, -halfHeight);
        graphic.close();
        graphic.fill();
    }

    private panel(parent: Node, rect: Rect, canvas: Rect, accent: string): void {
        const graphic = this.node(parent, 'Panel', rect, canvas).addComponent(Graphics);
        const { width, height } = rect;
        graphic.fillColor = color(SURFACE);
        graphic.strokeColor = color(LINE);
        graphic.lineWidth = 2;
        graphic.roundRect(-width / 2 + 1, -height / 2 + 1, width - 2, height - 2, 22);
        graphic.fill();
        graphic.stroke();
        graphic.fillColor = color(accent);
        graphic.roundRect(-width / 2 + width * 0.09, height * 0.38, width * 0.07, 5, 2);
        graphic.fill();
    }

    private drawLobbyMeter(parent: Node, rect: Rect, canvas: Rect): void {
        const graphic = this.node(parent, 'LobbyPattern', rect, canvas).addComponent(Graphics);
        const bars = [0.20, 0.39, 0.63, 0.36, 0.78, 0.98, 0.61, 0.47, 0.72, 0.55, 0.31, 0.52, 0.23];
        const slot = rect.width / bars.length;
        for (const [index, value] of bars.entries()) {
            const height = rect.height * value;
            graphic.fillColor = color(index >= 4 && index <= 7 ? '#536AAB' : '#31476E');
            graphic.roundRect(-rect.width / 2 + slot * index, -height / 2, slot * 0.62, height, Math.min(5, slot * 0.16));
            graphic.fill();
        }
    }

    private drawControl(parent: Node, control: Control, canvas: Rect): void {
        const { rect, enabled, accent } = control;
        const node = this.node(parent, control.action, rect, canvas);
        const graphic = node.addComponent(Graphics);
        const { width, height } = rect;
        const featured = control.action === 'modes';
        graphic.fillColor = color(featured ? '#95AEFE' : enabled ? '#1B2946' : '#151E31');
        graphic.strokeColor = color(enabled ? '#3F5380' : '#27334D');
        graphic.lineWidth = 2;
        graphic.roundRect(-width / 2 + 1, -height / 2 + 1, width - 2, height - 2, Math.min(18, height / 4));
        graphic.fill();
        graphic.stroke();

        const localCanvas = { x: 0, y: 0, width, height };
        const title = control.detail ? this.inside(localCanvas, 0.10, 0.20, 0.76, 0.32) :
            this.inside(localCanvas, 0.10, 0.15, 0.78, 0.70);
        if (enabled && !featured && control.action !== 'back') {
            const barHeight = Math.min(27, height * 0.30);
            graphic.fillColor = color(accent);
            graphic.roundRect(-width * 0.445, -barHeight / 2, Math.min(4, width * 0.018), barHeight, 2);
            graphic.fill();
        }
        this.text(node, control.title, title, localCanvas, control.action === 'back' ? 24 : 38,
            featured ? '#101733' : enabled ? INK : '#A4B0C9');
        if (control.detail) {
            this.text(node, control.detail, this.inside(localCanvas, 0.10, 0.56, 0.80, 0.22), localCanvas, 25,
                enabled ? SECONDARY : '#8F9CBA');
        }

        const button = node.addComponent(Button);
        button.target = node;
        button.transition = Button.Transition.NONE;
        button.interactable = enabled;
        node.on(Button.EventType.CLICK, () => this.submit(control.action));
    }
}
