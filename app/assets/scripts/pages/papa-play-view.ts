import { Color, Label, Node, Sprite, UITransform } from 'cc';
import { PapaRibbon } from '../PapaRibbon';
import { PapaEffects } from '../PapaEffects';
import type { Chart, Feedback, Frame, Mesh, PapaPort, Placement } from './papa-port';
import type { PapaPage } from './papa-page';

const FEEDBACK_FRAMES = [50, 54, 51, 53] as const;
const LINK_FRAMES = [17, 122, 119, 120] as const;
const LINK_UV = [0,0, 0,1, 1,0, 0,1, 1,1, 1,0] as const;

type FeedbackActor = { grade: Feedback; at: number; label: Sprite; digits: Sprite[] };
type NoteActors = { root: Node; head?: Sprite; marker?: Sprite; arrow?: Sprite; outer?: Sprite;
    body?: PapaRibbon; secondary?: PapaRibbon; link?: PapaRibbon };

/** Render nodes and feedback live for one game board, including its pause overlay. */
export class PapaPlayView {
    private readonly noteLayer: Node;
    private readonly noteSprites = new Map<number, NoteActors>();
    private readonly feedbackLayer: Node;
    private readonly feedbackSprites = new Map<number, FeedbackActor>();
    private readonly hud: Label;
    private readonly lifeCells: Sprite[];
    private readonly starCells: Sprite[];
    private readonly middle: Label;
    private readonly effects: PapaEffects;

    constructor(private readonly ui: PapaPage, private readonly port: PapaPort, selected: Chart,
        onPause: () => void) {
        const screen = this.ui.surfaceViewport().canvas;
        this.ui.coverRect(this.ui.page,selected.cover,[0,0,960,640],'PapaGameplayCover',screen.width/screen.height);
        this.noteLayer = this.ui.child(this.ui.page,'PapaNoteHeads',0,0,960,640);
        this.feedbackLayer = this.ui.child(this.ui.page,'PapaFeedback',0,0,960,640);
        const layout = this.ui.layout;
        const page = 'PaPaGaming';
        layout.picture(this.ui.page, page, 'TopBG');
        this.lifeCells = Array.from({ length: 23 }, (_, i) => layout.picture(this.ui.page, page, `PicLife${i}`));
        this.starCells = Array.from({ length: 5 }, (_, i) => layout.picture(this.ui.page, page, `PicStar${i}`));
        this.hud = layout.caption(this.ui.page, 'Score', [760, 12, 109, 53], '0', 33);
        this.hud.color = new Color(255, 208, 113);
        this.middle = this.ui.label(this.ui.page, '', 0, 0, 640, 72);
        layout.button(this.ui.page, page, 'BtnPause', onPause, 'PaPaGaming:49');
        const starCenters = this.starCells.map((_, i) => {
            const [x, y, w, h] = layout.rect(page, `PicStar${i}`);
            return [x + w / 2, y + h / 2] as const;
        });
        this.effects = new PapaEffects(this.ui.effectArt, this.feedbackLayer, this.ui.page, starCenters);
    }

    start(frame: Frame): void {
        this.effects.setStars(frame.hud.stars, frame.hud.starPoints, false);
    }

    advance(ms: number): void { this.effects.advance(ms); }

    accept(frame: Frame): void {
        this.effects.setStars(frame.hud.stars, frame.hud.starPoints, true);
        if (frame.notice !== undefined) this.effects.setNotice(frame.notice === 1);
        if (frame.updated) for (const feedback of frame.feedback) {
            this.effects.hit(feedback, frame.stage);
            this.showFeedback(feedback, frame.stage - frame.offsetMs);
        }
        this.middle.string = frame.countdown >= 0 && !frame.withdraw ?
            String(frame.countdown + 1) : '';
    }

    paint(f: Frame): void {
        const hp = f.hud.capacity > 0 ? f.hud.life / f.hud.capacity : 0;
        this.hud.string = String(f.hud.score);
        this.lifeCells.forEach((cell, i) => { cell.node.active = i < Math.floor(hp * this.lifeCells.length); });
        this.starCells.forEach((cell, i) => this.ui.layout.setPicture(cell, i < f.hud.stars ? 'PaPaGaming:46' : 'PaPaGaming:47'));
        const active = new Set<number>();
        for (const note of this.port.notes(f)) {
            active.add(note.id);
            let actor = this.noteSprites.get(note.id);
            if (!actor) {
                actor = { root: this.ui.child(this.noteLayer,`PapaNote:${note.id}`,0,0,960,640) };
                this.noteSprites.set(note.id,actor);
            }
            this.mesh(actor,'body',note.body,1);
            this.mesh(actor,'secondary',note.secondary,2);
            this.actorSprite(actor,'head',note.head);
            this.actorSprite(actor,'marker',note.approach);
            this.actorSprite(actor,'arrow',note.arrow);
            this.actorSprite(actor,'outer',note.outer);
            if (note.link && note.link.alpha > 0) {
                const { x,y,scale,alpha,vertices } = note.link;
                const projected: number[]=[];
                for (let i=0;i<vertices.length;i+=2) {
                    // The core link mesh has already converted its offsets to screen axes.
                    projected.push(x+vertices[i]*scale,y+vertices[i+1]*scale,LINK_UV[i],LINK_UV[i+1]);
                }
                this.mesh(actor,'link',{mode:66,frame:LINK_FRAMES[note.kind-1],vertices:projected},0,alpha);
            } else this.mesh(actor,'link',undefined,0);
        }
        for (const [id,actor] of this.noteSprites) {
            if (active.has(id)) continue;
            actor.root.removeFromParent();
            actor.root.destroy();
            this.noteSprites.delete(id);
        }
        // Paused delay edits shift stage and offset together. They must not age a hit.
        this.paintFeedback(f.stage - f.offsetMs);
        this.effects.paint(f.stage);
    }

