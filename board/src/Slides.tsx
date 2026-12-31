import { useEffect, useLayoutEffect, useRef, useState, type CSSProperties, type KeyboardEvent, type ReactNode } from 'react';
import type { Exhibit, Slide, Task } from './bridge';
import { Button, Link, Rich, titleOf, useBoard } from './parts';
import { tip } from './Tips';

const PLAY = <path d="M5 3.2v9.6L13 8z" />;
const PAUSE = <path d="M5 3.5v9M11 3.5v9" />;
const ICONS = {
  picture: <path d="M2 3.5h12v9H2zM2 11l3.5-3.5L9 11l2-2 3 3" />,
  sound: <path d="M2.5 6.5v3M5.25 4v8M8 5.5v5M10.75 2.5v11M13.5 6.5v3" />,
  film: <path d="M2 3.5h12v9H2zM6.8 6v4l3.2-2z" />,
  text: <path d="M3 4.5h10M3 8h10M3 11.5h6" />,
  back: <path d="M10 3L5 8l5 5" />,
  next: <path d="M6 3l5 5-5 5" />,
  close: <path d="M4 4l8 8M12 4l-8 8" />,
};
const Icon = ({ children }: { children: ReactNode }) => <svg className="icon" viewBox="0 0 16 16" aria-hidden="true">{children}</svg>;

/** The slides of a task in small, below its report. */
export function Tiles({ task }: { task: Task }) {
  const { present } = useBoard();
  if (!task.slides) return null;
  return (
    <ul className="tiles" aria-label="Slides">
      {task.slides.map((slide, at) => (
        <li key={at}>
          <button type="button" className="tile" onClick={() => present(task.key, at)}><Tile slide={slide} /><span>{slide.title}</span></button>
        </li>
      ))}
    </ul>
  );
}

function Tile({ slide: { show } }: { slide: Slide }) {
  const [broken, setBroken] = useState(false);
  const picture = show.find(({ kind }) => kind === 'picture');
  if (picture && !broken) return <img src={picture.src} alt="" draggable={false} onError={() => setBroken(true)} />;
  return <i><Icon>{ICONS[show[0]?.kind ?? 'text']}</Icon></i>;
}

/**
 * The slides of a task on top of everything, one at a time. The [children] are the field for a message to the agent. Without
 * [accept] there is nothing to accept yet; [means] says what happens then.
 */
