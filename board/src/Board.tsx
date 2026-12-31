import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, type KeyboardEvent } from 'react';
import { flushSync } from 'react-dom';
import type { Archived, BoardState, Bridge, Look, OnAccept, OwnButton, Skill, Task, TaskAsk } from './bridge';
import { PICTURE } from './bridge';
import { AcceptMenu, acceptMeans } from './Accept';
import { Archive } from './Archive';
import { Glide, LEAVE_TIME } from './Glide';
import { useDrag } from './drag';
import { PictureField } from './Pictures';
import { BoardContext, Places, titleOf, useBoard, useDraft, type BoardTools, type Mode, type Shown } from './parts';
import { HINTS, Reply, Row } from './Row';
import { Slides } from './Slides';
import { Tips, tip } from './Tips';

const GROUPS: { name: string; states: Shown[] }[] = [
  { name: 'Waits for you', states: ['ask', 'check', 'stuck', 'leaving'] },
  { name: 'Working', states: ['working'] },
  { name: 'Approved', states: ['sent', 'ready'] },
  { name: 'Ideas', states: ['idea'] },
];
const ENTER: Partial<Record<Shown, string>> = {
  idea: 'approves', ready: 'starts', working: 'goes to its pane', check: 'accepts', ask: 'answers', stuck: 'answers', sent: 'starts',
};
/** A task that has just changed by itself is not what the finger was meant for. */
const SETTLE_TIME = 600;
const DRAFT_TIME = 400;

/** What is shown before the plugin has answered. An accepted task stays until it has slid away, so its place is kept. */
interface Patch { task: Task; state: Shown; at: number; accepted: OnAccept | undefined }

interface Entry { task: Task; state: Shown }

/** Until the list was read. */
const NOTHING: BoardState = { tasks: [], places: [], agents: { active: 0, limit: 0, most: 0 }, pictures: '', auto: false, onAccept: { how: 'archive', prompt: '' }, done: 0 };

/**
 * What was sent back goes on before anything new, the oldest first. Then the approved ones in their order, `moved` if the
 * user has just changed it: one that was put back is the next again, and one that was approved just now the last. All others
 * stay as they are in the list.
 */
function turn({ task, state }: Entry, moved: string[] | null) {
  if (state === 'sent') return [0, task.sent?.at ?? Number.MAX_SAFE_INTEGER] as const;
  if (state !== 'ready') return [0, 0] as const;
  if (task.state !== 'ready') return [task.state === 'idea' ? 3 : 1, 0] as const;
  return [2, moved ? (moved.indexOf(task.key) + 1 || Number.MAX_SAFE_INTEGER) : 0] as const;
}

function arrange(tasks: Task[], patches: Record<string, Patch>, moved: string[] | null) {
  const entries: Entry[] = tasks.map((task) => {
    const { state = task.state, accepted } = patches[task.key] ?? {};
    return { task: accepted ? { ...task, accepted } : task, state };
  });
  return GROUPS.map(({ name, states }) => {
    const here = entries.filter(({ state }) => states.includes(state)).map((entry) => ({ entry, turn: turn(entry, moved) }))
      .sort((one, other) => one.turn[0] - other.turn[0] || one.turn[1] - other.turn[1]).map(({ entry }) => entry);
    for (const { task, state, at } of Object.values(patches)) {
      if (state === 'leaving' && name === GROUPS[0]?.name && !tasks.some(({ key }) => key === task.key)) here.splice(at, 0, { task, state });
    }
    return { name, entries: here };
  }).filter((group) => group.entries.length > 0);
}

/** Whether as many agents are at work as the user allows, or more. */
const isFull = ({ agents: { active, limit } }: BoardState) => active >= limit;
const count = (tasks: Task[]) => tasks.reduce<Record<string, number>>((all, { place }) => ({ ...all, [place]: (all[place] ?? 0) + 1 }), {});
const sleep = (time: number) => new Promise((resolve) => setTimeout(resolve, time));
const without = <T,>(all: Record<string, T>, key: string) => Object.fromEntries(Object.entries(all).filter(([name]) => name !== key));
const titleButton = (key: string) => document.querySelector<HTMLElement>(`[data-glide="${CSS.escape(key)}"] .title`);

