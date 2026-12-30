import { useId, useRef, useState, type KeyboardEvent } from 'react';
import type { OnAccept, Task } from './bridge';
import { Field } from './Field';
import { Button, Buttons, useBoard, useDraft } from './parts';
import { tip } from './Tips';

interface Choice { how: OnAccept; name: string; means: string; /** What its agent does, after "its agent". */ does: string }

const CHOICES: Choice[] = [
  { how: 'archive', name: 'Only archive it', does: '', means: 'The changes stay as the agent has left them. Whether it commits is up to the rules of the project, such as its CLAUDE.md.' },
  { how: 'commit', name: 'Commit the changes', does: 'commits the changes', means: 'Agents leave their changes open, and commit them once you have accepted them.' },
  { how: 'merge', name: 'Merge its pull request', does: 'merges the pull request', means: 'Every agent works in a worktree of its own and opens a pull request, which it merges once you have accepted it. Counts for tasks that start from now on.' },
  { how: 'own', name: 'Your own prompt', does: 'carries out your prompt', means: 'Its agent gets what you write down, for example /submit.' },
];
const choice = (how: OnAccept) => CHOICES.find((one) => one.how === how) ?? CHOICES[0]!;

export const doesOnAccept = (how: OnAccept) => choice(how).does;

/** What Accept does with a finished task, in one sentence. */
export function acceptMeans(task: Task, how: OnAccept) {
  if (how === 'archive') return 'Accept only takes it to the archive. Its changes stay as they are.';
  if (task.elsewhere) return 'No agent on this computer has worked on it, so Accept only takes it to the archive.';
  return `When you accept it, its agent ${choice(how).does}. Then it goes to the archive.`;
}

/** What happens once a task is accepted: a small button with a list, for the whole project. */
export function AcceptMenu() {
  const { onAccept, ask } = useBoard();
  const id = useId();
  const menu = useRef<HTMLDivElement>(null);
  const button = useRef<HTMLButtonElement>(null);
  const [open, setOpen] = useState(false);
  const [writing, setWriting] = useState(false);
  const [trouble, setTrouble] = useState('');
  const now = choice(onAccept.how);

  const entries = () => [...(menu.current?.querySelectorAll<HTMLElement>('[data-entry]') ?? [])];
  const close = () => {
    menu.current?.hidePopover();
    button.current?.focus();
  };
  const backToList = () => {
    setWriting(false);
    setTrouble('');
    requestAnimationFrame(() => entries().at(-1)?.focus());
  };
  const set = async (how: OnAccept, prompt?: string) => {
    const answer = await ask({ do: 'onAccept', how, ...(prompt !== undefined && { prompt }) });
    if (answer.ok) close();
    else setTrouble(answer.error);
    return answer.ok;
  };
  const pick = (how: OnAccept) => { if (how === 'own') setWriting(true); else void set(how); };
  const keys = (event: KeyboardEvent<HTMLElement>) => {
    event.stopPropagation();
    if (event.defaultPrevented) return;
    const all = entries();
    const at = all.indexOf(document.activeElement as HTMLElement);
    const to = writing ? undefined : { ArrowDown: at + 1, ArrowUp: at - 1, Home: 0, End: all.length - 1 }[event.key];
    if (event.key === 'Escape') { if (writing) backToList(); else close(); }
    else if (to !== undefined) all[(to + all.length) % all.length]?.focus();
    else if (!writing && at >= 0 && (event.key === 'Enter' || event.key === ' ')) pick(CHOICES[at]!.how);
    else return;
    event.preventDefault();
  };
  return (
    <div className="on-accept">
      <button
        ref={button} type="button" popoverTarget={id} aria-haspopup="listbox" aria-expanded={open}
        onKeyDown={(event) => { if (event.key === 'Enter' || event.key === ' ') event.stopPropagation(); }}
        {...tip('When you accept a task', now.means)}
      >
        {/* Not the button itself: its tip needs a name there of its own. */}
        <span style={{ anchorName: `--${CSS.escape(id)}` }}>When you accept:</span> <b>{now.name}</b><svg viewBox="0 0 10 6" aria-hidden="true"><path d="M1 1l4 4 4-4" /></svg>
      </button>
      <div
        ref={menu} id={id} popover="auto" className="menu wide" style={{ positionAnchor: `--${CSS.escape(id)}` }} onKeyDown={keys}
        onToggle={(event) => {
          // The suggestions of a field in it open and close as well.
          if (event.target !== event.currentTarget) return;
          const opens = event.newState === 'open';
          setOpen(opens);
          setWriting(false);
          setTrouble('');
          if (opens) entries()[CHOICES.indexOf(now)]?.focus();
        }}
      >
        {writing ? <OwnPrompt save={(prompt) => set('own', prompt)} close={backToList} /> : (
          <ul role="listbox" aria-label="When you accept a task">
            {CHOICES.map(({ how, name, means }) => (
              <li key={how} role="option" data-entry tabIndex={-1} aria-selected={how === now.how} onClick={() => pick(how)}>
                <span>{name}{how === 'own' && '…'}<small>{how === 'own' && onAccept.prompt ? onAccept.prompt : means}</small></span>
              </li>
            ))}
          </ul>
        )}
        {trouble && <p className="trouble" role="alert">{trouble}</p>}
      </div>
    </div>
  );
}

function OwnPrompt({ save, close }: { save: (prompt: string) => Promise<boolean>; close: () => void }) {
  const { onAccept, writeDraft } = useBoard();
  const [text, setText] = useDraft('on-accept', onAccept.prompt);
  const done = () => {
    writeDraft('on-accept', '');
    close();
  };
  const send = async () => { if (text.trim() && await save(text.trim())) writeDraft('on-accept', ''); };
  return (
    <div className="form note">
      <label>
        What the agent gets once you have accepted its task
        <Field autoFocus placeholder="/submit" value={text} onChange={(event) => setText(event.target.value)} send={send} />
      </label>
      <p className="quiet">The task goes to the archive once the agent has reported that this is done. Only you have it, it is not written into the project.</p>
      <Buttons>
        <Button main disabled={!text.trim()} onClick={send}>Use it</Button>
        <Button onClick={done}>Cancel</Button>
      </Buttons>
    </div>
  );
}
