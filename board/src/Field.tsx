import { useEffect, useId, useLayoutEffect, useMemo, useRef, useState, type KeyboardEvent, type TextareaHTMLAttributes } from 'react';
import type { Skill } from './bridge';
import { useBoard } from './parts';

/** Where a text names a skill or a command: at its start or after a space, so that a path is none. Or a picture, as `MENTION`. */
export const NAMED = /((?<!\S)\/[\w:./-]*\w|\[Image #\d{1,3}\])/;
const TYPED = /(?<!\S)\/[\w:./-]*$/;

/**
 * The best ones first: those that start like that, then those with a part that does, then those that have it anywhere. Those
 * that are equally good stay in the order in which they came, with the skills of Claude Code's plugins last.
 */
function search(skills: Skill[], word: string) {
  const wanted = word.slice(1).toLowerCase();
  const rank = ({ name, means }: Skill) => {
    const at = name.toLowerCase().indexOf(wanted);
    if (at === 0) return 0;
    if (at > 0) return /\w/.test(name[at - 1] ?? '') ? 2 : 1;
    return wanted.length > 2 && means.toLowerCase().includes(wanted) ? 3 : 4;
  };
  const found = skills.map((skill) => ({ skill, rank: rank(skill) })).filter((one) => one.rank < 4)
    .sort((a, b) => a.rank - b.rank).map((one) => one.skill);
  // Nothing is left to choose once it is written.
  return found.length === 1 && found[0]?.name.toLowerCase() === wanted ? [] : found;
}

/**
 * Grows with its text. Enter sends, Shift+Enter starts a new line. `/` suggests the skills a session has, and those that exist
 * are marked, as is what stands for one of the [pictures].
 */
export function Field({ send, onKeyDown, pictures, ...props }: TextareaHTMLAttributes<HTMLTextAreaElement> & { value: string; send: (more: boolean) => void; pictures?: string[] }) {
  const { skills, tell } = useBoard();
  const id = useId();
  const field = useRef<HTMLTextAreaElement>(null);
  const behind = useRef<HTMLDivElement>(null);
  const list = useRef<HTMLUListElement>(null);
  /** The command that is being typed. */
  const [word, setWord] = useState<string | null>(null);
  const [at, setAt] = useState(0);
  const found = useMemo(() => (word === null ? [] : search(skills, word)), [skills, word]);
  const parts = useMemo(() => {
    const known = new Set([...skills.map(({ name }) => `/${name}`), ...(pictures ?? [])]);
    const all = props.value.split(NAMED);
    return all.some((part) => known.has(part)) ? all.map((part, index) => (known.has(part) ? <mark key={index}>{part}</mark> : part)) : null;
  }, [skills, pictures, props.value]);

  const wordAtCursor = () => {
    const { value, selectionStart, selectionEnd } = field.current!;
    return selectionStart === selectionEnd ? (TYPED.exec(value.slice(0, selectionStart))?.[0] ?? null) : null;
  };
  const typed = () => {
    const now = wordAtCursor();
    // They may have changed since the last time.
    if (now !== null && word === null) tell({ do: 'skills' });
    setWord(now);
    // Who has written a whole name wants to send it; the longer ones are still there for the arrow keys.
    setAt(skills.some(({ name }) => `/${name}` === now) ? -1 : 0);
  };
  const take = (skill: Skill | undefined) => {
    if (!skill || word === null || !field.current) return;
    const { value, selectionStart } = field.current;
    field.current.focus();
    field.current.setSelectionRange(selectionStart - word.length, selectionStart);
    // The only way that leaves the text to Ctrl+Z.
    document.execCommand('insertText', false, `/${skill.name}${/^\s/.test(value.slice(selectionStart)) ? '' : ' '}`);
    setWord(null);
  };

  const open = found.length > 0;
  useLayoutEffect(() => {
    if (open !== list.current?.matches(':popover-open')) list.current?.togglePopover(open);
  }, [open]);
  useEffect(() => { list.current?.children[at]?.scrollIntoView({ block: 'nearest' }); }, [at, found]);
  // Whoever opens a text goes on at its end, and what is pasted belongs there.
  useEffect(() => { if (props.autoFocus) field.current?.setSelectionRange(field.current.value.length, field.current.value.length); }, []);
  // The marks lie behind the text, in lines of the same length.
  useLayoutEffect(() => {
    if (!behind.current || !field.current) return;
    behind.current.style.width = `${field.current.clientWidth}px`;
    behind.current.scrollTop = field.current.scrollTop;
  });

  const keys = (event: KeyboardEvent<HTMLTextAreaElement>) => {
    onKeyDown?.(event);
    if (event.defaultPrevented || event.nativeEvent.isComposing) return;
    if (open) {
      const step = { ArrowDown: 1, ArrowUp: -1 }[event.key];
      const takes = event.key === 'Tab' || (event.key === 'Enter' && !event.shiftKey);
      if (step) setAt((at + step + found.length) % found.length);
      else if (takes && at >= 0) take(found[at]);
      else if (event.key === 'Escape') setWord(null);
      if (step || (takes && at >= 0) || event.key === 'Escape') {
        event.preventDefault();
        event.stopPropagation();
        return;
      }
    }
    const { value, selectionStart, selectionEnd } = event.currentTarget;
    if (event.key === 'Enter' && !event.shiftKey) {
      event.preventDefault();
      setWord(null);
      if (!event.repeat) send(event.ctrlKey || event.metaKey);
    }
    // Within a text of several lines the arrows belong to the text.
    const inside = event.key === 'ArrowUp' ? value.slice(0, selectionStart).includes('\n') : value.slice(selectionEnd).includes('\n');
    if ((event.key === 'ArrowUp' || event.key === 'ArrowDown') && inside) event.stopPropagation();
  };
  return (
    <div className="field">
      {parts && <div ref={behind} className="behind" aria-hidden="true">{parts}</div>}
      <textarea
        ref={field} rows={1} spellCheck={false} {...props} onKeyDown={keys} style={{ anchorName: `--${CSS.escape(id)}` }}
        onInput={typed} onSelect={() => { if (word !== null && wordAtCursor() !== word) setWord(null); }} onBlur={() => setWord(null)}
        onScroll={(event) => { if (behind.current) behind.current.scrollTop = event.currentTarget.scrollTop; }}
        aria-autocomplete="list" aria-controls={open ? id : undefined} aria-activedescendant={open && at >= 0 ? `${id}${at}` : undefined}
      />
      <ul ref={list} id={id} popover="manual" className="skills" role="listbox" aria-label="Skills" style={{ positionAnchor: `--${CSS.escape(id)}` }}>
        {found.map((skill, index) => (
          <li
            key={skill.name} id={`${id}${index}`} role="option" aria-selected={index === at}
            onPointerDown={(event) => event.preventDefault()} onClick={() => take(skill)}
          >
            <span><b>/{skill.name}</b> {skill.hint}</span>
            {skill.personal && <small>yours</small>}
            {skill.means && <p>{skill.means}</p>}
          </li>
        ))}
      </ul>
    </div>
  );
}