export function Board({ bridge }: { bridge: Bridge }) {
  const { first } = bridge;
  const [look, setLook] = useState(first.look);
  const [state, setState] = useState(first.state ?? NOTHING);
  const [seen, setSeen] = useState(true);
  const [open, setOpen] = useState(first.open);
  const [modes, setModes] = useState<Record<string, Mode>>(() => startModes(first.drafts));
  const [patches, setPatches] = useState<Record<string, Patch>>({});
  const [troubles, setTroubles] = useState<Record<string, string>>({});
  const [news, setNews] = useState('');
  const [skills, setSkills] = useState<Skill[]>([]);
  const [buttons, showButtons] = useState(first.buttons);
  const [where, setWhere] = useState<'idea' | 'list' | null>(null);
  const [hovered, setHovered] = useState<string | null>(null);
  /** The order the user has just made, until the plugin has it. */
  const [moved, setMoved] = useState<string[] | null>(null);
  /** The task that is named by a link the pointer is on. */
  const [hinted, setHinted] = useState<string | null>(null);
  const [presented, setPresented] = useState<{ key: string; at: number } | null>(null);
  /** The task that was to start while all agents were busy. The next time it starts anyway. */
  const [asked, setAsked] = useState<string | null>(null);
  const still = useStill(look);
  useLook(look);

  const groups = useMemo(() => arrange(state.tasks, patches, moved), [state.tasks, patches, moved]);
  const rows = groups.flatMap((group) => group.entries).filter((entry) => entry.state !== 'leaving');
  const ready = rows.filter((entry) => entry.state === 'ready').map(({ task }) => task.key);
  // What auto mode goes past has no number: it would only seem to be the next.
  const order = rows.filter(({ task, state: shown }) => shown === 'ready' && !(state.auto && task.held)).map(({ task }) => task.key).join('\n');
  // Once an agent is free, or the task is at work, there is nothing to ask any more.
  const overLimit = isFull(state) && rows.some(({ task, state: shown }) => task.key === asked && (shown === 'ready' || shown === 'sent')) ? asked : null;
  useEffect(() => { if (asked && !overLimit) setAsked(null); }, [asked, overLimit]);
  const changed = useRef(new Map<string, number>());
  const drafts = useDrafts(bridge);

  // The newest values for what is called later, by the plugin or after an answer.
  const now = useRef({ state, groups, rows, ready, overLimit });
  now.current = { state, groups, rows, ready, overLimit };

  const choose = useCallback((key: string | null) => {
    setOpen(key);
    setAsked((asked) => (asked === key ? asked : null));
    // Why something was refused is no longer of interest once the user goes on elsewhere.
    setTroubles((all) => (Object.keys(all).some((name) => name !== key) ? {} : all));
    bridge.tell({ do: 'open', key });
  }, [bridge]);

  useEffect(() => bridge.listen((message) => {
    switch (message.is) {
      case 'look': return setLook(message.look);
      case 'seen': return setSeen(message.seen);
      case 'skills': return setSkills(message.skills);
      case 'state': {
        const old = new Map(now.current.state.tasks.map((task) => [task.key, task]));
        for (const task of message.state.tasks) {
          const before = old.get(task.key);
          if (!before || before.state === task.state) continue;
          changed.current.set(task.key, performance.now());
          if (task.state === 'check') setNews(`Finished: ${titleOf(task.text)}`);
          if (task.state === 'ask' || task.state === 'stuck') setNews(`Waits for you: ${titleOf(task.text)}`);
        }
        return setState(message.state);
      }
      case 'chosen':
        // They have gone to a pane, so they are done with the slides of another task.
        setPresented((now) => (now?.key === message.key ? now : null));
        choose(message.key);
        titleButton(message.key)?.scrollIntoView({ block: 'nearest' });
        return;
      case 'focus': {
        const target = document.querySelector<HTMLElement>('dialog[open]') || (open && titleButton(open)) || document.querySelector<HTMLElement>('.title, .new textarea');
        target?.focus();
      }
    }
  }), [bridge, choose, open]);

  useEffect(() => bridge.tell({ do: 'ready' }), [bridge]);

  // The pane of the task that is pointed at lights up; with the keys that is the chosen one.
  const lit = hovered ?? (where === 'list' ? open : null);
  useEffect(() => bridge.tell({ do: 'point', key: lit }), [bridge, lit]);

  const act = useCallback(async (ask: TaskAsk, as?: Shown) => {
    const { key } = ask;
    const group = now.current.groups.find(({ entries }) => entries.some(({ task }) => task.key === key));
    const at = group?.entries.findIndex(({ task }) => task.key === key) ?? 0;
    const task = group?.entries[at]?.task;
    setTroubles((all) => without(all, key));
    const accepted = ask.do === 'accept' && as === 'working' ? now.current.state.onAccept.how : undefined;
    if (as && task) setPatches((all) => ({ ...all, [key]: { task, state: as, at, accepted } }));
    const leaves = sleep(as === 'leaving' ? LEAVE_TIME - 20 : 0);
    const answer = await bridge.ask({ ...ask, seen: task?.seen ?? '' });
    if (answer.ok) {
      changed.current.delete(key);
      await leaves;
    } else {
      setTroubles((all) => ({ ...all, [key]: answer.error }));
      setNews(answer.error);
    }
    setPatches((all) => without(all, key));
    return answer.ok;
  }, [bridge]);

  const step = useCallback((task: Task, shown: Shown) => {
    const { key } = task;
    if (performance.now() - (changed.current.get(key) ?? -SETTLE_TIME) < SETTLE_TIME) return;
    const inRow = (selector: string) => {
      choose(key);
      // After it has opened: what is closed cannot be focused.
      requestAnimationFrame(() => document.querySelector<HTMLElement>(`[data-glide="${CSS.escape(key)}"] ${selector}`)?.focus());
    };
    switch (shown) {
      case 'idea': choose(key); setNews('Approved'); void act({ do: 'approve', key }, 'ready'); break;
      case 'ready':
      case 'sent': {
        choose(key);
        const anyway = isFull(now.current.state);
        if (anyway && now.current.overLimit !== key) { setAsked(key); break; }
        setNews('Started');
        void act({ do: 'start', key, anyway }, 'working');
        break;
      }
      case 'working': bridge.tell({ do: 'show', key, focus: true }); break;
      case 'ask': if (!task.answerable) bridge.tell({ do: 'show', key, focus: true }); else inRow('[data-choice]'); break;
      case 'stuck': inRow(task.questions ? '[data-choice]' : 'textarea'); break;
      case 'check': {
        const all = now.current.rows;
        const at = all.findIndex((entry) => entry.task.key === key);
        const next = (all[at + 1] ?? all[at - 1])?.task.key ?? null;
        const byKey = titleButton(key) === document.activeElement;
        choose(byKey ? next : null);
        if (byKey && next) titleButton(next)?.focus({ preventScroll: true });
        const goesOn = now.current.state.onAccept.how !== 'archive' && !task.elsewhere;
        setNews(goesOn ? 'Accepted. Its agent does the rest.' : 'Accepted');
        void act({ do: 'accept', key }, goesOn ? 'working' : 'leaving');
      }
    }
  }, [act, bridge, choose]);

  /** The limit the user has just set, until the plugin has it. */
  const [limit, showLimit] = useState<number | null>(null);
  const limits = useRef(0);
  const setLimit = useCallback((to: number) => {
    showLimit(to);
    setNews(to === 1 ? 'One agent at a time' : `Up to ${to} agents at the same time`);
    limits.current++;
    void bridge.ask({ do: 'limit', to }).then(() => { if (!--limits.current) showLimit(null); });
  }, [bridge]);

  const moves = useRef(0);
  const move = useCallback((key: string, before: string | null) => {
    const others = now.current.ready.filter((one) => one !== key);
    const at = before === null ? others.length : others.indexOf(before);
    setMoved(others.toSpliced(at, 0, key));
    setNews(`Moved to place ${at + 1} of ${others.length + 1}`);
    moves.current++;
    // The plugin has said how it is now before it answers, unless another move is still on its way.
    void act({ do: 'move', key, before }).then(() => { if (!--moves.current) setMoved(null); });
  }, [act]);
  const drag = useDrag(ready, still, move);

  const takeBack = useCallback(({ key, sent }: Task) => {
    // It was accepted, and there is no text to go on writing.
    if (!sent?.message) return void act({ do: 'unsend', key });
    const name = `reply ${key}`;
    const edits = (on: boolean) => setModes((all) => (on ? { ...all, [key]: 'reply' } : without(all, key)));
    // Before the plugin answers: the field that shows the text then reads it only once.
    drafts.writeDraft(name, sent.message);
    edits(true);
    void act({ do: 'unsend', key }).then((ok) => {
      if (ok) return;
      drafts.writeDraft(name, '');
      edits(false);
    });
  }, [act, drafts]);

  const bringBack = useCallback(async ({ key, seen }: Archived) => {
    const answer = await bridge.ask({ do: 'bringBack', key, seen });
    if (!answer.ok) return answer.error;
    // Its next step is to accept it, and one click or Enter too many would do that again.
    changed.current.set(key, performance.now());
    choose(key);
    setNews('It waits for you again');
    requestAnimationFrame(() => {
      titleButton(key)?.focus({ preventScroll: true });
      titleButton(key)?.closest('.row')?.scrollIntoView({ block: 'nearest', behavior: still ? 'auto' : 'smooth' });
    });
    return null;
  }, [bridge, choose, still]);

  const toggle = useCallback((key: string) => {
    const opens = open !== key;
    choose(opens ? key : null);
    if (opens) bridge.tell({ do: 'show', key, focus: false });
  }, [bridge, choose, open]);

  const setButtons = useCallback((all: OwnButton[]) => {
    showButtons(all);
    bridge.tell({ do: 'buttons', buttons: all });
  }, [bridge]);

  const mode = (open && modes[open]) || null;
  const setMode = useCallback((next: Mode | null) => {
    if (open) setModes((all) => (next ? { ...all, [open]: next } : without(all, open)));
  }, [open]);

  useEffect(() => bridge.tell({ do: 'still', on: still }), [bridge, still]);

  const present = useCallback((key: string, at: number) => {
    choose(key);
    setPresented({ key, at });
  }, [choose]);
  // Whatever happens to the task, its slides are only there while it waits for the user.
  const shown = rows.find(({ task, state }) => task.key === presented?.key && (state === 'check' || state === 'stuck') && task.slides?.length);
  const presenting = !!shown;
  useEffect(() => { if (presented && !presenting) setPresented(null); }, [presented, presenting]);
  useEffect(() => bridge.tell({ do: 'present', on: presenting }), [bridge, presenting]);

  const tools = useMemo<BoardTools>(
    () => ({ places: state.places, counts: count(state.tasks), named: new Set(state.tasks.flatMap(({ links }) => links?.map(({ number }) => number) ?? [])), placeOf: (key) => order.split('\n').indexOf(key) + 1, hint: setHinted, auto: state.auto, agents: state.agents, overLimit, onAccept: state.onAccept, skills, buttons, setButtons, mode, setMode, act, step, takeBack, toggle, present, presenting, tell: bridge.tell, ask: bridge.ask, pictureAt: bridge.pictureAt, ...drafts }),
    [state.places, state.tasks, order, state.auto, state.agents, overLimit, state.onAccept, skills, buttons, setButtons, mode, setMode, act, step, takeBack, toggle, present, presenting, bridge, drafts],
  );

  /** With Alt and an arrow the chosen task moves among the approved ones. */
  const moveByKey = (event: KeyboardEvent<HTMLElement>) => {
    const at = open === null ? -1 : ready.indexOf(open);
    const to = at + (event.key === 'ArrowDown' ? 1 : -1);
    if (at < 0 || (event.target as HTMLElement).closest('textarea, input')) return;
    event.preventDefault();
    if (!open || to < 0 || to >= ready.length) return;
    flushSync(() => move(open, ready.toSpliced(at, 1)[to] ?? null));
    titleButton(open)?.closest('.row')?.scrollIntoView({ block: 'nearest', behavior: still ? 'auto' : 'smooth' });
  };

  const keys = (event: KeyboardEvent<HTMLElement>) => {
    if (event.altKey && !event.ctrlKey && !event.metaKey && !event.defaultPrevented && (event.key === 'ArrowDown' || event.key === 'ArrowUp')) return moveByKey(event);
    if (event.defaultPrevented || event.nativeEvent.isComposing || event.ctrlKey || event.altKey || event.metaKey) return;
    const target = event.target as HTMLElement;
    if (event.key === 'Escape') {
      event.preventDefault();
      if (overLimit && target.closest('.row')) {
        setAsked(null);
      } else if (mode && target.closest('.row')) {
        setMode(null);
        if (open) titleButton(open)?.focus();
      } else {
        bridge.tell({ do: 'leave' });
      }
    } else if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
      event.preventDefault();
      const at = rows.findIndex(({ task }) => task.key === (target.closest<HTMLElement>('.row')?.dataset.glide ?? (target.closest('.new') ? '' : open)));
      const to = event.key === 'ArrowDown' ? Math.min(at + 1, rows.length - 1) : at - 1;
      const row = rows[to];
      if (!row) return document.querySelector<HTMLElement>('.new textarea')?.focus();
      choose(row.task.key);
      titleButton(row.task.key)?.focus({ preventScroll: true });
      titleButton(row.task.key)?.closest('.row')?.scrollIntoView({ block: 'nearest', behavior: still ? 'auto' : 'smooth' });
    } else if (event.key === 'Enter' && target.classList.contains('title')) {
      const row = rows.find(({ task }) => task.key === open);
      // On a closed one it opens it, like a click.
      if (!row || target !== titleButton(row.task.key)) return;
      event.preventDefault();
      if (!event.repeat) step(row.task, row.state);
    }
  };

  const chosen = rows.find(({ task }) => task.key === open);
  return (
    <BoardContext value={tools}>
      <main
        className={`board ${still ? 'still' : ''} ${seen ? '' : 'unseen-page'}`} aria-label="Task board" onKeyDown={keys} onPointerDown={drag}
        onFocus={(event) => setWhere(event.target.closest('.new') ? 'idea' : event.target.closest('.list') ? 'list' : null)}
        onBlur={(event) => { if (!event.relatedTarget) setWhere(null); }}
      >
        <Bar state={state} limit={limit ?? state.agents.limit} setAuto={(on) => bridge.ask({ do: 'auto', on })} setLimit={setLimit} />
        {state.autoOff && <p className="problem" role="alert">{state.autoOff}</p>}
        {state.problem && <p className="problem" role="alert">{state.problem}</p>}
        <Composer bridge={bridge} />
        <div className="list">
          <Glide still={still}>
            {groups.flatMap(({ name, entries }) => [
              <h2 key={name} data-glide={name}>
                {name} <span>{entries.filter((entry) => entry.state !== 'leaving').length || ''}</span>
                {name === 'Approved' && <Comparing state={state} again={() => bridge.ask({ do: 'compare' })} />}
                {name === 'Ideas' && state.auto && <span className="unapproved" {...tip('Not approved yet', 'Auto mode starts only what you have approved.')}>Auto mode does not start these</span>}
              </h2>,
              ...entries.map(({ task, state: shown }) => (
                <Row key={task.key} task={task} state={shown} open={open === task.key && shown !== 'leaving'} hinted={hinted === task.key} trouble={troubles[task.key]} point={setHovered} />
              )),
            ])}
          </Glide>
          {!groups.length && state !== NOTHING && !state.problem && <p className="empty">{state.done ? 'All done. Write down what comes next.' : 'Write down what should be different. No agent touches it before you approve it.'}</p>}
        </div>
        <footer>
          {where === 'idea' ? <><Key name="Enter" does="adds it" /><Key name={`${CTRL} Enter`} does="approves it, too" /><Key name={`${CTRL} V`} does="adds a screenshot" wide /></> : (
            <>{rows.length > 0 && <Key name="↑ ↓" does="choose" />}{chosen && <Key name="Enter" does={overLimit ? 'starts anyway' : (chosen.state === 'ask' && !chosen.task.answerable ? ENTER.working : ENTER[chosen.state]) ?? ''} />}{chosen?.state === 'ready' && ready.length > 1 && !overLimit && <Key name={`${ALT} ↑ ↓`} does="moves" />}{where && (overLimit || chosen?.state !== 'ready') && <Key name="Esc" does={overLimit ? 'cancels' : 'back'} />}</>
          )}
          {state !== NOTHING && (state.done ? <Archive done={state.done} bringBack={bringBack} /> : <span className="done">0 done</span>)}
        </footer>
        <p className="unseen" aria-live="polite">{news}</p>
        {presented && shown && (
          <Slides
            key={shown.task.key} task={shown.task} at={presented.at} go={(at) => setPresented({ ...presented, at })} seen={seen}
            close={() => setPresented(null)} accept={shown.state === 'check' ? () => step(shown.task, shown.state) : undefined} means={acceptMeans(shown.task, state.onAccept.how)}
          >
            <Reply task={shown.task} hint={HINTS[shown.state === 'check' ? 'check' : 'stuck']} />
          </Slides>
        )}
        <Tips on={groups} />
      </main>
    </BoardContext>
  );
}

