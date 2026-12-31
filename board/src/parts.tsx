import { createContext, Fragment, useContext, useEffect, useId, useRef, useState, type ButtonHTMLAttributes, type KeyboardEvent, type ReactNode } from 'react';
import type { Answer, Ask, BoardState, OwnButton, Place, Skill, Task, TaskAsk, TaskState, Tell } from './bridge';
import { MENTION, PICTURE } from './bridge';
import { Field, NAMED } from './Field';
import { Picture } from './Pictures';
import { tip } from './Tips';

/** How a task is shown: like its state, or on its way out because it was accepted. */
export type Shown = TaskState | 'leaving';
/** `own:` and `set:` go with the id of a button of the user: it was pressed, or it is being changed. */
export type Mode = 'reply' | 'edit' | 'sure' | `own:${string}` | `set:${string}`;

export interface BoardTools {
  places: Place[];
  /** How many tasks a category has. */
  counts: Record<string, number>;
  auto: boolean;
  agents: BoardState['agents'];
  /** The user wants to start this task although all agents are busy. They are asked once more. */
  overLimit: string | null;
  onAccept: BoardState['onAccept'];
  skills: Skill[];
  buttons: OwnButton[];
  setButtons(buttons: OwnButton[]): void;
  /** Which part of the open task is unfolded. */
  mode: Mode | null;
  setMode(mode: Mode | null): void;
  /** Changes a task. It is shown `as` that at once; if the plugin refuses, it goes back and says why. */
  act(ask: TaskAsk, as?: Shown): Promise<boolean>;
  /** The numbers of the tasks that another one names. */
  named: Set<number>;
  /** The place of an approved task among them, from 1 on, or 0 if auto mode goes past it. */
  placeOf(key: string): number;
  /** Lights up a task that another one names. */
  hint(key: string | null): void;
  /** What Enter does with it. */
  step(task: Task, state: Shown): void;
  /** Puts what was sent back into its field again. */
  takeBack(task: Task): void;
  toggle(key: string): void;
  /** Shows the slides of a task, from this one on. */
  present(key: string, at: number): void;
  /** They are shown right now, on top of everything. */
  presenting: boolean;
  tell(tell: Tell): void;
  ask(ask: Ask): Promise<Answer>;
  readDraft(name: string): string;
  writeDraft(name: string, text: string): void;
  /** The address of the picture with this name. */
  pictureAt(name: string): string;
  /** The user has thrown this text away, and its pictures with it. */
  dropPictures(text: string): void;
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

const MARKDOWN = /(`[^`\n]+`|\*\*[^*\n]+\*\*|\[[^\]\n]+\]\(https?:\/\/[^\s)]+\)|https?:\/\/[^\s<>"'`]+)/;
const NAMED_LINK = /^\[(.+)\]\((https?:.+)\)$/;
const LINK = /^https?:\/\/\S+$/;

/** The stop at the end of a sentence is not part of the address, nor is a bracket that was opened before it. */
function addressIn(text: string) {
  let url = text;
  for (;;) {
    const shorter = url.replace(/[.,;:!?*_]+$/, '');
    const ends = /[)\]]$/.test(shorter) && shorter.split(/[([]/).length < shorter.split(/[)\]]/).length ? shorter.slice(0, -1) : shorter;
    if (ends === url) return url;
    url = ends;
  }
}

/**
 * Tasks and reports are Markdown, but only what helps reading is shown as such. It is always text, never HTML. A title is a
 * button and has no [links] and no pictures.
 */
