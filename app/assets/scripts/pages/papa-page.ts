import {
    assetManager, Button, Color, Graphics, ImageAsset, isValid, Label, Layers, Node,
    Rect, Sprite, SpriteFrame, Texture2D, UITransform, view,
} from 'cc';
import type { OriginalPage, RectData } from '../OriginalPage';
import { createViewport, NO_INSETS } from '../../shell/ShellLayout';
import type { Viewport } from '../../shell/ShellLayout';
import type { ClassicEntryView } from './classic-entry-view';
import type { ClassicEffectsArt, ClassicMotionLayout } from './classic-effects';
import type { Chart, PapaPort } from './papa-port';

export const GOLD = new Color(255, 215, 144);

/** One canvas and one set of atlas resources per PaPa scene. */
export class PapaPage {
    page!: Node;
    layout!: OriginalPage;
    source!: OriginalPage;
    levelArt!: OriginalPage;
    effectArt!: ClassicEffectsArt<ClassicMotionLayout>;
    entry?: ClassicEntryView;
    menuExtra = 0;
    private menuHome: RectData = [0, 0, 86, 89];
    menuHeader: RectData = [0, 0, 960, 96];
    backAction?: () => void;

    constructor(readonly node: Node, private readonly viewport?: () => Viewport) {}

    back(): boolean {
        if (!this.backAction) return false;
        this.backAction();
        return true;
    }

    dispose(): void {
        this.layout?.close();
        this.source?.close();
        this.levelArt?.close();
        this.effectArt?.dispose();
        this.entry?.dispose();
        this.entry = undefined;
    }

    recordPage(chart: Chart, port: PapaPort, back: () => void): void {
        this.reset('',back);
        this.header('本机成绩',back);
        const source = 'PaPaRank', art = this.source;
        const pane = art.control(source,'pnlWindow');
        const panel=this.slice(art.picture(this.page,source,'pnlWindow'),[27,28,28,29]);
        panel.node.setPosition(panel.node.position.x,panel.node.position.y-62);
        art.caption(this.page,'PapaRankSong',[pane.rect[0]+32,156,pane.rect[2]-64,70],chart.title,36).color=GOLD;
        try {
            const { history } = port.detail(chart.id);
            art.caption(this.page,'PapaRecordCount',[166,262,628,54],`本机游玩 ${history.runs} 次`,28);
            art.caption(this.page,'PapaRecordBest',[166,334,628,65],
                history.best === null ? '暂无完曲成绩' : `最高 ${history.best} 分`,33).color=GOLD;
        } catch (error) {
            art.caption(this.page,'PapaRecordError',[150,265,660,60],String(error),22);
        }
        console.info('[RM64_PAPA_PAGE] records');
    }

    failure(error: unknown, back: () => void): void {
        this.reset('', back);
        if (this.source) this.header('星动加载失败',back);
        this.label(this.page, String(error), 0, 0, 900, 21);
        this.textButton(this.page,'PapaErrorBack',[290,410,380,58],'返回',back);
        console.error('[RM64_PAPA_ERROR]', error);
    }

    reset(title: string, backAction?: () => void, gameplay = false): void {
        if (this.page) {
            this.page.removeFromParent();
            this.page.destroy();
        }
        this.entry?.hide();
        this.backAction = backAction;
        this.page = this.child(this.node, 'PaPa', 0, 0, 960, 640);
        if (gameplay) {
            // Native touch fills the surface and projects each axis to PaPa's 960×640 board.
            this.page.setScale(view.getScaleX() / view.getScaleY(), 1, 1);
            this.panel(this.page, 960, 640, new Color(18, 25, 39));
        } else {
            const {canvas,safe,profile} = this.surfaceViewport();
            const scale = Math.min(safe.width/960,safe.height/640);
            const centerX=safe.x+safe.width/2,centerY=safe.y+safe.height/2;
            this.page.setScale(scale,scale,1);
            this.page.setPosition(centerX-canvas.width/2,canvas.height/2-centerY);
            this.menuExtra = profile==='phone' ? Math.max(0,safe.width/scale-960) : 0;
            this.menuHome = [480 + (safe.x-centerX)/scale,320 + (safe.y-centerY)/scale,86,89];
            this.menuHeader = [480-centerX/scale,320-centerY/scale,canvas.width/scale,safe.y/scale+96];
            const cover = Math.max(canvas.width/(960*scale),canvas.height/(640*scale));
            const bounds:RectData=[480+(canvas.width/2-centerX)/scale-480*cover,
                320+(canvas.height/2-centerY)/scale-320*cover,960*cover,640*cover];
            if (this.source) this.source.sprite(this.page,'PapaBackground',bounds,'NewCommon_2:2');
            else this.panel(this.page,960,640,new Color(18,25,39));
        }
        if (title) this.label(this.page, title, 0, 229, 880, 55);
    }

