import { useState, type KeyboardEvent, type ReactNode } from 'react';
import type { Question, Task } from './bridge';
import { Button, Field, Glyph, Places, restOf, Rich, Since, SureButton, titleOf, useBoard, useDraft, type Shown } from './parts';

const NAMES: Record<Shown, string> = {
  idea: 'Idea', ready: 'Approved', working: 'Working', ask: 'Has a question', check: 'Finished', stuck: 'Stuck', leaving: 'Accepted',
};
const STEPS: Partial<Record<Shown, string>> = { idea: 'Approve', ready: 'Start', check: 'Accept', ask: 'Answer', stuck: 'Answer' };

export function Row({ task, state, open, trouble, point }: {
  task: Task; state: Shown; open: boolean; trouble: string | undefined; point: (key: string | null) => void;
}) {
  const { step, toggle } = useBoard();
  const title = titleOf(task.text);
  // An open question has its answers right below, so there is no step to take first.
  const name = state === 'ask' && task.permission ? 'Show' : open && (state === 'ask' || state === 'stuck') ? undefined : STEPS[state];
  return (
    <article
      className={`row ${state}`} data-glide={task.key} data-state={state} data-open={open ? '' : undefined}
      onPointerEnter={() => point(task.key)} onPointerLeave={() => point(null)}
    >
      <div className="head">
        <Glyph state={state} />
        <button type="button" className="title" aria-expanded={open} onClick={() => toggle(task.key)}>
          <span className="unseen">{NAMES[state]}: </span><Rich text={title} />
        </button>
        {state === 'working' && task.since !== undefined && <Since time={task.since} />}
        {name && (
          // The second click of a double click would start what the first one has approved.
          <Button main={open && state === 'check'} aria-label={`${name}: ${title}`} onClick={(event) => { if (event.detail < 2) step(task, state); }}>{name}</Button>
        )}
      </div>
      {trouble && <p className="trouble" role="alert">{trouble}</p>}
      <div className="body" inert={!open}>
        <div className="inner"><Body task={task} state={state} /></div>
      </div>
    </article>
  );
}

function Body({ task, state }: { task: Task; state: Shown }) {
  const { act, auto, mode, setMode, tell } = useBoard();
  const { key } = task;
  const more = restOf(task.text);
  const show = task.pane && <Button onClick={() => tell({ do: 'show', key, focus: true })}>Go to its pane</Button>;
  if (mode === 'edit' && (state === 'idea' || state === 'ready')) return <Editor task={task} />;
  return (
    <>
      <p className="quiet">{[task.number && `#${task.number}`, task.place].filter(Boolean).join(' · ')}</p>
      {more && <p className={task.said || task.questions ? 'quiet' : ''}><Rich text={more} /></p>}
      {state === 'idea' && (
        <>
          <p className="quiet">No agent touches it before you approve it.</p>
          <Buttons>
            <Button onClick={() => setMode('edit')}>Edit</Button>
            <SureButton question="Delete it for good?" onClick={() => act({ do: 'remove', key })}>Delete</SureButton>
          </Buttons>
        </>
      )}
      {state === 'ready' && (
        <>
          <p className="quiet">{auto ? 'Starts by itself as soon as an agent is free.' : 'Waits until you start it.'}</p>
          <Buttons>
            <Button onClick={() => setMode('edit')}>Edit</Button>
            <Button onClick={() => act({ do: 'unapprove', key }, 'idea')}>Back to the ideas</Button>
          </Buttons>
        </>
      )}
      {state === 'working' && (
        <Buttons>
          {show}
          <SureButton question="Stop it? Its files stay as they are." onClick={() => act({ do: 'back', key }, 'ready')}>Stop</SureButton>
        </Buttons>
      )}
      {state === 'ask' && (task.permission
        ? <><p>It asks to be allowed: <Rich text={task.permission} /></p><Buttons>{show}</Buttons></>
        : <Questions key={JSON.stringify(task.questions)} task={task} questions={task.questions ?? []}>{task.pane && (
          <Button className="bare" onClick={() => tell({ do: 'show', key, focus: true })}>Answer in the pane</Button>
        )}</Questions>)}
      {(state === 'check' || state === 'leaving') && (
        <>
          {task.said && <p className="said"><Rich text={task.said} /></p>}
          {mode === 'reply' ? <Reply task={task} hint="What is wrong or missing?" /> : (
            <Buttons><Button onClick={() => setMode('reply')}>Send back</Button>{show}</Buttons>
          )}
        </>
      )}
      {state === 'stuck' && (
        <>
          {task.said && <p className="said"><Rich text={task.said} /></p>}
          <Reply task={task} hint="Your answer, or what to try next">
            <Button onClick={() => act({ do: 'back', key }, 'ready')}>Put back</Button>
            {show}
          </Reply>
        </>
      )}
    </>
  );
}

const Buttons = ({ children }: { children: ReactNode }) => <div className="buttons">{children}</div>;

