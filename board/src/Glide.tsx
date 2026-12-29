import { Component, createRef, type ReactNode } from 'react';

const GLIDE = { duration: 380, easing: 'cubic-bezier(.22,1.1,.36,1)' };
const APPEAR = { duration: 260, easing: 'ease-out' };
/** How long an accepted task shows its check mark and slides away. */
export const LEAVE_TIME = 540;

interface Place {
  /** Where it stands in the list, without the movement. */
  top: number;
  /** Where it is seen, if it is still on its way. */
  seen: number;
  body: number;
  state: string | undefined;
}

type Before = Map<string, Place> | null;

/**
 * Its children (each with `data-glide`, a name of its own) move to where they belong after a change; they never jump.
 * `.body` in a child opens and closes in the same movement. What is on its way already goes on from where it is.
 */
export class Glide extends Component<{ still: boolean; children: ReactNode }, object, Before> {
  private list = createRef<HTMLDivElement>();
  private moves = new WeakMap<Element, Animation>();
  private bodies = new WeakMap<Element, { animation: Animation; height: number }>();

  private items = () => [...(this.list.current?.children ?? [])].filter((item): item is HTMLElement => item instanceof HTMLElement);

  override getSnapshotBeforeUpdate(): Before {
    if (this.props.still) return null;
    return new Map(this.items().map((item) => [item.dataset.glide ?? '', {
      top: item.offsetTop,
      seen: item.offsetTop + new DOMMatrixReadOnly(getComputedStyle(item).transform).m42,
      body: item.querySelector('.body')?.getBoundingClientRect().height ?? 0,
      state: item.dataset.state,
    }]));
  }

  override componentDidUpdate(_props: object, _state: object, before?: Before) {
    if (!before || this.props.still) return;
    const items = this.items();
    // First the heights, because they decide where the ones below stand.
    for (const item of items) {
      const old = before.get(item.dataset.glide ?? '');
      if (old) this.openOrClose(item, old.body);
    }
    for (const item of items) this.move(item, before.get(item.dataset.glide ?? ''));
  }

  private openOrClose(item: HTMLElement, from: number) {
    const body = item.querySelector<HTMLElement>('.body');
    if (!body) return;
    const height = 'open' in item.dataset ? (body.firstElementChild as HTMLElement).offsetHeight : 0;
    const running = this.bodies.get(body);
    if (running ? running.height === height : Math.abs(from - height) < 1) return;
    running?.animation.cancel();
    const animation = body.animate([{ height: `${from}px` }, { height: `${height}px` }], GLIDE);
    this.bodies.set(body, { animation, height });
    animation.onfinish = () => {
      this.bodies.delete(body);
      // Only now it is known whether all of it can be seen.
      if ('open' in item.dataset) item.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
    };
  }

  private move(item: HTMLElement, old: Place | undefined) {
    const { state } = item.dataset;
    const start = (frames: Keyframe[], timing: KeyframeAnimationOptions) => {
      this.moves.get(item)?.cancel();
      const animation = item.animate(frames, timing);
      this.moves.set(item, animation);
      return animation;
    };
    if (!old) {
      start([{ opacity: 0, transform: 'translateY(-8px)' }, { opacity: 1, transform: 'none' }], APPEAR);
      return;
    }
    if (state !== old.state && state === 'leaving') {
      start(
        [{ opacity: 1, transform: 'none' }, { opacity: 1, transform: 'none', offset: 0.45 }, { opacity: 0, transform: 'translateX(28px)' }],
        { duration: LEAVE_TIME, easing: 'ease-in', fill: 'forwards' },
      );
      return;
    }
    if (old.state === 'leaving' && state !== 'leaving') this.moves.get(item)?.cancel();
    if (Math.abs(item.offsetTop - old.top) < 1) return;
    // The one that goes to another group passes over the others.
    const lifted = state !== old.state;
    if (lifted) item.dataset.lifted = '';
    const animation = start([{ transform: `translateY(${old.seen - item.offsetTop}px)` }, { transform: 'none' }], GLIDE);
    if (lifted) animation.onfinish = animation.oncancel = () => delete item.dataset.lifted;
  }

  override render() {
    return <div ref={this.list} className="glide">{this.props.children}</div>;
  }
}