export function Rich({ text, links = true }: { text: string; links?: boolean }): React.ReactNode {
  const { skills } = useBoard();
  const named = (part: string, index: number) => {
    if (MENTION.exec(part)?.[0] === part) return <span key={index} className="mention">{part}</span>;
    const skill = part.startsWith('/') && skills.find(({ name }) => `/${name}` === part);
    return skill ? <span key={index} className="skill" {...tip(part, skill.means)}>{part}</span> : null;
  };
  if (links && PICTURE.test(text)) {
    // Each picture is two parts: its number, if it has one, and its name.
    const parts: (string | undefined)[] = text.split(PICTURE);
    return parts.map((part, index) => (index % 3 === 0 ? <Rich key={index} text={part ?? ''} /> : index % 3 === 2 && part ? <Picture key={index} name={part} number={parts[index - 1]} /> : null));
  }
  return text.split(MARKDOWN).map((part, index) => {
    if (part.length > 2 && part.startsWith('`')) {
      const code = part.slice(1, -1);
      return named(code, index) ?? (links && LINK.test(code) ? <Link key={index} url={code}><code>{code}</code></Link> : <code key={index}>{code}</code>);
    }
    if (part.length > 4 && part.startsWith('**')) return <strong key={index}><Rich text={part.slice(2, -2)} links={links} /></strong>;
    const [, name, url] = NAMED_LINK.exec(part) ?? [];
    if (name && url) return links ? <Link key={index} url={url}>{name}</Link> : name;
    if (links && LINK.test(part)) {
      const address = addressIn(part);
      return <Fragment key={index}><Link url={address}>{address}</Link>{part.slice(address.length)}</Fragment>;
    }
    return <Fragment key={index}>{part.split(NAMED).map((word, at) => named(word, at) ?? word)}</Fragment>;
  });
}

/** Opens in the user's browser. It says where it goes, since the text may say something else. The page itself stays. */
export function Link({ url, children }: { url: string; children: React.ReactNode }) {
  const { tell } = useBoard();
  const open = () => tell({ do: 'browse', url });
  return (
    <a
      role="link" tabIndex={0} className="link" onClick={open} {...tip('Opens in your browser', url)}
      onKeyDown={(event) => { if (event.key === 'Enter') { event.preventDefault(); open(); } }}
    >{children}</a>
  );
}

/** Leads to the pull request of a task from its row, open or not. */
export function PullRequest({ task: { pullRequest, text } }: { task: Task }) {
  const { tell } = useBoard();
  if (!pullRequest) return null;
  const { name, url } = pullRequest;
  return (
    <button type="button" className="pull" aria-label={`${name}: ${titleOf(text)}`} onClick={() => tell({ do: 'browse', url })} {...tip(name, `Opens in your browser: ${url}`)}>
      <svg viewBox="0 0 16 16" aria-hidden="true"><circle cx="4" cy="3.5" r="1.9" /><circle cx="4" cy="12.5" r="1.9" /><circle cx="12" cy="12.5" r="1.9" /><path d="M4 5.4v5.2M12 10.6V6a2.5 2.5 0 0 0-2.5-2.5H8M9.8 1.5l-2 2 2 2" /></svg>
    </button>
  );
}

const GLYPHS: Record<Shown, React.ReactNode> = {
  idea: <circle cx="9" cy="9" r="7" />,
  ready: <><circle cx="9" cy="9" r="7" /><circle className="dot" cx="9" cy="9" r="3.4" /></>,
  working: <><circle cx="9" cy="9" r="7" opacity=".35" /><path className="turn" d="M9 2a7 7 0 0 1 7 7" /></>,
  ask: <><circle cx="9" cy="9" r="7" /><path d="M9 5.2v4.6M9 12.7v.1" /></>,
  stuck: <><circle cx="9" cy="9" r="7" /><path d="M5.8 9h6.4" /></>,
  check: <><circle cx="9" cy="9" r="7" /><path d="M5.8 9.3l2.3 2.3 4.2-4.8" /></>,
  sent: <><circle cx="9" cy="9" r="7" /><path d="M7.7 5.6L5.6 7.7l2.1 2.1M5.9 7.7h4.3a2 2 0 0 1 0 4H8.4" /></>,
  leaving: <><circle cx="9" cy="9" r="7" /><path d="M5.8 9.3l2.3 2.3 4.2-4.8" /></>,
};
/** Of a task that was accepted, while its agent does the rest or waits for that. */
const FINISHING: Partial<Record<Shown, React.ReactNode>> = {
  working: <><circle cx="9" cy="9" r="7" opacity=".35" /><path className="turn" d="M9 2a7 7 0 0 1 7 7" /><path className="tick" d="M6.2 9.2l2 2 3.6-4.1" /></>,
  sent: <><circle cx="9" cy="9" r="7" /><path className="tick" d="M5.8 9.3l2.3 2.3 4.2-4.8" /></>,
};

