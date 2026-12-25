import { Button, Color, Graphics, Label, Layers, Node, UITransform } from 'cc';
import type { Action, Control, Rect, ShellState, Viewport } from './ShellLayout';

const INK = '#F1F4FF';
const SECONDARY = '#BDC9E0';
const NIGHT = '#101729';
const SURFACE = '#1A2640';
const LINE = '#2E3E60';

function color(value: string): Color {
    return Color.fromHEX(new Color(), value);
}

/** Production startup failure only. The generic shell lives in the isolated test fixture. */
export class ShellView {
    private root: Node | null = null;

    constructor(private readonly canvas: Node, private readonly submit: (action: Action) => void) {}

    present(viewport: Viewport, state: Extract<ShellState, { startup: 'failed' }>): void {
        this.dispose();
        const root = new Node('Rm64Shell');
        root.layer = Layers.Enum.UI_2D;
        this.canvas.addChild(root);
        root.addComponent(UITransform).setContentSize(viewport.canvas.width, viewport.canvas.height);
        this.root = root;
        const { canvas } = viewport;
        this.drawBackdrop(root, canvas);
        const { safe } = viewport;
        const gutter = Math.min(48, safe.width * 0.045, safe.height * 0.09);
        const headline = { x: safe.x + gutter, y: safe.y + gutter,
            width: safe.width - 2 * gutter, height: Math.min(64, safe.height * 0.16) };
        const body = { x: headline.x, y: headline.y + headline.height + gutter / 2,
            width: headline.width, height: safe.height - 2.5 * gutter - headline.height };
        const width = Math.min(body.width, 680), height = Math.min(body.height, 366);
        const panel = { x: body.x + (body.width - width) / 2,
            y: body.y + (body.height - height) / 2, width, height };

        this.text(root, 'RM64', { ...headline, width: headline.width * 0.42 }, canvas, 36, INK);
        if (panel) {
            this.panel(root, panel, canvas, '#F9B577');
            this.text(root, '启动失败', this.inside(panel, 0.09, 0.15, 0.81, 0.23), canvas, 41, INK);
            this.text(root, state.detail, this.inside(panel, 0.09, 0.40, 0.81, 0.24), canvas, 27, SECONDARY,
                Label.HorizontalAlign.LEFT, true);
        }

        this.drawControl(root, { action: 'retry', title: '重试', enabled: true, accent: '#F9B577',
            rect: this.inside(panel, 0.09, 0.72, 0.49, 0.17) }, canvas);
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

    private drawControl(parent: Node, control: Control, canvas: Rect): void {
        const { rect, enabled, accent } = control;
        const node = this.node(parent, control.action, rect, canvas);
        const graphic = node.addComponent(Graphics);
        const { width, height } = rect;
        graphic.fillColor = color(enabled ? '#1B2946' : '#151E31');
        graphic.strokeColor = color(enabled ? '#3F5380' : '#27334D');
        graphic.lineWidth = 2;
        graphic.roundRect(-width / 2 + 1, -height / 2 + 1, width - 2, height - 2, Math.min(18, height / 4));
        graphic.fill();
        graphic.stroke();

        const localCanvas = { x: 0, y: 0, width, height };
        const title = control.detail ? this.inside(localCanvas, 0.10, 0.20, 0.76, 0.32) :
            this.inside(localCanvas, 0.10, 0.15, 0.78, 0.70);
        if (enabled && control.action !== 'back') {
            const barHeight = Math.min(27, height * 0.30);
            graphic.fillColor = color(accent);
            graphic.roundRect(-width * 0.445, -barHeight / 2, Math.min(4, width * 0.018), barHeight, 2);
            graphic.fill();
        }
        this.text(node, control.title, title, localCanvas, control.action === 'back' ? 24 : 38,
            enabled ? INK : '#A4B0C9');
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
