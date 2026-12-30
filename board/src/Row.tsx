import { useRef, useState, type KeyboardEvent, type ReactNode } from 'react';
import type { OwnButton, Question, Task, TaskLink } from './bridge';
import { Field } from './Field';
import { Button, Buttons, Glyph, PlaceName, Places, restOf, Rich, Since, SureButton, titleOf, useBoard, useDraft, type Shown } from './parts';
import { Tiles } from './Slides';
import { tip } from './Tips';

const NAMES: Record<Shown, string> = {
  idea: 'Idea', ready: 'Approved', working: 'Working', ask: 'Has a question', check: 'Finished', stuck: 'Stuck', sent: 'Sent back', leaving: 'Accepted',
};
const MEANS: Record<Shown, string> = {
  idea: 'No agent touches it before you approve it.',
  ready: 'You want it, and it waits until you start it.',
  working: 'An agent is on it right now.',
  ask: 'The agent waits for your answer.',
  check: 'The agent says it is done. Try it, then accept it or send it back.',
  stuck: 'The agent cannot go on without your help.',
  sent: 'It waits with your message until you start it.',
  leaving: 'It is done.',
};
const STEPS: Partial<Record<Shown, string>> = { idea: 'Approve', ready: 'Start', check: 'Accept', ask: 'Answer', stuck: 'Answer', sent: 'Start' };

/** For a message to the agent. */
export const HINTS = { check: 'What is wrong or missing?', stuck: 'Your answer, or what to try next' };

const numbers = (links: TaskLink[]) => new Intl.ListFormat('en').format(links.map(({ number }) => `#${number}`));

/** When auto mode starts an approved task. */
function startOf({ held, links = [] }: Task) {
  if (held) return held;
  const after = links.filter(({ kind }) => kind === 'after');
  const apart = links.filter(({ kind, holds }) => kind === 'apart' && holds);
  if (after.length) return `Starts by itself once ${numbers(after)} ${after.length > 1 ? 'are' : 'is'} done.`;
  if (apart.length) return `Starts by itself once no agent works on ${numbers(apart)}.`;
  return 'Starts by itself as soon as an agent is free.';
}

/** What an approved task waits for. It can be removed: the user knows better. */
function Ties({ task }: { task: Task }) {
  const { act, hint } = useBoard();
  if (!task.links) return null;
  return (
    <ul className="ties">
      {task.links.map(({ kind, key, number, why }) => (
        <li key={key} onPointerEnter={() => hint(key)} onPointerLeave={() => hint(null)}>
          <span {...tip(
            kind === 'after' ? `Waits for #${number}` : `Not together with #${number}`,
            `${why ? `${why.charAt(0).toUpperCase()}${why.slice(1)}. ` : ''}Claude has found that out. ${kind === 'after' ? 'Auto mode starts it only when that one is done.' : 'Auto mode does not let two agents work on them at the same time.'}`,
          )}>{kind === 'after' ? 'After' : 'Not together with'} #{number}{why && `: ${why}`}</span>
          <button
            type="button" className="untie" aria-label={kind === 'after' ? `Do not wait for #${number}` : `Allow it together with #${number}`}
            {...tip(kind === 'after' ? 'Do not wait for it' : 'Allow both at once', 'Claude does not find it again unless one of the two texts changes.')}
            onClick={() => { hint(null); void act({ do: 'unlink', key: task.key, other: key }); }}
          ><svg viewBox="0 0 12 12" aria-hidden="true"><path d="M3 3l6 6M9 3l-6 6" /></svg></button>
        </li>
      ))}
    </ul>
  );
}

