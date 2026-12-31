import { useEffect, useRef, type PointerEvent as ReactPointerEvent } from 'react';
import { flushSync } from 'react-dom';

/** How far the pointer goes before a click becomes a drag, in pixels. */
const START = 5;
/** So close to an end of the list it scrolls. */
const EDGE = 36;
const BACK = { duration: 200, easing: 'ease-out' };

interface Drag {
  key: string;
  row: HTMLElement;
  list: HTMLElement;
  /** Where the pointer was, and how far the list was scrolled, when it began. */
  from: number;
  scrolled: number;
  at: number;
  /** All rows that have an order, as they stood then. */
  rows: { key: string; element: HTMLElement; top: number; height: number }[];
  /** The place it would get. */
  to: number;
  frame: number;
}

const rowsIn = (list: HTMLElement) => [...list.querySelectorAll<HTMLElement>('.row.ready')];

/**
 * Lets the approved tasks be dragged into another order. The row follows the pointer and the others make room; only when it
 * is dropped the order changes. `order` are their keys as they are shown, and `move` puts one in front of another, or at the end.
 */
export function useDrag(order: string[], still: boolean, move: (key: string, before: string | null) => void) {
  const drag = useRef<Drag | null>(null);
  const stop = useRef(() => {});
  const newest = useRef({ order, still, move });
  newest.current = { order, still, move };

  // Whatever happens to the others meanwhile, nobody drops a task into an order that has changed under their hand.
  const now = order.join('\n');
  useEffect(() => () => stop.current(), [now]);

  return (event: ReactPointerEvent<HTMLElement>) => {
    const target = event.target as HTMLElement;
    const row = target.closest<HTMLElement>('.row.ready');
    const list = target.closest<HTMLElement>('.list');
    if (event.button !== 0 || !row || !list || !target.closest('.head') || target.closest('.do, .untie, .pull') || newest.current.order.length < 2) return;
    const { pointerId, clientX, clientY } = event;
    const board = event.currentTarget;
    const all = new AbortController();
    const { signal } = all;

    const begin = () => {
      const rows = rowsIn(list).map((element) => ({ key: element.dataset.glide ?? '', element, top: element.offsetTop, height: element.offsetHeight }));
      drag.current = { key: row.dataset.glide ?? '', row, list, from: clientY, scrolled: list.scrollTop, at: clientY, rows, to: rows.findIndex(({ element }) => element === row), frame: 0 };
      // The list itself is never moved, so nothing is lost when the rows change places. The click that would follow goes there too.
      board.setPointerCapture(pointerId);
      list.dataset.dragging = '';
      row.dataset.dragged = '';
      drag.current.frame = requestAnimationFrame(scroll);
    };
    const place = () => {
      const here = drag.current;
      if (!here) return;
      const { rows, list, from, scrolled, at } = here;
      const index = rows.findIndex(({ element }) => element === row);
      const own = rows[index];
      const [first] = rows;
      const last = rows.at(-1);
      if (!own || !first || !last) return;
      const wanted = at - from + list.scrollTop - scrolled;
      const way = Math.min(Math.max(wanted, first.top - own.top - 12), last.top + last.height - own.top - own.height + 12);
      const top = own.top + way;
      const gap = own.height + 2;
      here.to = index;
      row.style.transform = `translateY(${way}px)`;
      rows.forEach(({ element, top: start, height }, other) => {
        if (other === index) return;
        const middle = start + height / 2;
        const shift = other < index && top < middle ? 1 : other > index && top + own.height > middle ? -1 : 0;
        here.to -= shift;
        element.style.transform = shift ? `translateY(${shift * gap}px)` : '';
      });
    };
    const scroll = () => {
      const here = drag.current;
      if (!here) return;
      const { top, bottom } = here.list.getBoundingClientRect();
      const over = here.at < top + EDGE ? here.at - top - EDGE : here.at > bottom - EDGE ? here.at - bottom + EDGE : 0;
      if (over) {
        here.list.scrollTop += Math.max(-14, Math.min(14, over / 3));
        place();
      }
      here.frame = requestAnimationFrame(scroll);
    };
    const end = (dropped: boolean) => {
      all.abort();
      const here = drag.current;
      if (!here) return;
      drag.current = null;
      stop.current = () => {};
      cancelAnimationFrame(here.frame);
      const { key, rows, to } = here;
      const others = rows.filter((one) => one.element !== row);
      const moved = dropped && rows[to]?.element !== row;
      const way = row.style.transform;
      // The rows go on from where they are seen, so the order changes before they let go of that.
      if (moved) flushSync(() => newest.current.move(key, others[to]?.key ?? null));
      delete list.dataset.dragging;
      for (const { element } of rows) element.style.transform = '';
      if (!moved && !newest.current.still && way) row.animate([{ transform: way }, { transform: 'none' }], BACK);
      delete row.dataset.dragged;
    };
    stop.current = () => end(false);

    window.addEventListener('pointermove', (next) => {
      if (next.pointerId !== pointerId) return;
      // The button was let go where nobody could see it.
      if (!next.buttons) return end(false);
      if (!drag.current) {
        if (Math.abs(next.clientY - clientY) < START || Math.abs(next.clientX - clientX) > Math.abs(next.clientY - clientY) * 2) return;
        begin();
      }
      if (drag.current) drag.current.at = next.clientY;
      place();
    }, { signal });
    window.addEventListener('pointerup', () => {
      if (drag.current) window.addEventListener('click', (click) => { click.stopPropagation(); click.preventDefault(); }, { capture: true, once: true, signal: AbortSignal.timeout(50) });
      end(true);
    }, { signal });
    window.addEventListener('pointercancel', () => end(false), { signal });
    window.addEventListener('blur', () => end(false), { signal });
    window.addEventListener('keydown', (key) => {
      if (key.key !== 'Escape' || !drag.current) return;
      key.preventDefault();
      key.stopPropagation();
      end(false);
    }, { signal, capture: true });
  };
}
