import { Color, Label, Node } from 'cc';
import type { RectData } from '../OriginalPage';
import type { PapaPage } from './papa-page';

export class PapaPause {
    private pausePage!: Node;
    private offsetLabel!: Label;
    private offsetError!: Label;

    constructor(private readonly ui: PapaPage, private offsetMs: number,
        private readonly control: (action: 'resume' | 'quit') => void,
        private readonly restart: () => void, private readonly adjust: (delta: -10 | 10) => number) {}

    dismiss(): void {
        this.pausePage.removeFromParent();
        this.pausePage.destroy();
    }

    show(): void {
        const layout = this.ui.layout;
        const page = 'PaPaGamePause';
        const node = layout.shade(this.ui.node, new Color(0, 0, 0, 135));
        node.setScale(this.ui.page.scale);
        this.pausePage = node;
        for (const i of [11, 3, 4, 5, 6, 7, 8, 9, 10, 1, 2]) layout.picture(node, page, `Picture${i}`);
        layout.button(node, page, 'Button1', () => this.control('resume'), 'NewCommon_1:0');
        layout.button(node, page, 'Button3', () => this.restart(), 'NewCommon_1:0');
        layout.button(node, page, 'Button2', () => this.control('quit'), 'NewCommon_1:0');
        for (const name of ['Label1', 'Label2', 'Label3']) layout.text(node, page, name);
        layout.picture(node, page, 'Picture12');
        this.delayWindow(node);
        console.info('[RM64_PAPA_PAGE] pause');
    }

    private delayWindow(node: Node): void {
        const art=this.ui.source;
        this.ui.panel(art.box(node,'PapaOldFooterMask',[329,488,314,43]),314,43,new Color(24,18,19));
        for (const [name,key,rect] of [
            ['PapaDelayCenter','PauseCoverBody',[350,470,272,121]],
            ['PapaDelayLeft','PauseCoverLeft',[331,470,19,121]],
            ['PapaDelayRight','PauseCoverBody',[622,470,18,121]],
        ] as [string,string,RectData][]) art.sprite(node,name,rect,key);
        art.sprite(node,'PapaOffsetValueBackground',[360,505,75,23],'PauseDelayBackground');
        this.ui.atlasButton(art,node,'PapaOffsetUp',[440,465,108,73],'PauseDelayPlus',
            ()=>this.adjustOffset(10),'PauseDelayPlusPressed');
        this.ui.atlasButton(art,node,'PapaOffsetDown',[520,465,108,73],'PauseDelayMinus',
            ()=>this.adjustOffset(-10),'PauseDelayMinusPressed');
        art.caption(node,'PapaOffsetTitle',[340,470,114,30],'延迟调整',18).isBold=true;
        this.offsetLabel=art.caption(node,'PapaOffset',[355,502,80,30],this.offsetText(),18);
        this.offsetLabel.isBold=true;
        this.offsetLabel.color=new Color(255,130,0);
        this.offsetError=art.caption(node,'PapaOffsetError',[335,538,300,30],'调整延迟，使音符与音乐同步',18);
        this.offsetError.color=new Color(130,130,130);
        for (const [name,key,rect] of [
            ['PapaDelayFooter','PauseFooter',[329,568,314,43]],
            ['PapaDelayFooterTop','PauseFooterTop',[349,591,274,18]],
            ['PapaDelayFooterLeft','PauseFooterLeft',[332,591,18,18]],
            ['PapaDelayFooterRight','PauseFooterRight',[622,591,18,18]],
        ] as [string,string,RectData][]) art.sprite(node,name,rect,key);
    }

    private offsetText(): string {
        const value=this.offsetMs;
        return `${value>=0?'+':''}${value}ms`;
    }

    private adjustOffset(delta: -10|10): void {
        try {
            this.offsetMs = this.adjust(delta);
            this.offsetLabel.string=this.offsetText();
            this.offsetError.string='调整延迟，使音符与音乐同步';
        } catch(error) {
            this.offsetError.string=String(error);
        }
    }
}
