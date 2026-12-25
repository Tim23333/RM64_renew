import { BlockInputEvents, Button, Color, Graphics, Node } from 'cc';
import type { Sprite } from 'cc';
import type { Viewport } from '../../shell/ShellLayout';
import { OriginalPage } from '../OriginalPage';

interface PauseActions {
    readonly canResume?: boolean;
    readonly resume: () => void;
    readonly restart?: () => void;
    readonly leaveLabel?: string;
    readonly leave: () => void;
    readonly delay?: { readonly valueMs: number; readonly error?: string; readonly set: (valueMs: number) => void };
}

/** G09 presentation. paused must reflect the native receipt, not the pause request. */
export class ClassicPauseView {
    private art?: OriginalPage;
    private root?: Node;
    private countdownSprite?: Sprite;
    private countdownBeat = 0;
    private disposed = false;

    async load(): Promise<void> {
        if (this.disposed) throw new Error('ClassicPauseView is disposed');
        if (this.art) return;
        const art = await OriginalPage.open('classic-pause');
        if (this.disposed || this.art) art.close();
        else this.art = art;
    }

    mount(parent: Node, viewport: Viewport, paused: boolean, actions: PauseActions): void {
        if (!this.art || this.disposed) throw new Error('ClassicPauseView.load() must complete before mount');
        this.hide();
        const art = this.art;
        const { canvas } = viewport;
        const [root, stage] = this.mountOverlay(parent, viewport, 'ClassicPauseOverlay', 'GamePause');
        const shade = root.addComponent(Graphics);
        shade.fillColor = new Color(0, 0, 0, 160);
        shade.rect(-canvas.width / 2, -canvas.height / 2, canvas.width, canvas.height);
        shade.fill();
        for (const name of ['Picture11', 'Picture3', 'Picture4', 'Picture5', 'Picture6', 'Picture7',
            'Picture8', 'Picture9', 'Picture10', 'Picture1', 'Picture2', 'PictureOffsetBG']) {
            art.picture(stage, 'GamePause', name);
        }
        const caption = (name: string, value: string) => {
            const label = art.text(stage, 'GamePause', name, value);
            label.isBold = true;
            return label;
        };
        caption('LabelTitle', '延迟调整');
        const delay = actions.delay;
        caption('LabelOffset', delay ? `${delay.valueMs}ms` : '—');
        const tip = caption('LabelTip', !paused ? '正在暂停…' :
            delay?.error || '+10ms表示note延时下落10ms');
        tip.color = new Color(190, 190, 190);

        const buttons: Button[] = [];
        let submitted = false;
        const rows = [
            ['Button1', 'Label1', '继续游戏', actions.resume],
            ['Button3', 'Label2', '重新开始', actions.restart],
            ['Button2', 'Label3', actions.leaveLabel ?? '重新选曲', actions.leave],
        ] as const;
        for (const [index, [name, labelName, title, action]] of rows.entries()) {
            if (!action) continue;
            const ref = art.control('GamePause', name);
            const sprite = art.picture(stage, 'GamePause', name);
            const button = sprite.node.addComponent(Button);
            button.transition = Button.Transition.NONE;
            button.interactable = index === 0 ? actions.canResume ?? paused : paused;
            buttons.push(button);
            sprite.color = button.interactable ? Color.WHITE : new Color(130, 130, 130);
            sprite.node.on(Node.EventType.TOUCH_START, () => {
                if (button.interactable) art.setPicture(sprite, ref.pressed!);
            });
            const restore = () => art.setPicture(sprite, ref.image!);
            sprite.node.on(Node.EventType.TOUCH_CANCEL, restore);
            sprite.node.on(Node.EventType.TOUCH_END, restore);
            sprite.node.on(Button.EventType.CLICK, () => {
                if (this.root !== root || !button.interactable || submitted) return;
                submitted = true;
                for (const item of buttons) item.interactable = false;
                tip.string = '正在处理…';
                action();
            });
            caption(labelName, title);
        }
        for (const [name, picture, delta] of [['ButtonDown', 'Picture14', -10], ['ButtonUp', 'Picture13', 10]] as const) {
            const control = art.control('GamePause', name);
            const normal = art.control('GamePause', picture).image!;
            const sprite = art.sprite(stage, name, control.rect, normal);
            const button = sprite.node.addComponent(Button);
            button.transition = Button.Transition.NONE;
            const next = delay && delay.valueMs + delta;
            button.interactable = paused && next !== undefined && next >= -200 && next <= 200;
            buttons.push(button);
            sprite.color = button.interactable ? Color.WHITE : new Color(110, 110, 110);
            sprite.node.on(Node.EventType.TOUCH_START, () => {
                if (button.interactable) art.setPicture(sprite, control.pressed!);
            });
            const restore = () => art.setPicture(sprite, normal);
            sprite.node.on(Node.EventType.TOUCH_END, restore);
            sprite.node.on(Node.EventType.TOUCH_CANCEL, restore);
            sprite.node.on(Button.EventType.CLICK, () => {
                if (this.root === root && !submitted && button.interactable) delay!.set(next!);
            });
        }
        // Original retry marker is decorative; the caller owns all round side effects.
        if (actions.restart) art.picture(stage, 'GamePause', 'Picture12');
    }

    mountResumeCountdown(parent: Node, viewport: Viewport): void {
        this.hide();
        const [, stage] = this.mountOverlay(parent, viewport, 'ClassicResumeCountdown', 'PauseCountdown');
        const art = this.art!;
        const control = art.control('PauseCountdown', '3');
        this.countdownSprite = art.sprite(stage, 'ClassicResumeDigit', control.rect, control.image!);
        this.countdownBeat = 3;
    }

    paintResumeCountdown(remainingMs: number): void {
        const beat = Math.ceil(remainingMs / 1000);
        this.countdownSprite!.node.active = beat > 0;
        if (beat <= 0) return;
        if (beat === this.countdownBeat) return;
        const art = this.art!;
        art.setPicture(this.countdownSprite!, art.control('PauseCountdown', String(beat)).image!);
        this.countdownBeat = beat;
    }

    private mountOverlay(parent: Node, { canvas, safe }: Viewport, name: string, stageName: string): [Node, Node] {
        if (!this.art || this.disposed) throw new Error('ClassicPauseView.load() must complete before mount');
        // The overlay consumes touches across the full canvas, including both gutters.
        const root = this.art.box(parent, name,
            [480 - canvas.width / 2, 320 - canvas.height / 2, canvas.width, canvas.height]);
        this.root = root;
        root.addComponent(BlockInputEvents);
        const stage = this.art.box(root, stageName, [0, 0, 960, 640]);
        const scale = Math.min(safe.width / 960, safe.height / 640);
        stage.setScale(scale, scale);
        stage.setPosition(safe.x + safe.width / 2 - canvas.width / 2,
            canvas.height / 2 - safe.y - safe.height / 2);
        return [root, stage];
    }

    hide(): void {
        if (!this.root) return;
        this.countdownSprite = undefined;
        this.root.removeFromParent();
        this.root.destroy();
        this.root = undefined;
    }

    dispose(): void {
        this.disposed = true;
        this.hide();
        this.art?.close();
        this.art = undefined;
    }
}