/** An approved task that is `held` waits for the user. */
const HELD = <><circle cx="9" cy="9" r="7" /><path d="M7.2 6.4v5.2M10.8 6.4v5.2" /></>;

/** An approved task shows its `place` in the order instead of a dot, and one that was `accepted` its tick. */
export const Glyph = ({ state, name, means, place, accepted, held }: { state: Shown; name: string; means: string; place?: number; accepted: boolean; held: boolean }) => (
  <span key={state} className="symbol" {...tip(name, means)}>
    <svg className="glyph" viewBox="0 0 18 18" aria-hidden="true">
      {held ? HELD : place ? <><circle cx="9" cy="9" r="8" /><text className={place > 9 ? 'long' : ''} x="9" y="9">{place}</text></> : (accepted && FINISHING[state]) || GLYPHS[state]}
    </svg>
  </span>
);

export function Button({ main, bad, ...props }: ButtonHTMLAttributes<HTMLButtonElement> & { main?: boolean; bad?: boolean }) {
  return <button type="button" {...props} className={`do ${main ? 'main' : ''} ${bad ? 'bad' : ''} ${props.className ?? ''}`} />;
}

export const Buttons = ({ children }: { children: ReactNode }) => <div className="buttons">{children}</div>;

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

/** Says what agents are told about a category, if there is something. */
export const PlaceName = ({ place, name }: { place: Place | undefined; name: string }) =>
  place?.note ? <span className="noted" {...tip(`Agents know about ${name}`, place.note)}>{name}</span> : name;

