import { useEffect, useLayoutEffect, useRef, useState } from 'react';

/** In milliseconds. Whoever goes from one symbol to the next does not wait again. */
const REST_TIME = 300;
const NEXT_TIME = 400;

/** A name and what it means, for the element that has them. */
export const tip = (name: string, means: string) => ({ 'data-tip': name, 'data-means': means });

/**
 * Explains the symbol the pointer rests on. The browser in the IDE does not show the `title` of an element. `on` is what
 * the page shows: when that changes, the symbol may be gone.
 */
export function Tips({ on }: { on: unknown }) {
  const bubble = useRef<HTMLDivElement>(null);
  const symbol = useRef<HTMLElement | null>(null);
  const hide = useRef(() => {});
  const [text, setText] = useState({ name: '', means: '' });

  useEffect(() => {
    let timer = 0;
    let seen = -Infinity;
    hide.current = () => {
      window.clearTimeout(timer);
      if (bubble.current?.matches(':popover-open')) {
        seen = performance.now();
        bubble.current.hidePopover();
      }
      symbol.current?.style.removeProperty('anchor-name');
      symbol.current = null;
    };
    const over = (event: PointerEvent) => {
      const next = (event.target as Element).closest<HTMLElement>('[data-tip]');
      if (next === symbol.current) return;
      hide.current();
      symbol.current = next;
      if (next) timer = window.setTimeout(() => {
        setText({ name: next.dataset.tip ?? '', means: next.dataset.means ?? '' });
        next.style.setProperty('anchor-name', '--tip');
        bubble.current?.showPopover();
      }, performance.now() - seen < NEXT_TIME ? 0 : REST_TIME);
    };
    const gone = () => hide.current();
    const all = new AbortController();
    const { signal } = all;
    document.addEventListener('pointerover', over, { signal });
    document.documentElement.addEventListener('pointerleave', gone, { signal });
    for (const name of ['pointerdown', 'keydown', 'scroll'] as const) document.addEventListener(name, gone, { signal, capture: true });
    return () => { all.abort(); gone(); };
  }, []);

  useLayoutEffect(() => { if (symbol.current && !symbol.current.isConnected) hide.current(); }, [on]);

  return <div ref={bubble} popover="manual" className="tip" aria-hidden="true"><strong>{text.name}</strong>{text.means}</div>;
}
