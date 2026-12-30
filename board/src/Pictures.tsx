import { useEffect, useId, useRef, useState, type ClipboardEvent, type KeyboardEvent, type TextareaHTMLAttributes } from 'react';
import { PICTURE } from './bridge';
import { Field } from './Field';
import { useBoard } from './parts';
import { tip } from './Tips';

/** Larger ones become smaller, in pixels. No screen has more. */
const MOST_PIXELS = 6000;
/** A PNG file that is larger than this becomes a JPEG, in bytes. */
const MOST_BYTES = 5_000_000;

/** A picture that a text names: small, and as large as the board when it is clicked. */
export function Picture({ name }: { name: string }) {
  const { pictureAt } = useBoard();
  const id = useId();
  const large = useRef<HTMLSpanElement>(null);
  const [broken, setBroken] = useState(false);
  const src = pictureAt(name);
  if (broken) return <span className="quiet">(This picture is not on this computer.)</span>;
  const keys = (event: KeyboardEvent) => {
    // The board would go back to the panes.
    if (event.key !== 'Escape' || !large.current?.matches(':popover-open')) return;
    event.preventDefault();
    event.stopPropagation();
    large.current.hidePopover();
  };
  return (
    <span className="picture" onKeyDown={keys}>
      <button type="button" popoverTarget={id} aria-label="Show the picture in large"><img src={src} alt="" draggable={false} onError={() => setBroken(true)} /></button>
      <span ref={large} id={id} popover="auto" className="large" onClick={() => large.current?.hidePopover()}><img src={src} alt="" draggable={false} /></span>
    </span>
  );
}

/** The pictures of a text stand in its last line, so the field can show them below the words. */
function apart(text: string) {
  const at = text.lastIndexOf('\n') + 1;
  const names = text.slice(at).split(' ').map((word) => (PICTURE.exec(word)?.[0] === word ? PICTURE.exec(word)?.[1] : undefined));
  return names.every((name) => name !== undefined) ? { words: text.slice(0, Math.max(0, at - 1)), names } : { words: text, names: [] };
}
const together = (words: string, names: string[]) => [...(words ? [words] : []), ...(names.length ? [names.map(reference).join(' ')] : [])].join('\n');
const reference = (name: string) => `![](pictures/${name})`;

/** What is copied from a table or a document has a picture of itself with it, but it is the text that is wanted. */
function picturesIn(data: DataTransfer) {
  const isText = data.types.includes('text/html') && data.getData('text/plain').trim();
  return isText ? [] : [...data.files].filter(({ type }) => type.startsWith('image/'));
}

/** As a PNG or JPEG file in Base64. What a camera has written into the file, such as the place, is gone after that. */
async function encoded(file: File) {
  const picture = await createImageBitmap(file).catch(() => { throw new Error('This picture cannot be read. PNG, JPEG, WebP and GIF work.'); });
  const scale = Math.min(1, MOST_PIXELS / Math.max(picture.width, picture.height));
  const canvas = new OffscreenCanvas(Math.max(1, Math.round(picture.width * scale)), Math.max(1, Math.round(picture.height * scale)));
  const context = canvas.getContext('2d')!;
  context.imageSmoothingQuality = 'high';
  context.drawImage(picture, 0, 0, canvas.width, canvas.height);
  let made = await canvas.convertToBlob({ type: 'image/png' });
  if (made.size > MOST_BYTES) {
    // A JPEG has no holes.
    context.globalCompositeOperation = 'destination-over';
    context.fillStyle = '#fff';
    context.fillRect(0, 0, canvas.width, canvas.height);
    made = await canvas.convertToBlob({ type: 'image/jpeg', quality: 0.9 });
  }
  const url = await new Promise<string>((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(reader.result as string);
    reader.onerror = () => reject(reader.error);
    reader.readAsDataURL(made);
  });
  return url.slice(url.indexOf(',') + 1);
}

type Props = Omit<TextareaHTMLAttributes<HTMLTextAreaElement>, 'value' | 'onChange'> & { value: string; write: (text: string) => void; send: (more: boolean) => void };

/** A field into which pictures can be pasted. The plugin keeps them as files, and the text names them; here they are seen below it. */
export function PictureField({ value, write, send, ...props }: Props) {
  const { ask, dropPictures } = useBoard();
  const below = useRef<HTMLDivElement>(null);
  const [saving, setSaving] = useState(0);
  const [trouble, setTrouble] = useState('');
  /** Enter was pressed before the picture was there. */
  const [waits, setWaits] = useState<{ more: boolean } | null>(null);
  const { words, names } = apart(value);

  // The newest values for what goes on after a picture was saved.
  const now = useRef({ value, write, send });
  now.current = { value, write, send };
  const there = useRef(false);
  useEffect(() => {
    there.current = true;
    return () => { there.current = false; };
  }, []);
  useEffect(() => {
    if (saving || !waits) return;
    setWaits(null);
    now.current.send(waits.more);
  }, [saving, waits]);

  const add = async (file: File) => {
    try {
      const answer = await ask({ do: 'picture', data: await encoded(file) });
      if (!answer.ok) throw new Error(answer.error);
      const { picture } = answer;
      if (!picture) return;
      // Whoever has closed the field meanwhile does not want it any more.
      if (!there.current) return dropPictures(reference(picture));
      const all = apart(now.current.value);
      if (!all.names.includes(picture)) now.current.write(together(all.words, [...all.names, picture]));
    } catch (error) {
      setTrouble((error as Error).message);
      setWaits(null);
    } finally {
      setSaving((count) => count - 1);
    }
  };
  const paste = async (event: ClipboardEvent) => {
    const files = picturesIn(event.clipboardData);
    if (!files.length) return;
    event.preventDefault();
    setTrouble('');
    setSaving((count) => count + files.length);
    for (const file of files) await add(file);
  };
  const remove = (name: string) => {
    below.current?.previousElementSibling?.querySelector('textarea')?.focus();
    write(together(words, names.filter((one) => one !== name)));
    dropPictures(reference(name));
  };
  return (
    <>
      <Field {...props} value={words} onChange={(event) => write(together(event.target.value, names))} onPaste={paste} send={(more) => (saving ? setWaits({ more }) : send(more))} />
      {(names.length > 0 || saving > 0 || trouble) && (
        <div ref={below} className="pictures" data-saving={saving ? '' : undefined}>
          {names.map((name) => (
            <span key={name}>
              <Picture name={name} />
              <button type="button" className="remove" aria-label="Remove the picture" onClick={() => remove(name)} {...tip('Remove the picture', 'It is deleted, unless another text has it as well.')}>
                <svg viewBox="0 0 12 12" aria-hidden="true"><path d="M3 3l6 6M9 3l-6 6" /></svg>
              </button>
            </span>
          ))}
          {saving > 0 && <span className="saving" role="status" aria-label="Adding the picture"><i /></span>}
          {trouble && <p className="trouble" role="alert">{trouble}</p>}
        </div>
      )}
    </>
  );
}