/** As it is written on the keyboard; the page takes both everywhere. */
const CTRL = navigator.platform.startsWith('Mac') ? '⌘' : 'Ctrl';
const ALT = navigator.platform.startsWith('Mac') ? '⌥' : 'Alt';

const Key = ({ name, does, wide }: { name: string; does: string; wide?: boolean }) => <span className={wide ? 'key wide' : 'key'}><kbd>{name}</kbd> {does}</span>;

function Bar({ state, limit, setAuto, setLimit }: { state: BoardState; limit: number; setAuto: (on: boolean) => void; setLimit: (to: number) => void }) {
  const { active, most } = state.agents;
  if (!limit) return <header className="bar" />;
  return (
    <header className="bar">
      <label {...tip('Auto mode', 'Approved tasks start by themselves as soon as an agent is free.')}>
        <input type="checkbox" role="switch" checked={state.auto} onChange={(event) => setAuto(event.target.checked)} />
        Auto mode
      </label>
      <div className="agents" role="group" aria-label="Agents">
        <span className="count" {...tip('Agents', 'Each dot is an agent that can work at the same time. A filled one is at work. − and + change how many there are.')}>
          <span aria-hidden="true">{Array.from({ length: Math.min(Math.max(limit, active), most) }, (_, at) => <i key={at} className={at < active ? 'on' : ''} />)}</span>
          {active} of {limit} {limit === 1 ? 'agent' : 'agents'}
        </span>
        <span className="steps">
          <Step
            name="Fewer agents" path="M3 6h6" to={limit > 1 ? limit - 1 : null} set={setLimit}
            means={limit > 1 ? `Only ${limit - 1} may work at the same time. Those at work now go on until they are done.` : 'One is the least.'}
          />
          <Step
            name="More agents" path="M3 6h6M6 3v6" to={limit < most ? limit + 1 : null} set={setLimit}
            means={limit < most ? `Up to ${limit + 1} may work at the same time. They share the files of the project.` : `${most} are the most.`}
          />
        </span>
      </div>
      <AcceptMenu />
    </header>
  );
}

