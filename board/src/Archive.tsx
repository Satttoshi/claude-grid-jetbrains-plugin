import { useCallback, useEffect, useId, useRef, useState, type KeyboardEvent } from 'react';
import type { Archived } from './bridge';
import { Button, Link, restOf, Rich, titleOf, useBoard } from './parts';
import { tip } from './Tips';

const NO_TASKS: Archived[] = [];

/** `2026-12-31` as people say it. */
function dayOf(day: string) {
  const date = new Date(`${day}T00:00`);
  const today = new Date();
  const ago = Math.round((new Date(today.getFullYear(), today.getMonth(), today.getDate()).getTime() - date.getTime()) / 86_400_000);
  if (ago === 0) return 'Today';
  if (ago === 1) return 'Yesterday';
  return date.toLocaleDateString('en-GB', { day: 'numeric', month: 'short', ...(date.getFullYear() !== today.getFullYear() && { year: 'numeric' }) });
}

/** How many tasks were accepted: a small button with a list of them, where each can be brought back. That says why, if it is refused. */
export function Archive({ done, bringBack }: { done: number; bringBack: (task: Archived) => Promise<string | null> }) {
  const { ask } = useBoard();
  const id = useId();
  const menu = useRef<HTMLDivElement>(null);
  const button = useRef<HTMLButtonElement>(null);
  const [shown, setShown] = useState(false);
  /** Null until the plugin has read them. */
  const [tasks, setTasks] = useState<Archived[] | null>(null);
  const [open, setOpen] = useState<string | null>(null);
  const [trouble, setTrouble] = useState('');
  const busy = useRef(false);

  const load = useCallback(async () => {
    const answer = await ask({ do: 'archive' });
    if (answer.ok) setTasks(answer.archive ?? NO_TASKS);
    else setTrouble(answer.error);
  }, [ask]);
  // Also when an agent is through with an accepted task while the list is open.
  useEffect(() => { if (shown) void load(); }, [shown, done, load]);

  const close = () => {
    menu.current?.hidePopover();
    button.current?.focus();
  };
  const back = async (task: Archived) => {
    if (busy.current) return;
    busy.current = true;
    setTrouble('');
    const refusal = await bringBack(task);
    busy.current = false;
    if (refusal === null) return menu.current?.hidePopover();
    setTrouble(refusal);
    void load();
  };
  const keys = (event: KeyboardEvent<HTMLElement>) => {
    event.stopPropagation();
    if (event.key === 'Escape') close();
    else {
      const all = [...(menu.current?.querySelectorAll<HTMLElement>('.title') ?? [])];
      const at = all.findIndex((title) => title.closest('li')?.contains(document.activeElement));
      const to = { ArrowDown: at + 1, ArrowUp: at - 1, Home: 0, End: all.length - 1 }[event.key];
      if (to === undefined || !all.length) return;
      all[(to + all.length) % all.length]?.focus();
    }
    event.preventDefault();
  };
  return (
    // Not the button itself: its tip needs a name there of its own.
    <div className="done" style={{ anchorName: `--${CSS.escape(id)}` }}>
      <button
        ref={button} type="button" popoverTarget={id} aria-expanded={shown} {...tip('What you have accepted', 'Look at it again, or bring back what is not done after all.')}
        onKeyDown={(event) => { if (event.key === 'Enter' || event.key === ' ') event.stopPropagation(); }}
      >
        {done} done<svg viewBox="0 0 10 6" aria-hidden="true"><path d="M1 5l4-4 4 4" /></svg>
      </button>
      <div
        ref={menu} id={id} popover="auto" className="archive" role="dialog" aria-label="What you have accepted" tabIndex={-1} style={{ positionAnchor: `--${CSS.escape(id)}` }} onKeyDown={keys}
        onToggle={(event) => {
          const opens = event.newState === 'open';
          setShown(opens);
          setOpen(null);
          setTrouble('');
          if (!opens) setTasks(null);
          // Somebody may have chosen a task already.
          else if (!menu.current?.contains(document.activeElement)) menu.current?.focus();
        }}
      >
        {trouble && <p className="trouble" role="alert">{trouble}</p>}
        {!tasks && !trouble && <p className="quiet">Reading the archive…</p>}
        {tasks && (
          <ul>
            {tasks.map((task) => <Entry key={task.key} task={task} open={open === task.key} toggle={() => setOpen(open === task.key ? null : task.key)} back={() => back(task)} />)}
          </ul>
        )}
        {tasks && done > tasks.length && <p className="quiet">These are the last {tasks.length}. All {done} are in the file <code>ARCHIVE.md</code>, next to the task list.</p>}
      </div>
    </div>
  );
}

function Entry({ task, open, toggle, back }: { task: Archived; open: boolean; toggle: () => void; back: () => void }) {
  const { number, place, day, text, said, pullRequest } = task;
  const more = restOf(text);
  return (
    <li data-open={open ? '' : undefined}>
      <div>
        <button type="button" className="title" aria-expanded={open} onClick={toggle}><Rich text={titleOf(text)} links={false} /></button>
        <p className="quiet">
          {[day && dayOf(day), number && `#${number}`, place].filter(Boolean).join(' · ')}{pullRequest && <> · <Link url={pullRequest.url}>{pullRequest.name}</Link></>}
        </p>
      </div>
      <Button aria-label={`Bring back: ${titleOf(text)}`} onClick={back} {...tip('Bring back', 'It waits for you again, as before you accepted it. What its agent has changed, committed or merged stays as it is.')}>Bring back</Button>
      {open && (more || said) && (
        <div className="more">
          {more && <p className={said ? 'quiet' : ''}><Rich text={more} /></p>}
          {said && <p><Rich text={said} /></p>}
        </div>
      )}
    </li>
  );
}
