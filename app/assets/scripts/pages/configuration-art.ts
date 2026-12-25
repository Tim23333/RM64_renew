import { Node, Sprite } from 'cc';
import { OriginalPage } from '../OriginalPage';
import type { ConfigurationPiece } from './configuration-view';

/** Shared PNG and JSON; Slice rectangles are L/T/R/B in source pixels. */
export class ConfigurationArt {
    static async load(): Promise<ConfigurationArt> {
        return new ConfigurationArt(await OriginalPage.open('configuration'));
    }
    private constructor(private readonly art: OriginalPage) {}
    paint(node: Node, piece: ConfigurationPiece): Sprite {
        const sprite = node.getComponent(Sprite) ?? node.addComponent(Sprite);
        sprite.sizeMode = Sprite.SizeMode.CUSTOM;
        this.art.setPicture(sprite, piece);
        const [left, top, right, bottom] = this.art.rect('Slice', piece);
        sprite.type = left || top || right || bottom ? Sprite.Type.SLICED : Sprite.Type.SIMPLE;
        const frame = sprite.spriteFrame!;
        [frame.insetLeft, frame.insetTop, frame.insetRight, frame.insetBottom] = [left, top, right, bottom];
        return sprite;
    }
    dispose(): void { this.art.close(); }
}