    surfaceViewport(): Viewport {
        const frame = view.getFrameSize();
        const viewport = this.viewport?.() ?? createViewport(frame.width,frame.height,NO_INSETS);
        const surface = (r: Viewport['safe']) => ({x:r.x*.8,y:r.y*.8,width:r.width*.8,height:r.height*.8});
        return {...viewport,scale:viewport.scale/.8,canvas:surface(viewport.canvas),safe:surface(viewport.safe)};
    }

    header(title: string, back: () => void): void {
        const art=this.source;
        art.sprite(this.page,'PapaTopBar',this.menuHeader,'NewCommon_4:27');
        this.atlasButton(art,this.page,'PapaHome',this.menuHome,'NewCommon_4:25',back,'NewCommon_4:24');
        for (const [x,w,frame] of [[365,38,0],[403,154,1],[557,37,2]]) {
            art.sprite(this.page,`PapaTitlePlate:${frame}`,[x,15,w,40],`RoleMainUI:${frame}`);
        }
        art.caption(this.page,'PapaHeading',[390,16,180,34],title,26).isBold=true;
    }

    atlasButton(art: OriginalPage, parent: Node, name: string, rect: RectData, image: string,
        action: () => void, pressed?: string): Sprite {
        const sprite=art.sprite(parent,name,rect,image);
        const button=sprite.node.addComponent(Button);
        button.transition=Button.Transition.NONE;
        if (pressed && pressed!==image) {
            const set=(key:string) => {
                const {insetLeft,insetTop,insetRight,insetBottom}=sprite.spriteFrame!;
                art.setPicture(sprite,key);
                if (sprite.type===Sprite.Type.SLICED) this.slice(sprite,[insetLeft,insetTop,insetRight,insetBottom]);
            };
            sprite.node.on(Node.EventType.TOUCH_START,()=>set(pressed));
            sprite.node.on(Node.EventType.TOUCH_CANCEL,()=>set(image));
            sprite.node.on(Node.EventType.TOUCH_END,()=>set(image));
        }
        sprite.node.on(Button.EventType.CLICK,action);
        return sprite;
    }

    slice(sprite: Sprite, [left,top,right,bottom]: RectData): Sprite {
        sprite.type=Sprite.Type.SLICED;
        const frame=sprite.spriteFrame!;
        frame.insetLeft=left;
        frame.insetTop=top;
        frame.insetRight=right;
        frame.insetBottom=bottom;
        return sprite;
    }

    textButton(parent: Node,name: string,rect: RectData,text: string,action: () => void): void {
        this.atlasButton(this.source,parent,name,rect,'NewCommon_2:7',action);
        this.source.caption(parent,name+'Label',rect,text,24);
    }

    child(parent: Node, name: string, x: number, y: number, w: number, h: number): Node {
        const node = new Node(name);
        node.layer = Layers.Enum.UI_2D;
        parent.addChild(node);
        node.setPosition(x, y);
        node.addComponent(UITransform).setContentSize(w, h);
        return node;
    }

    panel(node: Node, w: number, h: number, fill: Color): void {
        const g = node.addComponent(Graphics);
        g.fillColor = fill;
        g.rect(-w / 2, -h / 2, w, h);
        g.fill();
    }

    label(parent: Node, text: string, x: number, y: number, w: number, size: number): Label {
        const l = this.child(parent, text || 'Text', x, y, w, size + 20).addComponent(Label);
        l.string = text;
        l.fontFamily = 'sans-serif';
        l.fontSize = size;
        l.lineHeight = size + 8;
        l.horizontalAlign = Label.HorizontalAlign.CENTER;
        l.verticalAlign = Label.VerticalAlign.CENTER;
        l.color = new Color(235, 244, 255);
        return l;
    }

    coverRect(parent: Node, path: string | undefined, rect: RectData, name: string,
        aspect = rect[2] / rect[3]): void {
        if (!path) return;
        const node = this.source.box(parent,name,rect);
        assetManager.loadRemote<ImageAsset>(path, { cacheAsset: false }, (error, image) => {
            if (error) {
                console.warn('[RM64_PAPA_COVER_LOAD]', error.message);
                return;
            }
            if (!isValid(node,true) || !node.activeInHierarchy) return;
            const texture = new Texture2D();
            texture.image = image;
            const frame = new SpriteFrame();
            const width=Math.min(image.width,image.height*aspect),height=Math.min(image.height,image.width/aspect);
            frame.reset({texture,rect:new Rect((image.width-width)/2,(image.height-height)/2,width,height)});
            const sprite = node.addComponent(Sprite);
            sprite.sizeMode = Sprite.SizeMode.CUSTOM;
            sprite.spriteFrame = frame;
            node.once(Node.EventType.NODE_DESTROYED, () => {
                frame.destroy();
                texture.destroy();
            });
            console.info('[RM64_PAPA_COVER_READY]');
        });
    }

}