/** The category of a task: a small button with a list, where categories are made, explained and removed as well. */
export function Places({ chosen, choose }: { chosen: string; choose: (place: string) => void }) {
  const { places, counts, ask } = useBoard();
  const id = useId();
  const menu = useRef<HTMLDivElement>(null);
  const button = useRef<HTMLButtonElement>(null);
  const [open, setOpen] = useState(false);
  const [adding, setAdding] = useState(false);
  /** The one that is removed with the next click. */
  const [asked, setAsked] = useState<string | null>(null);
  /** The one whose note is written. */
  const [noted, setNoted] = useState<string | null>(null);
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
  const backToList = () => {
    const at = places.findIndex(({ name }) => name === noted);
    setNoted(null);
    requestAnimationFrame(() => entries()[Math.max(0, at)]?.focus());
  };
  const add = async (text: string) => {
    const name = text.split(/\s+/).filter(Boolean).join(' ');
    if (!name) return;
    const answer = await ask({ do: 'addPlace', name });
    if (answer.ok) pick(name);
    else setTrouble(answer.error);
  };
  /** The first time it only asks, and looking elsewhere means no. */
  const remove = async ({ name, seen }: Place) => {
    setTrouble('');
    setAsked(asked === name ? null : name);
    if (asked !== name) return;
    const at = places.findIndex((place) => place.name === name);
    const answer = await ask({ do: 'removePlace', name, seen });
    if (answer.ok) entries()[Math.max(0, at - 1)]?.focus();
    else setTrouble(answer.error);
  };
  const keys = (event: KeyboardEvent<HTMLElement>) => {
    if (noted !== null) {
      event.stopPropagation();
      if (event.key === 'Escape' && !event.defaultPrevented) { event.preventDefault(); backToList(); }
      return;
    }
    const all = entries();
    const at = all.indexOf(document.activeElement as HTMLElement);
    const place = places[at];
    const to = { ArrowDown: at + 1, ArrowUp: at - 1, Home: 0, End: all.length - 1 }[event.key];
    if (to !== undefined) all[(to + all.length) % all.length]?.focus();
    else if (event.key === 'Escape') { if (asked) setAsked(null); else close(); }
    else if (event.key === 'Delete' && place) void remove(place);
    else if (event.key === 'ArrowRight' && place) setNoted(place.name);
    else if ((event.key === 'Enter' || event.key === ' ') && place) { if (asked === place.name) void remove(place); else pick(place.name); }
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
          // The suggestions of a field in it open and close as well.
          if (event.target !== event.currentTarget) return;
          const opens = event.newState === 'open';
          setOpen(opens);
          setAdding(false);
          setAsked(null);
          setNoted(null);
          setTrouble('');
          if (opens) entries()[Math.max(0, places.findIndex(({ name }) => name === chosen))]?.focus();
        }}
      >
        {noted !== null && <PlaceNote key={noted} place={places.find(({ name }) => name === noted)} name={noted} close={backToList} />}
        {noted === null && <ul role="listbox" aria-label="Category">
          {places.map((place) => {
            const { name, note } = place;
            return (
              <li
                key={name} role="option" data-entry tabIndex={-1} aria-selected={name === chosen} aria-keyshortcuts="ArrowRight Delete" className={asked === name ? 'asked' : ''}
                onClick={(event) => { if (asked !== name) pick(name); else if (event.detail < 2) void remove(place); }} onBlur={() => setAsked(null)}
              >
                <span>{asked === name ? removal(name, counts[name] ?? 0) : name}</span>
                {asked !== name && (
                  <>
                    <svg
                      className={note ? 'small has' : 'small'} viewBox="0 0 12 12" aria-hidden="true"
                      {...tip(`Agents know about ${name}`, note || 'Nothing yet. Click to write down what every agent should know that works on a task of this category.')}
                      onClick={(event) => { event.stopPropagation(); setNoted(name); }}
                    ><path d="M2 3h8M2 6h8M2 9h4.5" /></svg>
                    <svg
                      className="small" viewBox="0 0 12 12" aria-hidden="true" {...tip(`Remove ${name}`, 'Its ideas and approved tasks go with it. You are asked first.')}
                      onClick={(event) => { event.stopPropagation(); event.currentTarget.closest('li')?.focus(); void remove(place); }}
                    ><path d="M3 3l6 6M9 3l-6 6" /></svg>
                  </>
                )}
              </li>
            );
          })}
        </ul>}
        {noted !== null ? null : adding ? (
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

/** What agents are told with every task of a category. */
function PlaceNote({ place, name, close }: { place: Place | undefined; name: string; close: () => void }) {
  const { ask, writeDraft } = useBoard();
  const draft = `note ${name}`;
  const [text, setText] = useDraft(draft, place?.note);
  const [trouble, setTrouble] = useState('');
  const done = () => {
    writeDraft(draft, '');
    close();
  };
  const save = async () => {
    const answer = await ask({ do: 'notePlace', name, note: text.trim() });
    if (answer.ok) done();
    else setTrouble(answer.error);
  };
  return (
    <div className="form note">
      <label>
        What agents should know about {name}
        <Field autoFocus placeholder="Where its files are, what to look out for" value={text} onChange={(event) => setText(event.target.value)} send={save} />
      </label>
      <p className="quiet">Every agent gets it that works on a task of this category. It is kept in the task list.</p>
      {trouble && <p className="trouble" role="alert">{trouble}</p>}
      <Buttons>
        <Button main onClick={save}>Save</Button>
        <Button onClick={done}>Cancel</Button>
      </Buttons>
    </div>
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
