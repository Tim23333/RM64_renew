import { _decorator, Sprite, Vec3 } from 'cc';
import type { IAssembler } from 'cc';
import { CLASSIC_PLAY_SPACE } from './classic-note-poses';
import type { ClassicHoldPose } from './classic-note-poses';

const COLUMNS = 4;
const ROWS = 2;
const STRIDE = COLUMNS + 1;
const indices = Uint16Array.from(Array.from({ length: COLUMNS * ROWS }, (_, cell) => {
    const top = cell + Math.floor(cell / COLUMNS);
    const bottom = top + STRIDE;
    return [top, bottom + 1, bottom, top, top + 1, bottom + 1];
}).flat());
const world = new Vec3();

const assembler = {
    createData(sprite: ClassicHoldBand) {
        const data = sprite.requestRenderData();
        data.dataLength = STRIDE * (ROWS + 1);
        data.resize(data.dataLength, indices.length);
        data.chunk.setIndexBuffer(indices);
        return data;
    },
    updateUVs(sprite: ClassicHoldBand): void {
        const data = sprite.renderData;
        const frame = sprite.spriteFrame;
        if (!data || !frame) return;
        const { x, y, width, height } = frame.rect;
        const texture = frame.texture;
        for (let vertex = 0; vertex < data.dataLength; ++vertex) {
            const offset = vertex * data.floatStride + 3;
            const column = (vertex % STRIDE) / COLUMNS;
            data.chunk.vb[offset] = (x + 0.5 + (width - 1) * column) / texture.width;
            data.chunk.vb[offset + 1] = (y + 0.5 + (height - 1) * column) / texture.height;
        }
    },
    updateRenderData(sprite: ClassicHoldBand): void {
        const data = sprite.renderData!;
        const { tail, head, horizontal } = sprite.pose!;
        const { width, height } = CLASSIC_PLAY_SPACE;
        for (let row = 0; row <= ROWS; ++row) {
            const t = row / ROWS;
            const y = tail.y + (head.y - tail.y) * t;
            const x = tail.x + (head.x - tail.x) * t;
            const span = tail.width + (head.width - tail.width) * t;
            for (let column = 0; column <= COLUMNS; ++column) {
                const vertex = data.data[row * STRIDE + column];
                const across = (column / COLUMNS - 0.5) * span;
                vertex.x = x + (horizontal ? 0 : across) - width / 2;
                vertex.y = height / 2 - y - (horizontal ? across : 0);
            }
        }
        this.updateUVs(sprite);
        data.updateRenderData(sprite, sprite.spriteFrame!);
    },
    updateColor(sprite: ClassicHoldBand): void {
        const data = sprite.renderData!;
        const { r, g, b, a } = sprite.color;
        const rgba = [r / 255, g / 255, b / 255, a / 255];
        for (let vertex = 0; vertex < data.dataLength; ++vertex) {
            data.chunk.vb.set(rgba, vertex * data.floatStride + 5);
        }
    },
    fillBuffers(sprite: ClassicHoldBand): void {
        const data = sprite.renderData!;
        const { chunk } = data;
        const matrix = sprite.node.worldMatrix;
        for (let vertex = 0; vertex < data.dataLength; ++vertex) {
            const { x, y } = data.data[vertex];
            Vec3.transformMat4(world, world.set(x, y, 0), matrix);
            const offset = vertex * data.floatStride;
            chunk.vb[offset] = world.x;
            chunk.vb[offset + 1] = world.y;
            chunk.vb[offset + 2] = world.z;
        }
        const buffer = chunk.meshBuffer;
        for (const index of indices) buffer.iData[buffer.indexOffset++] = chunk.vertexOffset + index;
    },
};

@_decorator.ccclass('Rm64ClassicHoldBand')
export class ClassicHoldBand extends Sprite {
    pose?: ClassicHoldPose;
    setPose(pose: ClassicHoldPose): void {
        this.pose = pose;
        this.markForUpdateRenderData();
    }

    protected _flushAssembler(): void {
        this._assembler = assembler as IAssembler;
        if (!this.renderData) {
            const data = this._renderData = assembler.createData(this);
            data.material = this.getRenderMaterial(0)!;
            this._updateColor();
        }
        this.markForUpdateRenderData();
    }
}
