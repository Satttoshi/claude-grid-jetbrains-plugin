import { createContext, useContext, useEffect, useId, useRef, useState, type ButtonHTMLAttributes, type KeyboardEvent, type TextareaHTMLAttributes } from 'react';
import type { Answer, Ask, OwnButton, Task, TaskState, Tell } from './bridge';
import { tip } from './Tips';

/** How a task is shown: like its state, or on its way out because it was accepted. */
export type Shown = TaskState | 'leaving';
/** `own:` and `set:` go with the id of a button of the user: it was pressed, or it is being changed. */
export type Mode = 'reply' | 'edit' | 'sure' | `own:${string}` | `set:${string}`;

export interface BoardTools {
  places: string[];
  /** How many tasks a category has. */
  counts: Record<string, number>;
  auto: boolean;
  buttons: OwnButton[];
  setButtons(buttons: OwnButton[]): void;
  /** Which part of the open task is unfolded. */
  mode: Mode | null;
  setMode(mode: Mode | null): void;
  /** Changes a task. It is shown `as` that at once; if the plugin refuses, it goes back and says why. */
  act(ask: Ask & { key: string }, as?: Shown): Promise<boolean>;
  /** What Enter does with it. */
  step(task: Task, state: Shown): void;
  toggle(key: string): void;
  tell(tell: Tell): void;
  ask(ask: Ask): Promise<Answer>;
  readDraft(name: string): string;
  writeDraft(name: string, text: string): void;
}

export const BoardContext = createContext<BoardTools | null>(null);

export function useBoard(): BoardTools {
  const board = useContext(BoardContext);
  if (!board) throw new Error('No board around this component');
  return board;
}

/** A text somebody is writing. The plugin keeps it until it is sent, also when the board or the IDE is closed. */
export function useDraft(name: string, start = '') {
  const { readDraft, writeDraft } = useBoard();
  const [text, setText] = useState(() => readDraft(name) || start);
  const write = (next: string) => {
    setText(next);
    writeDraft(name, next === start ? '' : next);
  };
  return [text, write] as const;
}

export const titleOf = (text: string) => text.split('\n', 1)[0] ?? '';
export const restOf = (text: string) => text.split('\n').slice(1).join('\n').trim();

/** Tasks and reports are Markdown, but only what helps reading is shown as such. It is always text, never HTML. */
export function Rich({ text }: { text: string }) {
  return text.split(/(`[^`\n]+`|\*\*[^*\n]+\*\*)/).map((part, index) => {
    if (part.length > 2 && part.startsWith('`')) return <code key={index}>{part.slice(1, -1)}</code>;
    if (part.length > 4 && part.startsWith('**')) return <strong key={index}>{part.slice(2, -2)}</strong>;
    return part;
  });
}

const GLYPHS: Record<Shown, React.ReactNode> = {
  idea: <circle cx="9" cy="9" r="7" />,
  ready: <><circle cx="9" cy="9" r="7" /><circle className="dot" cx="9" cy="9" r="3.4" /></>,
  working: <><circle cx="9" cy="9" r="7" opacity=".35" /><path className="turn" d="M9 2a7 7 0 0 1 7 7" /></>,
  ask: <><circle cx="9" cy="9" r="7" /><path d="M9 5.2v4.6M9 12.7v.1" /></>,
  stuck: <><circle cx="9" cy="9" r="7" /><path d="M5.8 9h6.4" /></>,
  check: <><circle cx="9" cy="9" r="7" /><path d="M5.8 9.3l2.3 2.3 4.2-4.8" /></>,
  leaving: <><circle cx="9" cy="9" r="7" /><path d="M5.8 9.3l2.3 2.3 4.2-4.8" /></>,
};

export const Glyph = ({ state, name, means }: { state: Shown; name: string; means: string }) => (
  <span key={state} className="symbol" {...tip(name, means)}><svg className="glyph" viewBox="0 0 18 18" aria-hidden="true">{GLYPHS[state]}</svg></span>
);

export function Button({ main, bad, ...props }: ButtonHTMLAttributes<HTMLButtonElement> & { main?: boolean; bad?: boolean }) {
  return <button type="button" {...props} className={`do ${main ? 'main' : ''} ${bad ? 'bad' : ''} ${props.className ?? ''}`} />;
}

/** For what cannot be taken back: the first click asks, and looking elsewhere means no. */
export function SureButton({ question, onClick, children }: { question: string; onClick: () => void; children: string }) {
  const { mode, setMode } = useBoard();
  const asks = mode === 'sure';
  return (
    <Button bad={asks} onBlur={() => asks && setMode(null)} onClick={() => { setMode(asks ? null : 'sure'); if (asks) onClick(); }}>
      {asks ? question : children}
    </Button>
  );
}

/** Grows with its text. Enter sends, Shift+Enter starts a new line. */
export function Field({ send, onKeyDown, ...props }: TextareaHTMLAttributes<HTMLTextAreaElement> & { send: (more: boolean) => void }) {
  const keys = (event: KeyboardEvent<HTMLTextAreaElement>) => {
    onKeyDown?.(event);
    if (event.defaultPrevented || event.nativeEvent.isComposing) return;
    const { value, selectionStart, selectionEnd } = event.currentTarget;
    if (event.key === 'Enter' && !event.shiftKey) {
      event.preventDefault();
      if (!event.repeat) send(event.ctrlKey || event.metaKey);
    }
    // Within a text of several lines the arrows belong to the text.
    const inside = event.key === 'ArrowUp' ? value.slice(0, selectionStart).includes('\n') : value.slice(selectionEnd).includes('\n');
    if ((event.key === 'ArrowUp' || event.key === 'ArrowDown') && inside) event.stopPropagation();
  };
  return <textarea rows={1} spellCheck={false} {...props} onKeyDown={keys} />;
}