export function Slides({ task, at: wanted, go, seen, close, accept, means, children }: {
  task: Task; at: number; go: (at: number) => void; seen: boolean; close: () => void; accept: (() => void) | undefined; means: string; children: ReactNode;
}) {
  const { mode, setMode, tell } = useBoard();
  const dialog = useRef<HTMLDialogElement>(null);
  const slides = task.slides ?? [];
  // A new report may have fewer of them.
  const at = Math.min(wanted, slides.length - 1);
  const slide = slides[at];
  const replies = mode === 'reply';

  useLayoutEffect(() => {
    const { current } = dialog;
    current?.showModal();
    current?.focus();
    // Closing it gives the focus back to the tile.
    return () => current?.close();
  }, []);
  // What cannot be seen cannot be stopped either.
  useEffect(() => { if (!seen) pauseOthers(null); }, [seen]);

  const to = (next: number) => {
    if (next < 0 || next >= slides.length || next === at) return;
    // The button may be the one that is switched off at the end.
    if (!replies) dialog.current?.focus();
    go(next);
  };
  const stopWriting = () => {
    setMode(null);
    dialog.current?.focus();
  };
  const keys = (event: KeyboardEvent<HTMLElement>) => {
    // The board behind it has keys of its own.
    event.stopPropagation();
    if (event.defaultPrevented || event.nativeEvent.isComposing || event.ctrlKey || event.altKey || event.metaKey) return;
    const target = event.target as HTMLElement;
    const next = { ArrowRight: at + 1, PageDown: at + 1, ArrowLeft: at - 1, PageUp: at - 1, Home: 0, End: slides.length - 1 }[event.key];
    if (event.key === 'Escape') { if (replies) stopWriting(); else close(); }
    else if (target.matches('textarea')) return;
    // Whoever has gone to one of these with the keys moves it with them.
    else if (target.matches('input, video') && !event.key.startsWith('Page') && !(event.key === ' ' && target.matches('input'))) return;
    else if (next !== undefined) to(next);
    else if (event.key === ' ' && !target.closest('button, a')) dialog.current?.querySelector<HTMLElement>('[data-play]')?.click();
    else return;
    event.preventDefault();
  };
  if (!slide) return null;
  return (
    <dialog
      ref={dialog} className="slides" tabIndex={-1} aria-label={`Slides: ${titleOf(task.text)}`} onKeyDown={keys} onCancel={(event) => { event.preventDefault(); close(); }}
      // After the mouse has moved something, the arrows go through the slides again.
      onPointerUp={(event) => { if ((event.target as HTMLElement).matches('input')) dialog.current?.focus(); }}
    >
      <header>
        <p className="quiet"><Rich text={titleOf(task.text)} links={false} /></p>
        {task.pullRequest && <Link url={task.pullRequest.url}>{task.pullRequest.name}</Link>}
        <button type="button" className="plain" aria-label="Close the slides" onClick={close} {...tip('Close', 'Back to the board. Esc does the same.')}><Icon>{ICONS.close}</Icon></button>
      </header>
      <SlideView key={at} slide={slide} />
      <footer>
        <nav aria-label="Slides">
          <button type="button" className="plain" aria-label="Previous slide" disabled={at === 0} onClick={() => to(at - 1)}><Icon>{ICONS.back}</Icon></button>
          <span className="dots">
            {slides.map(({ title }, index) => (
              <button key={index} type="button" aria-label={`Slide ${index + 1}: ${title}`} aria-current={index === at} onClick={() => to(index)} {...tip(`${index + 1} of ${slides.length}`, title)} />
            ))}
          </span>
          <button type="button" className="plain" aria-label="Next slide" disabled={at === slides.length - 1} onClick={() => to(at + 1)}><Icon>{ICONS.next}</Icon></button>
          <span className="quiet" aria-live="polite">{at + 1} of {slides.length}</span>
        </nav>
        {replies ? <div className="writing">{children}</div> : (
          <div className="buttons">
            {task.pane && <Button className="bare" onClick={() => { close(); tell({ do: 'show', key: task.key, focus: true }); }}>Go to its pane</Button>}
            <Button onClick={() => setMode('reply')}>{accept ? 'Send back' : 'Answer'}</Button>
            {accept && <Button main onClick={(event) => { if (event.detail < 2) accept(); }} {...tip('Accept', means)}>Accept</Button>}
          </div>
        )}
      </footer>
    </dialog>
  );
}

function SlideView({ slide: { title, text, show } }: { slide: Slide }) {
  const seen = show.filter(({ kind }) => kind !== 'sound');
  const heard = show.filter(({ kind }) => kind === 'sound');
  return (
    <article className={`slide ${seen.length ? 'seen' : ''}`}>
      <div className="words">
        <h2><Rich text={title} links={false} /></h2>
        {text && <p><Rich text={text} /></p>}
        {!!heard.length && seen.length > 0 && <Sounds all={heard} />}
      </div>
      {!!seen.length && <div className="sights" data-many={seen.length > 1 ? '' : undefined}>{seen.map((one) => <Sight key={one.src} {...one} />)}</div>}
      {!!heard.length && !seen.length && <Sounds all={heard} />}
    </article>
  );
}

const Gone = () => <p className="gone quiet">This file cannot be shown.</p>;

/** A picture or a film. */
function Sight({ kind, src, before, caption }: Exhibit) {
  /** Width by height. */
  const [ratios, setRatios] = useState<Record<string, number>>({});
  const [broken, setBroken] = useState<string[]>([]);
  const now = ratios[src];
  const was = before && ratios[before];
  // Only pictures of the same shape can lie on top of each other.
  const wipes = kind === 'picture' && before && !broken.length && !(now && was && Math.abs(now / was - 1) > 0.01);
  const one = (file: string) => (broken.includes(file) ? <Gone /> : kind === 'picture'
    ? <img src={file} alt={caption ?? ''} draggable={false} onError={() => setBroken((all) => [...all, file])} onLoad={({ currentTarget: { naturalWidth, naturalHeight } }) => setRatios((all) => ({ ...all, [file]: naturalWidth / naturalHeight || 1 }))} />
    : <video src={file} controls loop playsInline preload="metadata" onPlay={({ currentTarget }) => pauseOthers(currentTarget)} onError={() => setBroken((all) => [...all, file])} onLoadedMetadata={({ currentTarget: { videoWidth, videoHeight } }) => setRatios((all) => ({ ...all, [file]: videoWidth / videoHeight || 1 }))} />);
  const stage = (file: string, name: string | null, inside: ReactNode) => (
    <div className="stage" style={{ '--ratio': ratios[file] ?? 1.6 } as CSSProperties}>
      <div className="frame" data-ready={ratios[file] || broken.includes(file) ? '' : undefined}>{inside}{name && <b>{name}</b>}</div>
    </div>
  );
  return (
    <figure>
      {!before ? stage(src, null, one(src)) : wipes ? stage(src, null, <Wipe now={one(src)} before={one(before)} />) : (
        <div className="pair">{stage(before, 'Before', one(before))}{stage(src, 'Now', one(src))}</div>
      )}
      {caption && <figcaption><Rich text={caption} /></figcaption>}
    </figure>
  );
}