/** Changes the limit by one. Where it ends the button stays, so that it keeps the focus and can say why nothing happens. */
const Step = ({ name, means, path, to, set }: { name: string; means: string; path: string; to: number | null; set: (to: number) => void }) => (
  <button type="button" aria-label={name} aria-disabled={to === null} onClick={() => { if (to !== null) set(to); }} {...tip(name, means)}>
    <svg viewBox="0 0 12 12" aria-hidden="true"><path d={path} /></svg>
  </button>
);

/** Says that Claude is looking for tasks that depend on each other, or why it could not. */
function Comparing({ state, again }: { state: BoardState; again: () => void }) {
  if (state.comparing) {
    return <span className="comparing" role="status" {...tip('Which tasks depend on each other?', 'Claude reads the new ones and compares them with the others. Auto mode waits for that, 3 minutes at most.')}><i />Finding the order</span>;
  }
  if (!state.notCompared) return null;
  return <button type="button" className="comparing" onClick={again} {...tip('Look again', `Claude could not find out which tasks depend on each other, so only your order counts. ${state.notCompared}`)}>Order not checked</button>;
}

function Composer({ bridge }: { bridge: Bridge }) {
  const { places } = useBoard();
  const [text, setText] = useDraft('idea');
  const [trouble, setTrouble] = useState('');
  const [wanted, setWanted] = useState('');
  const place = (places.find(({ name }) => name === wanted) ?? places[0])?.name ?? '';
  const field = useRef<HTMLDivElement>(null);
  const add = async (approve: boolean) => {
    const idea = text.trim();
    if (!idea) return;
    setText('');
    setTrouble('');
    const known = new Set([...document.querySelectorAll<HTMLElement>('.row')].map((row) => row.dataset.glide));
    const answer = await bridge.ask({ do: 'add', text: idea, place, approve });
    if (!answer.ok) {
      setTrouble(answer.error);
      setText(idea);
      return;
    }
    requestAnimationFrame(() => [...document.querySelectorAll<HTMLElement>('.row')].find((row) => !known.has(row.dataset.glide))
      ?.scrollIntoView({ block: 'nearest', behavior: 'smooth' }));
  };
  return (
    <div className="new" ref={field}>
      <div className="box">
        <PictureField aria-label="New idea" placeholder="New idea, Enter adds it" value={text} write={setText} send={add} />
        {place && <Places chosen={place} choose={setWanted} />}
      </div>
      {trouble && <p className="trouble" role="alert">{trouble}</p>}
    </div>
  );
}

