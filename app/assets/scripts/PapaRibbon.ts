import { _decorator, Sprite, Vec3 } from 'cc';
import type { IAssembler } from 'cc';

type Vertex = readonly [x: number, y: number, u: number, v: number];

function trimAtV(polygon: readonly Vertex[], cut: number, keepAbove: boolean): Vertex[] {
    const result: Vertex[] = [];
    for (let index=0; index<polygon.length; index++) {
        const a=polygon[index];
        const b=polygon[(index+1)%polygon.length];
        const insideA=keepAbove ? a[3]>=cut : a[3]<=cut;
        const insideB=keepAbove ? b[3]>=cut : b[3]<=cut;
        if (insideA) result.push(a);
        if (insideA!==insideB) {
            const t=(cut-a[3])/(b[3]-a[3]);
            result.push([a[0]+(b[0]-a[0])*t,a[1]+(b[1]-a[1])*t,a[2]+(b[2]-a[2])*t,cut]);
        }
    }
    return result;
}

/** Repeat the path V inside the atlas crop, including negative slide-overlay offsets. */
function repeatV(vertices: readonly number[]): readonly number[] {
    if (vertices.every((v,index)=>index%4!==3||(v>=0&&v<=1))) return vertices;
    const output: number[]=[];
    const write=(v: Vertex,origin: number)=>output.push(v[0],v[1],v[2],v[3]-origin);
    for (let offset=0; offset<vertices.length; offset+=12) {
        const triangle: Vertex[]=[];
        for (let i=offset;i<offset+12;i+=4) triangle.push([vertices[i],vertices[i+1],vertices[i+2],vertices[i+3]]);
        const [a,b,c]=triangle;
        const first=Math.floor(Math.min(a[3],b[3],c[3]));
        const last=Math.max(first,Math.ceil(Math.max(a[3],b[3],c[3]))-1);
        if (first===last) {
            write(a,first);
            write(b,first);
            write(c,first);
            continue;
        }
        for (let tile=first;tile<=last;tile++) {
            const polygon=trimAtV(trimAtV(triangle,tile,true),tile+1,false);
            for (let vertex=1;vertex+1<polygon.length;vertex++) {
                write(polygon[0],tile);
                write(polygon[vertex],tile);
                write(polygon[vertex+1],tile);
            }
        }
    }
    return output;
}

const world = new Vec3();
const assembler = {
    createData(sprite: PapaRibbon) {
        const data = sprite.requestRenderData();
        data.resize(0, 0);
        return data;
    },

    updateRenderData(sprite: PapaRibbon): void {
        const frame = sprite.spriteFrame!;
        const data = sprite.renderData!;
        const vertices = sprite.vertices;
        const count = vertices.length / 4;
        if (data.dataLength !== count) {
            data.dataLength = count;
            data.resize(count, count);
            data.chunk.setIndexBuffer(Uint16Array.from({ length: count }, (_, i) => i));
        }
        const { x, y, width, height } = frame.rect;
        for (let index = 0; index < count; index++) {
            const base = index * 4;
            const vertex = data.data[index];
            vertex.x = vertices[base] - 480;
            vertex.y = 320 - vertices[base + 1];
            const minmax = (v: number) => Math.max(0, Math.min(1, v));
            const offset = index * data.floatStride + 3;
            data.chunk.vb[offset] = (x + 0.5 + (width - 1) * minmax(vertices[base + 2])) / frame.texture.width;
            data.chunk.vb[offset+1] = (y + 0.5 + (height - 1) * minmax(vertices[base + 3])) / frame.texture.height;
        }
        data.updateRenderData(sprite, frame);
        this.updateColor(sprite);
    },

    updateColor(sprite: PapaRibbon): void {
        const data = sprite.renderData!;
        const { r, g, b, a } = sprite.color;
        const color = [r / 255, g / 255, b / 255, a / 255];
        for (let index = 0; index < data.dataLength; index++) {
            data.chunk.vb.set(color, index * data.floatStride + 5);
        }
    },

    fillBuffers(sprite: PapaRibbon): void {
        const data = sprite.renderData!;
        const { chunk } = data;
        const matrix = sprite.node.worldMatrix;
        for (let index = 0; index < data.dataLength; index++) {
            const { x, y } = data.data[index];
            Vec3.transformMat4(world, world.set(x, y, 0), matrix);
            const offset = index * data.floatStride;
            chunk.vb[offset] = world.x;
            chunk.vb[offset + 1] = world.y;
            chunk.vb[offset + 2] = world.z;
        }
        const buffer = chunk.meshBuffer;
        for (let index = 0; index < data.dataLength; index++) {
            buffer.iData[buffer.indexOffset++] = chunk.vertexOffset + index;
        }
    },
};

/** Textured PaPa mesh in the same coordinate space as the note sprites. */
@_decorator.ccclass('Rm64PapaRibbon')
export class PapaRibbon extends Sprite {
    vertices: readonly number[] = [];

    setVertices(vertices: readonly number[], repeat: boolean): void {
        this.vertices = repeat ? repeatV(vertices) : vertices;
        this.markForUpdateRenderData();
    }

    protected _flushAssembler(): void {
        this._useVertexOpacity = true;
        this._assembler = assembler as IAssembler;
        if (!this.renderData) {
            const data = this._renderData = assembler.createData(this);
            data.material = this.getRenderMaterial(0)!;
        }
        this.markForUpdateRenderData();
    }
}