/** The category of a task: a small button with a list, where categories are made and removed as well. */
export function Places({ chosen, choose }: { chosen: string; choose: (place: string) => void }) {
  const { places, counts, ask } = useBoard();
  const id = useId();
  const menu = useRef<HTMLDivElement>(null);
  const button = useRef<HTMLButtonElement>(null);
  const [open, setOpen] = useState(false);
  const [adding, setAdding] = useState(false);
  /** The one that is removed with the next click. */
  const [asked, setAsked] = useState<string | null>(null);
  const [trouble, setTrouble] = useState('');

  const entries = () => [...(menu.current?.querySelectorAll<HTMLElement>('[data-entry]') ?? [])];
  const close = () => {
    menu.current?.hidePopover();
    button.current?.focus();
  };
  const pick = (place: string) => {
    choose(place);
    close();
  };
  const add = async (text: string) => {
    const name = text.split(/\s+/).filter(Boolean).join(' ');
    if (!name) return;
    const answer = await ask({ do: 'addPlace', name });
    if (answer.ok) pick(name);
    else setTrouble(answer.error);
  };
  /** The first time it only asks, and looking elsewhere means no. */
  const remove = async (place: string) => {
    setTrouble('');
    setAsked(asked === place ? null : place);
    if (asked !== place) return;
    const at = places.indexOf(place);
    const answer = await ask({ do: 'removePlace', name: place });
    if (answer.ok) entries()[Math.max(0, at - 1)]?.focus();
    else setTrouble(answer.error);
  };
  const keys = (event: KeyboardEvent<HTMLElement>) => {
    const all = entries();
    const at = all.indexOf(document.activeElement as HTMLElement);
    const place = places[at];
    const to = { ArrowDown: at + 1, ArrowUp: at - 1, Home: 0, End: all.length - 1 }[event.key];
    if (to !== undefined) all[(to + all.length) % all.length]?.focus();
    else if (event.key === 'Escape') { if (asked) setAsked(null); else close(); }
    else if (event.key === 'Delete' && place) void remove(place);
    else if ((event.key === 'Enter' || event.key === ' ') && place) { if (asked === place) void remove(place); else pick(place); }
    else return event.stopPropagation();
    event.preventDefault();
    event.stopPropagation();
  };
  return (
    <>
      <button
        ref={button} type="button" className="place" popoverTarget={id} style={{ anchorName: `--${CSS.escape(id)}` }}
        aria-label={`Category: ${chosen}`} aria-haspopup="listbox" aria-expanded={open}
        onKeyDown={(event) => { if (event.key === 'Enter' || event.key === ' ') event.stopPropagation(); }}
      >
        {chosen}<svg viewBox="0 0 10 6" aria-hidden="true"><path d="M1 1l4 4 4-4" /></svg>
      </button>
      <div
        ref={menu} id={id} popover="auto" className="menu" style={{ positionAnchor: `--${CSS.escape(id)}` }} onKeyDown={keys}
        onToggle={(event) => {
          const opens = event.newState === 'open';
          setOpen(opens);
          setAdding(false);
          setAsked(null);
          setTrouble('');
          if (opens) entries()[Math.max(0, places.indexOf(chosen))]?.focus();
        }}
      >
        <ul role="listbox" aria-label="Category">
          {places.map((place) => (
            <li
              key={place} role="option" data-entry tabIndex={-1} aria-selected={place === chosen} aria-keyshortcuts="Delete" className={asked === place ? 'asked' : ''}
              onClick={(event) => { if (asked !== place) pick(place); else if (event.detail < 2) void remove(place); }} onBlur={() => setAsked(null)}
            >
              <span>{asked === place ? removal(place, counts[place] ?? 0) : place}</span>
              {asked !== place && (
                <svg
                  className="cross" viewBox="0 0 12 12" aria-hidden="true" {...tip(`Remove ${place}`, 'Its ideas and approved tasks go with it. You are asked first.')}
                  onClick={(event) => { event.stopPropagation(); event.currentTarget.closest('li')?.focus(); void remove(place); }}
                ><path d="M3 3l6 6M9 3l-6 6" /></svg>
              )}
            </li>
          ))}
        </ul>
        {adding ? (
          <input
            autoFocus maxLength={40} spellCheck={false} aria-label="Name of the new category" placeholder="Name, Enter adds it"
            onChange={() => setTrouble('')}
            onKeyDown={(event) => {
              if (event.nativeEvent.isComposing) return;
              if (event.key === 'Enter') void add(event.currentTarget.value);
              else if (event.key === 'Escape') { setAdding(false); setTrouble(''); requestAnimationFrame(() => entries().at(-1)?.focus()); }
              else return event.stopPropagation();
              event.preventDefault();
              event.stopPropagation();
            }}
          />
        ) : <button type="button" className="add" data-entry onClick={() => { setTrouble(''); setAdding(true); }}>+ New category</button>}
        {trouble && <p className="trouble" role="alert">{trouble}</p>}
      </div>
    </>
  );
}

const removal = (place: string, count: number) => (count ? `Remove ${place} and its ${count === 1 ? 'task' : `${count} tasks`}?` : `Remove ${place}?`);

export function Since({ time }: { time: number }) {
  const [, tick] = useState(0);
  useEffect(() => {
    const timer = setInterval(() => tick((count) => count + 1), 15_000);
    return () => clearInterval(timer);
  }, []);
  const minutes = Math.floor(Math.max(0, Date.now() - time) / 60_000);
  return <span className="since">{minutes < 1 ? 'now' : minutes < 60 ? `${minutes} min` : `${Math.floor(minutes / 60)} h ${minutes % 60}`}</span>;
}