/** A task whose answer was not sent yet shows it again. */
const startModes = (drafts: Record<string, string>) => Object.fromEntries(Object.keys(drafts).flatMap((name): [string, Mode][] => {
  const [kind, key] = name.split(' ');
  return key && kind && (kind === 'reply' || kind === 'edit' || kind.startsWith('own:')) ? [[key, kind as Mode]] : [];
}));

/** The plugin keeps what is typed. It hears of it after a short pause, and before the page can disappear. */
function useDrafts(bridge: Bridge) {
  const tools = useMemo(() => {
    const texts = new Map(Object.entries(bridge.first.drafts));
    const waiting = new Map<string, number>();
    const flush = (name: string) => {
      window.clearTimeout(waiting.get(name));
      if (waiting.delete(name)) bridge.tell({ do: 'draft', name, text: texts.get(name) ?? '' });
    };
    return {
      readDraft: (name: string) => texts.get(name) ?? '',
      writeDraft: (name: string, text: string) => {
        texts.set(name, text);
        window.clearTimeout(waiting.get(name));
        waiting.set(name, window.setTimeout(() => flush(name), DRAFT_TIME));
      },
      flushDrafts: () => [...waiting.keys()].forEach(flush),
      // What the plugin still knows as a draft would keep them.
      dropPictures: (text: string) => {
        if (!PICTURE.test(text)) return;
        [...waiting.keys()].forEach(flush);
        bridge.tell({ do: 'drop', text });
      },
    };
  }, [bridge]);
  useEffect(() => {
    window.addEventListener('blur', tools.flushDrafts);
    return () => window.removeEventListener('blur', tools.flushDrafts);
  }, [tools]);
  return tools;
}

function useStill(look: Look) {
  const [wanted, setWanted] = useState(() => matchMedia('(prefers-reduced-motion: reduce)').matches);
  useEffect(() => {
    const query = matchMedia('(prefers-reduced-motion: reduce)');
    const follow = () => setWanted(query.matches);
    query.addEventListener('change', follow);
    return () => query.removeEventListener('change', follow);
  }, []);
  return wanted || look.still;
}

/** The size counts for the whole page, the menus on top of it included. */
function useLook(look: Look) {
  useLayoutEffect(() => {
    const { style } = document.documentElement;
    for (const [name, colour] of Object.entries(look.colours)) style.setProperty(`--${name}`, colour);
    style.setProperty('--font', `'${look.font}'`);
    style.setProperty('--mono', `'${look.mono}'`);
    style.fontSize = `${look.size}px`;
    style.colorScheme = look.dark ? 'dark' : 'light';
  }, [look]);
}