    private spriteKey({mode,frame}: {mode: number; frame: number}): string {
        if (mode === 66) return `PaPaGaming:${frame}`;
        if (mode === 67) return `PaPaGamingTail:${frame}`;
        throw new Error(`未知的星动图集 ${mode}`);
    }

    private mesh(note: NoteActors, layer: 'body'|'secondary'|'link', shape: Mesh | undefined,
        index: number, alpha = 255): void {
        let sprite = note[layer];
        if (!shape?.vertices.length) {
            if (sprite) sprite.node.active=false;
            return;
        }
        if (!sprite) {
            sprite=this.ui.child(note.root,`Papa${layer}`,0,0,960,640).addComponent(PapaRibbon);
            sprite.node.setSiblingIndex(index);
            note[layer]=sprite;
        }
        sprite.node.active=true;
        sprite.color=new Color(255,255,255,alpha);
        this.ui.source.setPicture(sprite,this.spriteKey(shape));
        sprite.setVertices(shape.vertices,shape.mode===67);
    }

    private actorSprite(note: NoteActors, part: 'head'|'marker'|'arrow'|'outer', pose: Placement | undefined): void {
        if (!pose) {
            const actor=note[part];
            if (actor) actor.node.active=false;
            return;
        }
        const key=this.spriteKey(pose);
        const sprite=note[part] ?? (note[part]=this.ui.source.sprite(note.root,`Papa${part}`,[0,0,1,1],key));
        sprite.node.active=pose.alpha>0;
        this.ui.source.setPicture(sprite,key);
        const {rotation,pivotX,pivotY}=pose;
        const radians=rotation*Math.PI/180;
        const dx=pose.x-pivotX,dy=pose.y-pivotY;
        const x=pivotX+Math.cos(radians)*dx-Math.sin(radians)*dy;
        const y=pivotY+Math.sin(radians)*dx+Math.cos(radians)*dy;
        this.placeSprite(sprite,x,y,pose.scale,pose.alpha);
        sprite.node.angle=-rotation;
    }

    private placeSprite(sprite: Sprite, x: number, y: number, scale: number, alpha: number): void {
        const {width,height}=sprite.spriteFrame!.rect;
        sprite.node.setPosition(x-480,320-y);
        sprite.node.getComponent(UITransform)!.setContentSize(width*scale,height*scale);
        sprite.color=new Color(255,255,255,alpha);
    }

    private showFeedback(grade: Feedback, stage: number): void {
        const key=`PaPaGaming:${FEEDBACK_FRAMES[grade.grade]}`;
        const previous=this.feedbackSprites.get(grade.noteId);
        const label=previous?.label ?? this.ui.source.sprite(this.feedbackLayer,`PapaGrade:${grade.noteId}`,[0,0,1,1],key);
        this.ui.source.setPicture(label,key);
        const digits=previous?.digits ?? [];
        const combo=grade.grade < 3 ? String(grade.comboBefore+1).slice(-4) : '';
        for (let index=0; index<combo.length; index++) {
            const image=`PaPaGaming:${(grade.grade===2 ? 19 : 29)+Number(combo[index])}`;
            if (!digits[index]) digits[index]=this.ui.source.sprite(this.feedbackLayer,
                `PapaCombo:${grade.noteId}:${index}`,[0,0,1,1],image);
            this.ui.source.setPicture(digits[index],image);
        }
        digits.forEach((sprite,index)=>{sprite.node.active=index<combo.length;});
        this.feedbackSprites.set(grade.noteId,{grade,label,digits,at:stage});
    }

    private paintFeedback(stage: number): void {
        for (const [id,{grade,label,digits,at}] of this.feedbackSprites) {
            const age=stage-at;
            if (age>600) {
                for (const sprite of [label,...digits]) {
                    sprite.node.removeFromParent();
                    sprite.node.destroy();
                }
                this.feedbackSprites.delete(id);
                continue;
            }
            const scale=.9*Math.sin(Math.min(350,Math.max(0,age))*Math.PI/700);
            const alpha=age<350?255:Math.floor((600-age)*255/250);
            const height=label.spriteFrame!.rect.height*scale;
            const count=digits.filter(sprite=>sprite.node.active).length;
            // Keep the pair centered above the hit. Both sprites use center anchors.
            const digitHeight=59*scale, gap=6*scale;
            const total=height+(count ? gap+digitHeight : 0);
            const top=Math.max(0,grade.y-80-total/2);
            this.placeSprite(label,grade.x,top+height/2,scale,alpha);
            for (let i=0;i<count;i++) {
                const width=54*scale;
                const x=Math.trunc(grade.x-(count%2?width/2:0)+(i-Math.floor(count/2))*width);
                this.placeSprite(digits[i],x+width/2,top+height+gap+digitHeight/2,scale,alpha);
            }
        }
    }
}
