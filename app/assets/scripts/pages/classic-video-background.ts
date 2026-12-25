import { Sprite, SpriteFrame, Texture2D } from 'cc';
import type { ClassicVideoFrame } from './round-session';

type CopyFrame = (roundId: number, sequence: number, pixels: Uint8Array) => boolean;

/** A round owns one RGBA8 texture and its reusable upload buffer. */
export class ClassicVideoBackground {
    private frame?: SpriteFrame;
    private texture?: Texture2D;
    private pixels?: Uint8Array;
    private sequence = 0;
    private reportPtsUs = -1;
    private failed = false;

    constructor(private readonly sprite: Sprite, private readonly roundId: number) {
        sprite.node.active = false;
    }

    paint(frame: ClassicVideoFrame | undefined, error: string | undefined): boolean {
        if (error) this.fail(error);
        if (this.failed) return false;
        if (!frame || frame.sequence === this.sequence) return this.sprite.node.active;
        try {
            const copy = (globalThis as { rm64CopyVideoFrame?: CopyFrame }).rm64CopyVideoFrame;
            if (!copy) return this.fail('native texture bridge unavailable');
            const { width, height } = frame;
            if (!Number.isInteger(width) || !Number.isInteger(height) || width < 1 || height < 1 ||
                    width > 960 || height > 640) return this.fail('invalid RGBA8 frame dimensions');
            if (this.texture?.width !== width || this.texture.height !== height) {
                this.resetTexture(width, height);
            }
            if (!copy(this.roundId, frame.sequence, this.pixels!)) return this.sprite.node.active;
            this.texture!.uploadData(this.pixels!);
            if (this.reportPtsUs < 0 || frame.ptsUs < this.reportPtsUs || frame.ptsUs >= this.reportPtsUs + 5_000_000) {
                this.reportPtsUs = frame.ptsUs;
                const geometry = [width, height, frame.rotation, frame.colorStandard, frame.colorRange, 'rgba8'].join(':');
                console.info('[RM64_VIDEO_FRAME]', this.roundId, frame.ptsUs, frame.targetPtsUs, geometry);
            }
            this.sequence = frame.sequence;
            this.sprite.node.active = true;
            return true;
        } catch (failure) {
            return this.fail(String(failure));
        }
    }

    dispose(): void {
        this.releaseTexture();
    }

    private fail(error: string): false {
        if (!this.failed) console.warn('[RM64_VIDEO_FALLBACK]', this.roundId, error);
        this.failed = true;
        this.releaseTexture();
        return false;
    }

    private resetTexture(width: number, height: number): void {
        this.releaseTexture();
        this.texture = new Texture2D();
        this.texture.reset({ width, height, format: Texture2D.PixelFormat.RGBA8888 });
        this.texture.setWrapMode(Texture2D.WrapMode.CLAMP_TO_EDGE, Texture2D.WrapMode.CLAMP_TO_EDGE);
        this.pixels = new Uint8Array(width * height * 4);
        this.frame = new SpriteFrame();
        this.frame.texture = this.texture;
        this.frame.packable = false;
        this.sprite.spriteFrame = this.frame;
    }

    private releaseTexture(): void {
        this.sprite.node.active = false;
        this.sprite.spriteFrame = null;
        this.frame?.destroy();
        this.texture?.destroy();
        this.frame = undefined;
        this.texture = undefined;
        this.pixels = undefined;
    }
}