export function Row({ task, state, open, hinted, trouble, point }: {
  task: Task; state: Shown; open: boolean; hinted: boolean; trouble: string | undefined; point: (key: string | null) => void;
}) {
  const { auto, named, placeOf, step, toggle } = useBoard();
  const title = titleOf(task.text);
  // An open question has its answers right below, so there is no step to take first.
  const inPane = state === 'ask' && !task.answerable;
  const name = open && (state === 'ask' || state === 'stuck') ? undefined : inPane ? 'Show' : STEPS[state];
  return (
    <article
      className={`row ${state}`} data-glide={task.key} data-state={state} data-open={open ? '' : undefined} data-hinted={hinted ? '' : undefined}
      onPointerEnter={() => point(task.key)} onPointerLeave={() => point(null)}
    >
      <div className="head">
        <Glyph state={state} place={state === 'ready' ? placeOf(task.key) : undefined} name={NAMES[state]} means={
          state === 'ready' ? `${auto ? startOf(task) : MEANS.ready} Drag it to change the order.`
            : state === 'sent' && task.sent?.lost ? task.sent.lost
            : state === 'sent' && auto ? 'It goes on by itself as soon as an agent is free, before anything new.'
            : inPane ? `The agent ${task.permission ? 'asks to be allowed something' : 'has a question'}. You ${task.permission ? 'decide that' : 'answer it'} in its pane.` : MEANS[state]
        } />
        <button type="button" className="title" aria-expanded={open} onClick={() => toggle(task.key)}>
          <span className="unseen">{NAMES[state]}: </span><Rich text={title} links={false} />
        </button>
        {task.number !== null && (state === 'ready' || named.has(task.number)) && <span className="number">#{task.number}</span>}
        {state === 'working' && task.since !== undefined && <Since time={task.since} />}
        {name && (
          // The second click of a double click would start what the first one has approved.
          <Button main={open && state === 'check'} aria-label={`${name}: ${title}`} onClick={(event) => { if (event.detail < 2) step(task, state); }}>{name}</Button>
        )}
      </div>
      {state === 'ready' && <Ties task={task} />}
      {trouble && <p className="trouble" role="alert">{trouble}</p>}
      <div className="body" inert={!open}>
        <div className="inner"><Body task={task} state={state} /></div>
      </div>
    </article>
  );
}

function Body({ task, state }: { task: Task; state: Shown }) {
  const { act, auto, buttons, places, present, presenting, setMode, takeBack, tell, ...board } = useBoard();
  const { key } = task;
  // On top of the slides is the same field, and a text can only be written in one place.
  const mode = presenting ? null : board.mode;
  const more = restOf(task.text);
  const pressed = buttons.find(({ id }) => mode === `own:${id}`);
  const show = task.pane && <Button onClick={() => tell({ do: 'show', key, focus: true })}>Go to its pane</Button>;
  if (mode === 'edit' && (state === 'idea' || state === 'ready')) return <Editor task={task} />;
  return (
    <>
      <p className="quiet">{task.number && state !== 'ready' && `#${task.number} · `}<PlaceName place={places.find(({ name }) => name === task.place)} name={task.place} /></p>
      {more && <p className={task.said || task.questions ? 'quiet' : ''}><Rich text={more} /></p>}
      {state === 'idea' && (
        <>
          <p className="quiet">{task.hint ?? 'No agent touches it before you approve it.'}</p>
          <Buttons>
            <Button onClick={() => setMode('edit')}>Edit</Button>
            <SureButton question="Delete it for good?" onClick={() => act({ do: 'remove', key })}>Delete</SureButton>
          </Buttons>
        </>
      )}
      {state === 'ready' && (
        <>
          <p className="quiet">{auto ? startOf(task) : 'Waits until you start it.'}</p>
          <Buttons>
            <Button onClick={() => setMode('edit')}>Edit</Button>
            <Button onClick={() => act({ do: 'unapprove', key }, 'idea')}>Back to the ideas</Button>
          </Buttons>
        </>
      )}
      {(state === 'working' || state === 'ask') && task.sent && (
        <>
          <p className="quiet">{auto ? 'Your message goes out after that:' : 'After that, your message waits until you start it:'}</p>
          <p className="message"><Rich text={task.sent.message} /></p>
        </>
      )}
      {state === 'sent' && (
        <>
          {task.said && <p className="said"><Rich text={task.said} /></p>}
          {task.sent && <p className="message"><Rich text={task.sent.message} /></p>}
          {task.sent?.lost ? <p><Rich text={task.sent.lost} /></p>
            : <p className="quiet">{auto ? 'Goes on by itself as soon as an agent is free, before anything new.' : 'Waits with your message until you start it.'}</p>}
          <Buttons>
            <Button onClick={() => takeBack(task)}>Take back</Button>
            {show}
          </Buttons>
        </>
      )}
      {state === 'working' && (
        <Buttons>
          {show}
          <SureButton question="Stop it? Its files stay as they are." onClick={() => act({ do: 'back', key }, 'ready')}>Stop</SureButton>
        </Buttons>
      )}
      {state === 'ask' && (!task.answerable
        ? (
          <>
            {task.questions?.map(({ question }) => <p key={question}><Rich text={question} /></p>)}
            {task.permission && <p><Rich text={task.permission} /></p>}
            <Buttons><Button main onClick={() => tell({ do: 'show', key, focus: true })}>{task.permission ? 'Decide in its pane' : 'Answer in its pane'}</Button></Buttons>
          </>
        )
        : <Questions key={JSON.stringify(task.questions)} task={task} questions={task.questions ?? []}>{task.pane && (
          <Button className="bare" onClick={() => tell({ do: 'show', key, focus: true })}>Answer in the pane</Button>
        )}</Questions>)}
      {state === 'ask' && task.aside && <p className="quiet">If you are away, it is set aside after two minutes and the next task begins. You can still answer then.</p>}
      {(state === 'check' || state === 'leaving') && (
        <>
          {task.said && <p className="said"><Rich text={task.said} /></p>}
          <Tiles task={task} />
          {mode === 'reply' ? <Reply task={task} hint={HINTS.check} />
            : pressed ? <Reply key={pressed.id} task={task} button={pressed} hint="Anything to add? Enter sends it" />
              : mode?.startsWith('set:') ? <ButtonForm key={mode} id={mode.slice(4)} /> : (
                <Buttons>
                  {task.slides && <Button onClick={() => present(key, 0)}>Show the slides</Button>}
                  <Button onClick={() => setMode('reply')}>Send back</Button>
                  {buttons.map(({ id, name, prompt }) => <Button key={id} onClick={() => setMode(`own:${id}`)} {...tip(name, prompt)}>{name}</Button>)}
                  {show}
                  <Button className="bare" onClick={() => setMode('set:')} {...tip('A button of your own', 'It sends the agent a prompt you use often, such as /submit.')}>+ Button</Button>
                </Buttons>
              )}
        </>
      )}
      {state === 'stuck' && (
        <>
          {task.said && <p className="said"><Rich text={task.said} /></p>}
          <Tiles task={task} />
          {!presenting && (task.questions && mode !== 'reply' ? (
            <Questions key={JSON.stringify(task.questions)} task={task} questions={task.questions}>
              <Button onClick={() => act({ do: 'back', key }, 'ready')}>Put back</Button>
              {show}
            </Questions>
          ) : (
            <Reply task={task} hint={HINTS.stuck}>
              <Button onClick={() => act({ do: 'back', key }, 'ready')}>Put back</Button>
              {show}
            </Reply>
          ))}
        </>
      )}
    </>
  );
}

/** What a button of the user sends. A command such as `/submit` takes what follows on its own line. */
const promptOf = ({ prompt }: OwnButton, more: string) => [prompt, more.trim()].filter(Boolean).join(/^\/\S+[^\n]*$/.test(prompt) ? ' ' : '\n\n');

interface ReplyProps { task: Task; hint: string; button?: OwnButton; children?: ReactNode }

/** A message to the agent that has worked on it. A [button] of the user brings its prompt, so there is nothing to write. */
export function Reply({ task, hint, button, children }: ReplyProps) {
  const { act, mode, setMode, writeDraft } = useBoard();
  const name = `${button ? `own:${button.id}` : 'reply'} ${task.key}`;
  const [text, setText] = useDraft(name);
  const send = async () => {
    const message = button ? promptOf(button, text) : text;
    if (!message.trim()) return;
    const was = mode;
    setMode(null);
    if (await act({ do: 'reply', key: task.key, message }, 'sent')) writeDraft(name, '');
    else setMode(was);
  };
  return (
    <>
      {button && <p className="quiet">Sends <Rich text={/^\/\S+$/.test(button.prompt) ? `\`${button.prompt}\`` : button.prompt} /></p>}
      <Field autoFocus={mode !== null} aria-label={hint} placeholder={hint} value={text} onChange={(event) => setText(event.target.value)} send={send} />
      <Buttons>
        <Button main disabled={!button && !text.trim()} onClick={send}>{button?.name ?? 'Send'}</Button>
        {children ?? <Button onClick={() => setMode(null)}>Cancel</Button>}
        {button && <Button className="bare" onClick={() => setMode(`set:${button.id}`)}>Change this button</Button>}
      </Buttons>
    </>
  );
}

/** Makes a button of the user, or changes the one with this [id]. */
function ButtonForm({ id }: { id: string }) {
  const { buttons, setButtons, setMode, writeDraft } = useBoard();
  const old = buttons.find((button) => button.id === id);
  const [name, setName] = useDraft(`button-name ${id}`, old?.name);
  const [prompt, setPrompt] = useDraft(`button-prompt ${id}`, old?.prompt);
  const [sure, setSure] = useState(false);
  const field = useRef<HTMLDivElement>(null);
  const complete = name.trim() && prompt.trim();
  const close = () => {
    writeDraft(`button-name ${id}`, '');
    writeDraft(`button-prompt ${id}`, '');
    setMode(null);
  };
  const save = () => {
    if (!complete) return field.current?.querySelector<HTMLElement>(name.trim() ? 'textarea' : 'input')?.focus();
    const made = { id: old?.id ?? Date.now().toString(36), name: name.trim(), prompt: prompt.trim() };
    setButtons(old ? buttons.map((button) => (button === old ? made : button)) : [...buttons, made]);
    close();
  };
  return (
    <div className="form" ref={field}>
      <label>
        Name of the button
        <input
          autoFocus maxLength={24} spellCheck={false} placeholder="Submit" value={name} onChange={(event) => setName(event.target.value)}
          onKeyDown={(event) => { if (event.key === 'Enter' && !event.nativeEvent.isComposing) { event.preventDefault(); save(); } }}
        />
      </label>
      <label>
        What it sends to the agent
        <Field placeholder="/submit" value={prompt} onChange={(event) => setPrompt(event.target.value)} send={save} />
      </label>
      <Buttons>
        <Button main disabled={!complete} onClick={save}>{old ? 'Save' : 'Add the button'}</Button>
        <Button onClick={close}>Cancel</Button>
        {old && (
          <Button bad={sure} onBlur={() => setSure(false)} onClick={() => {
            setSure(!sure);
            if (!sure) return;
            setButtons(buttons.filter((button) => button !== old));
            close();
          }}>{sure ? 'Delete this button?' : 'Delete'}</Button>
        )}
      </Buttons>
      <p className="quiet">For every finished task in this project. Only you have it, it is not written into the project.</p>
    </div>
  );
}

function Editor({ task }: { task: Task }) {
  const { act, places, setMode, writeDraft } = useBoard();
  const name = `edit ${task.key}`;
  const [text, setText] = useDraft(name, task.text);
  const [wanted, setWanted] = useState(task.place);
  const place = places.some(({ name }) => name === wanted) ? wanted : task.place;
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
        <Places chosen={place} choose={setWanted} />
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
    if (await act({ do: 'answer', key: task.key, answers: Object.fromEntries(all) }, task.state === 'stuck' ? 'sent' : 'working')) questions.forEach((_, at) => writeDraft(`answer ${task.key} ${at}`, ''));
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
          <p><Rich text={question.question} /></p>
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