/** A message to the agent that has worked on it. */
function Reply({ task, hint, children }: { task: Task; hint: string; children?: ReactNode }) {
  const { act, mode, setMode, writeDraft } = useBoard();
  const name = `reply ${task.key}`;
  const [text, setText] = useDraft(name);
  const send = async () => {
    if (!text.trim()) return;
    const was = mode;
    setMode(null);
    if (await act({ do: 'reply', key: task.key, message: text }, 'working')) writeDraft(name, '');
    else setMode(was);
  };
  return (
    <>
      <Field autoFocus={mode === 'reply'} aria-label={hint} placeholder={hint} value={text} onChange={(event) => setText(event.target.value)} send={send} />
      <Buttons>
        <Button main disabled={!text.trim()} onClick={send}>Send</Button>
        {children ?? <Button onClick={() => setMode(null)}>Cancel</Button>}
      </Buttons>
    </>
  );
}

function Editor({ task }: { task: Task }) {
  const { act, setMode, writeDraft } = useBoard();
  const name = `edit ${task.key}`;
  const [text, setText] = useDraft(name, task.text);
  const [place, setPlace] = useState(task.place);
  const close = () => {
    writeDraft(name, '');
    setMode(null);
  };
  const save = async () => {
    if (text.trim() && await act({ do: 'edit', key: task.key, text: text.trim(), place })) close();
  };
  return (
    <>
      <Field autoFocus aria-label="Text of the task" value={text} onChange={(event) => setText(event.target.value)} send={save} />
      <Buttons>
        <Button main disabled={!text.trim()} onClick={save}>Save</Button>
        <Button onClick={close}>Cancel</Button>
        <Places chosen={place} choose={setPlace} />
      </Buttons>
    </>
  );
}

const RECOMMENDED = / \(recommended\)$/i;

/** What an agent asks, with its choices. A single one is answered with one click. */
function Questions({ task, questions, children }: { task: Task; questions: Question[]; children: ReactNode }) {
  const { act, writeDraft } = useBoard();
  const [chosen, setChosen] = useState<Record<string, string[]>>({});
  const [first] = questions;
  const atOnce = questions.length === 1 && first && !first.multiSelect;
  const send = async (answers: Record<string, string[]>) => {
    const all = questions.map(({ question }) => [question, (answers[question] ?? []).join(', ')] as const);
    if (all.some(([, answer]) => !answer)) return;
    if (await act({ do: 'answer', key: task.key, answers: Object.fromEntries(all) }, 'working')) questions.forEach((_, at) => writeDraft(`answer ${task.key} ${at}`, ''));
  };
  const choose = ({ question, multiSelect }: Question, label: string) => {
    const now = chosen[question] ?? [];
    const next = { ...chosen, [question]: !multiSelect ? [label] : now.includes(label) ? now.filter((one) => one !== label) : [...now, label] };
    setChosen(next);
    if (atOnce) void send(next);
  };
  return (
    <>
      {questions.map((question, at) => (
        <div key={question.question} className="question" role="group" aria-label={question.question} onKeyDown={walk}>
          <p>{question.question}</p>
          <div className={question.options.some((option) => option.description) ? 'choices tall' : 'choices'}>
            {question.options.map(({ label, description }) => (
              <Button
                key={label} data-choice main={atOnce && RECOMMENDED.test(label)}
                aria-pressed={atOnce ? undefined : (chosen[question.question] ?? []).includes(label)} onClick={() => choose(question, label)}
              >
                <span>{label.replace(RECOMMENDED, '')}</span>{description && <small>{description}</small>}
              </Button>
            ))}
          </div>
          <OwnAnswer name={`answer ${task.key} ${at}`} send={(text) => {
            const next = { ...chosen, [question.question]: [text] };
            setChosen(next);
            void send(next);
          }} />
        </div>
      ))}
      <Buttons>
        {!atOnce && <Button main disabled={questions.some(({ question }) => !chosen[question]?.length)} onClick={() => send(chosen)}>Send the answers</Button>}
        {children}
      </Buttons>
    </>
  );
}

function OwnAnswer({ name, send }: { name: string; send: (text: string) => void }) {
  const [text, setText] = useDraft(name);
  return (
    <Field
      data-choice aria-label="An answer of your own" placeholder="Or an answer of your own" value={text}
      onChange={(event) => setText(event.target.value)} send={() => text.trim() && send(text.trim())}
    />
  );
}

/** The arrows go through the choices before they leave the question. */
function walk(event: KeyboardEvent<HTMLElement>) {
  if (event.key !== 'ArrowDown' && event.key !== 'ArrowUp') return;
  const all = [...(event.currentTarget.parentElement?.querySelectorAll<HTMLElement>('[data-choice]') ?? [])];
  const next = all[all.indexOf(document.activeElement as HTMLElement) + (event.key === 'ArrowDown' ? 1 : -1)];
  if (event.key === 'ArrowDown' && !next) return;
  event.preventDefault();
  event.stopPropagation();
  (next ?? event.currentTarget.closest('.row')?.querySelector<HTMLElement>('.title'))?.focus();
}