/** Two pictures of the same size on top of each other, with an edge that can be moved. */
function Wipe({ now, before }: { now: ReactNode; before: ReactNode }) {
  const [at, setAt] = useState(50);
  return (
    <div className="wipe" style={{ '--at': `${at}%` } as CSSProperties}>
      {now}<div className="was">{before}</div><i />
      <b>Before</b><b>Now</b>
      <input type="range" min={0} max={100} step={0.5} value={at} aria-label="How much is shown of the picture from before" onChange={(event) => setAt(Number(event.target.value))} />
    </div>
  );
}

const Sounds = ({ all }: { all: Exhibit[] }) => (
  <div className="sounds">
    {all.map(({ src, before, caption }) => (
      <figure key={src}>
        {caption && <figcaption><Rich text={caption} /></figcaption>}
        {before && <Player src={before} name="Before" />}
        <Player src={src} name={before ? 'Now' : 'Play'} />
      </figure>
    ))}
  </div>
);

/** Only one thing can be listened to at a time. */
const pauseOthers = (me: HTMLMediaElement | null) => document.querySelectorAll<HTMLMediaElement>('audio, video').forEach((other) => { if (other !== me) other.pause(); });

/** Most sounds are effects of less than a second or two. */
const time = (seconds: number) => (seconds < 60 ? `${seconds.toFixed(1)} s` : `${Math.floor(seconds / 60)}:${String(Math.floor(seconds % 60)).padStart(2, '0')}`);

function Player({ src, name }: { src: string; name: string }) {
  const sound = useRef<HTMLAudioElement>(null);
  const [length, setLength] = useState(0);
  const [at, setAt] = useState(0);
  const [plays, setPlays] = useState(false);
  const [broken, setBroken] = useState(false);

  // One that is taken out of the page would go on playing.
  useEffect(() => {
    const { current } = sound;
    return () => current?.pause();
  }, []);
  // The sound itself says only four times a second where it is, which is too seldom for a short one.
  useEffect(() => {
    if (!plays) return;
    let frame = 0;
    const follow = () => {
      setAt(sound.current?.currentTime ?? 0);
      frame = requestAnimationFrame(follow);
    };
    follow();
    return () => cancelAnimationFrame(frame);
  }, [plays]);

  const toggle = () => {
    if (plays) return sound.current?.pause();
    sound.current?.play().catch(() => setPlays(false));
  };
  const known = Number.isFinite(length) && length > 0;
  if (broken) return <Gone />;
  return (
    <div className="player">
      <audio
        ref={sound} src={src} preload="metadata" onError={() => setBroken(true)}
        onLoadedMetadata={({ currentTarget }) => setLength(currentTarget.duration)} onDurationChange={({ currentTarget }) => setLength(currentTarget.duration)}
        onPlay={({ currentTarget }) => { pauseOthers(currentTarget); setPlays(true); }} onPause={() => setPlays(false)} onEnded={() => { setPlays(false); setAt(0); }}
      />
      <Button data-play="" main={plays} aria-label={`${plays ? 'Pause' : 'Play'}${name === 'Play' ? '' : `: ${name}`}`} onClick={toggle}><Icon>{plays ? PAUSE : PLAY}</Icon>{name}</Button>
      <input
        type="range" aria-label="Where it is" min={0} max={known ? length : 1} step={0.01} value={at} disabled={!known} style={{ '--at': `${known ? (at / length) * 100 : 0}%` } as CSSProperties}
        onChange={(event) => {
          const next = Number(event.target.value);
          setAt(next);
          if (sound.current) sound.current.currentTime = next;
        }}
      />
      <span className="quiet">{known && (plays || at > 0 ? `${time(at)} / ${time(length)}` : time(length))}</span>
    </div>
  );
}
