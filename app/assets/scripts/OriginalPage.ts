import { Asset, Color, EventTouch, Graphics, ImageAsset, JsonAsset, Label, Layers, Node,
    Rect, resources, Size, Sprite, SpriteFrame, Texture2D, UITransform } from 'cc';

export type RectData = [number, number, number, number];
type Control = { rect: RectData; image?: string; pressed?: string; text?: string; font?: number };
type Layout = { nodes: Record<string, Record<string, Control>>; frames: Record<string, RectData> };

function load<T extends Asset>(path: string, type: new () => T): Promise<T> {
    return new Promise((resolve, reject) => resources.load(path, type, (error, value) => {
        if (error) reject(error);
        else resolve(value as T);
    }));
}

type OwnPageResource = <T>(load: Promise<T>, close: (resource: T) => void) => Promise<T>;

/** A failed group must wait for and release assets that finish after its first error. */
export async function loadPageResources<T>(load: (own: OwnPageResource) => Promise<T>): Promise<T> {
    const pending: Promise<unknown>[] = [];
    const releases: (() => void)[] = [];
    try {
        return await load((promise, close) => {
            const owned = promise.then(resource => {
                releases.push(() => close(resource));
                return resource;
            });
            pending.push(owned);
            return owned;
        });
    } catch (error) {
        await Promise.allSettled(pending);
        for (let i = releases.length - 1; i >= 0; --i) releases[i]();
        throw error;
    }
}

/** Draws selected source controls using their original top-left authored rectangles. */
export class OriginalPage {
    private readonly frames = new Map<string, SpriteFrame>();

    static async open(bundle = 'papa'): Promise<OriginalPage> {
        const [layout, image] = await Promise.all([
            load(`${bundle}/layout`, JsonAsset), load(`${bundle}/presentation`, ImageAsset),
        ]);
        return new OriginalPage(layout.json as unknown as Layout, image);
    }

    private constructor(private readonly data: Layout, private readonly image: ImageAsset) {}

    private texture?: Texture2D;

    private frame(key: string, ends?: readonly [number, number]): SpriteFrame {
        const id = ends ? `${key}/${ends[0]}/${ends[1]}` : key;
        const existing = this.frames.get(id);
        if (existing) return existing;
        if (!this.texture) {
            this.texture = new Texture2D();
            this.texture.image = this.image;
        }
        const [x, y, w, h] = this.data.frames[key];
        const frame = new SpriteFrame();
        frame.reset({ texture: this.texture, rect: new Rect(x, y, w, h), originalSize: new Size(w, h) });
        if (ends) [frame.insetLeft, frame.insetRight] = ends;
        this.frames.set(id, frame);
        return frame;
    }

    rect(page: string, name: string): RectData {
        return this.data.nodes[page][name].rect;
    }

    control(page: string, name: string): Readonly<Control> {
        return this.data.nodes[page][name];
    }

    controlNames(page: string): readonly string[] {
        return Object.keys(this.data.nodes[page]);
    }

    box(parent: Node, name: string, [x, y, w, h]: RectData): Node {
        const node = new Node(name);
        node.layer = Layers.Enum.UI_2D;
        parent.addChild(node);
        node.setPosition(x + w / 2 - 480, 320 - y - h / 2);
        node.addComponent(UITransform).setContentSize(w, h);
        return node;
    }

    picture(parent: Node, page: string, name: string, image?: string): Sprite {
        const control = this.data.nodes[page][name];
        return this.sprite(parent, name, control.rect, image ?? control.image!);
    }

    sprite(parent: Node, name: string, rect: RectData, image: string, ends?: readonly [number, number]): Sprite {
        const sprite = this.box(parent, name, rect).addComponent(Sprite);
        sprite.sizeMode = Sprite.SizeMode.CUSTOM;
        if (ends) sprite.type = Sprite.Type.SLICED;
        this.setPicture(sprite, image, ends);
        return sprite;
    }

    setPicture(sprite: Sprite, image: string, ends?: readonly [number, number]): void {
        sprite.spriteFrame = this.frame(image, ends);
    }

    text(parent: Node, page: string, name: string, value?: string): Label {
        const control = this.data.nodes[page][name];
        return this.caption(parent, name, control.rect, value ?? control.text ?? '', control.font ?? 24);
    }

    caption(parent: Node, name: string, rect: RectData, value: string, size: number): Label {
        const label = this.box(parent, name, rect).addComponent(Label);
        label.string = value;
        label.fontFamily = 'sans-serif';
        label.fontSize = size;
        label.lineHeight = size + 2;
        label.enableWrapText = false;
        label.overflow = Label.Overflow.SHRINK;
        label.horizontalAlign = Label.HorizontalAlign.CENTER;
        label.verticalAlign = Label.VerticalAlign.CENTER;
        return label;
    }

    hit(node: Node, action: () => void): void {
        node.on(Node.EventType.TOUCH_END, (event: EventTouch) => {
            event.propagationStopped = true;
            action();
        });
    }

    button(parent: Node, page: string, name: string, action: () => void, pressed?: string): void {
        const normal = this.data.nodes[page][name].image!;
        const sprite = this.picture(parent, page, name);
        if (pressed) {
            sprite.node.on(Node.EventType.TOUCH_START, () => this.setPicture(sprite, pressed));
            sprite.node.on(Node.EventType.TOUCH_CANCEL, () => this.setPicture(sprite, normal));
        }
        this.hit(sprite.node, () => {
            if (pressed) this.setPicture(sprite, normal);
            action();
        });
    }

    shade(parent: Node, color: Color): Node {
        const overlay = this.box(parent, 'Modal', [0, 0, 960, 640]);
        const g = overlay.addComponent(Graphics);
        g.fillColor = color;
        g.rect(-480, -320, 960, 640);
        g.fill();
        this.hit(overlay, () => {});
        return overlay;
    }

    close(): void {
        for (const frame of this.frames.values()) frame.destroy();
        this.texture?.destroy();
    }
}
