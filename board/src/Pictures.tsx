import { useEffect, useId, useMemo, useRef, useState, type ClipboardEvent, type KeyboardEvent, type TextareaHTMLAttributes } from 'react';
import { MENTION, PICTURE } from './bridge';
import { Field } from './Field';
import { useBoard } from './parts';
import { tip } from './Tips';

/** Larger ones become smaller, in pixels. No screen has more. */
const MOST_PIXELS = 6000;
/** A PNG file that is larger than this becomes a JPEG, in bytes. */
const MOST_BYTES = 5_000_000;

/** A picture that a text names: small, and as large as the board when it is clicked. The words mean it by its [number]. */
export function Picture({ name, number }: { name: string; number: string | number | undefined }) {
  const { pictureAt } = useBoard();
  const id = useId();
  const large = useRef<HTMLSpanElement>(null);
  const [broken, setBroken] = useState(false);
  const src = pictureAt(name);
  if (broken) return <span className="quiet">({number ? `Image #${number}` : 'This picture'} is not on this computer.)</span>;
  const keys = (event: KeyboardEvent) => {
    // The board would go back to the panes.
    if (event.key !== 'Escape' || !large.current?.matches(':popover-open')) return;
    event.preventDefault();
    event.stopPropagation();
    large.current.hidePopover();
  };
  return (
    <span className="picture" onKeyDown={keys}>
      <button type="button" popoverTarget={id} aria-label={`Show ${number ? `Image #${number}` : 'the picture'} in large`}>
        <img src={src} alt="" draggable={false} onError={() => setBroken(true)} />{number && <small>Image #{number}</small>}
      </button>
      <span ref={large} id={id} popover="auto" className="large" onClick={() => large.current?.hidePopover()}><img src={src} alt="" draggable={false} /></span>
    </span>
  );
}

/** One that was pasted before pictures had numbers has none. */
interface Named { name: string; number: number | undefined }

const LAST_LINE = new RegExp(`^${PICTURE.source}(?: ${PICTURE.source})*$`);
/** The pictures of a text stand in its last line, so the field can show them below the words. */
function apart(text: string): { words: string; pictures: Named[] } {
  const at = text.lastIndexOf('\n') + 1;
  if (!LAST_LINE.test(text.slice(at))) return { words: text, pictures: [] };
  const pictures = [...text.slice(at).matchAll(new RegExp(PICTURE, 'g'))].map(([, number, name]) => ({ name: name!, number: number ? Number(number) : undefined }));
  return { words: text.slice(0, Math.max(0, at - 1)), pictures };
}
const together = (words: string, pictures: Named[]) => [...(words ? [words] : []), ...(pictures.length ? [pictures.map(reference).join(' ')] : [])].join('\n');
const reference = ({ name, number }: Named) => `![${number ? `Image #${number}` : ''}](pictures/${name})`;
const mention = (number: number) => `[Image #${number}]`;

/** The highest number of a picture in a text, or 0. */
export const lastPicture = (text: string) => Math.max(0, ...[...text.matchAll(new RegExp(MENTION, 'g'))].map(([, number]) => Number(number)));

/** Puts something else in place of what stands for a picture, or takes it out with one of the spaces around it. The cursor stays where it is. */
function exchange(field: HTMLTextAreaElement, number: number, by = '') {
  const old = `\\[Image #${number}\\]`;
  const found = [...field.value.matchAll(new RegExp(by ? old : `${old} | ?${old}`, 'g'))];
  for (const { index, 0: all } of found.reverse()) field.setRangeText(by, index, index + all.length, 'preserve');
  return field.value;
}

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

type Props = Omit<TextareaHTMLAttributes<HTMLTextAreaElement>, 'value' | 'onChange'> & { value: string; write: (text: string) => void; send: (more: boolean) => void; before?: number };

/**
 * A field into which pictures can be pasted. The plugin keeps them as files, and the text names them; here they are seen below
 * it. Where the cursor was, `[Image #1]` stands for the picture. The numbers go on after those from [before], so that each means
 * only one picture for an agent, whatever was written to it earlier.
 */
export function PictureField({ value, write, send, before = 0, ...props }: Props) {
  const { ask, dropPictures } = useBoard();
  const below = useRef<HTMLDivElement>(null);
  /** The numbers of those that are not there yet. */
  const [saving, setSaving] = useState<number[]>([]);
  const [trouble, setTrouble] = useState('');
  /** Enter was pressed before the picture was there. */
  const [waits, setWaits] = useState<{ more: boolean } | null>(null);
  const { words, pictures } = apart(value);
  const marked = useMemo(() => {
    const numbers = [...Array.from({ length: before }, (_, at) => at + 1), ...apart(value).pictures.map(({ number }) => number), ...saving];
    return numbers.flatMap((number) => (number ? [mention(number)] : []));
  }, [before, value, saving]);

  // The newest values for what goes on after a picture was saved.
  const now = useRef({ value, write, send });
  now.current = { value, write, send };
  const there = useRef(false);
  useEffect(() => {
    there.current = true;
    return () => { there.current = false; };
  }, []);
  useEffect(() => {
    if (saving.length || !waits) return;
    setWaits(null);
    now.current.send(waits.more);
  }, [saving, waits]);

  const add = async (file: File, number: number, field: HTMLTextAreaElement) => {
    try {
      const answer = await ask({ do: 'picture', data: await encoded(file) });
      if (!answer.ok) throw new Error(answer.error);
      const { picture } = answer;
      if (!picture) return;
      // Whoever has closed the field meanwhile does not want it any more.
      if (!there.current) return dropPictures(reference({ name: picture, number }));
      const all = apart(now.current.value);
      const same = all.pictures.find(({ name }) => name === picture);
      if (!same) now.current.write(together(all.words, [...all.pictures, { name: picture, number }]));
      else if (same.number) now.current.write(together(exchange(field, number, mention(same.number)), all.pictures));
      else now.current.write(together(all.words, all.pictures.map((one) => (one === same ? { ...one, number } : one))));
    } catch (error) {
      if (there.current) now.current.write(together(exchange(field, number), apart(now.current.value).pictures));
      setTrouble((error as Error).message);
      setWaits(null);
    } finally {
      setSaving((all) => all.filter((one) => one !== number));
    }
  };
  const paste = async (event: ClipboardEvent<HTMLTextAreaElement>) => {
    const files = picturesIn(event.clipboardData);
    if (!files.length) return;
    event.preventDefault();
    setTrouble('');
    const field = event.currentTarget;
    const last = Math.max(before, lastPicture(value), ...saving);
    const numbers = files.map((_, at) => last + 1 + at);
    setSaving([...saving, ...numbers]);
    const { value: all, selectionStart, selectionEnd } = field;
    // The only way that leaves the text to Ctrl+Z.
    document.execCommand('insertText', false, `${/[^\s([{"']$/.test(all.slice(0, selectionStart)) ? ' ' : ''}${numbers.map(mention).join(' ')}${/^[\s.,;:!?)\]}"']/.test(all.slice(selectionEnd)) ? '' : ' '}`);
    for (const [at, file] of files.entries()) await add(file, numbers[at]!, field);
  };
  const remove = (picture: Named) => {
    const field = below.current?.previousElementSibling?.querySelector('textarea');
    field?.focus();
    write(together(field && picture.number ? exchange(field, picture.number) : words, pictures.filter((one) => one !== picture)));
    dropPictures(reference(picture));
  };
  /** Like in Claude Code, what stands for a picture is deleted at once. */
  const keys = (event: KeyboardEvent<HTMLTextAreaElement>) => {
    const { value: all, selectionStart, selectionEnd } = event.currentTarget;
    if (event.key !== 'Backspace' || selectionStart !== selectionEnd) return;
    const last = marked.find((one) => all.endsWith(one, selectionStart));
    if (last) event.currentTarget.setSelectionRange(selectionStart - last.length, selectionStart);
  };
  return (
    <>
      <Field
        {...props} value={words} pictures={marked} onChange={(event) => write(together(event.target.value, pictures))} onPaste={paste} onKeyDown={keys}
        send={(more) => (saving.length ? setWaits({ more }) : send(more))}
      />
      {(pictures.length > 0 || saving.length > 0 || trouble) && (
        <div ref={below} className="pictures" data-saving={saving.length ? '' : undefined}>
          {pictures.map((picture) => (
            <span key={picture.name}>
              <Picture {...picture} />
              <button type="button" className="remove" aria-label={`Remove ${picture.number ? `Image #${picture.number}` : 'the picture'}`} onClick={() => remove(picture)} {...tip('Remove the picture', 'It is deleted, unless another text has it as well.')}>
                <svg viewBox="0 0 12 12" aria-hidden="true"><path d="M3 3l6 6M9 3l-6 6" /></svg>
              </button>
            </span>
          ))}
          {saving.length > 0 && <span className="saving" role="status" aria-label="Adding the picture"><i /></span>}
          {trouble && <p className="trouble" role="alert">{trouble}</p>}
        </div>
      )}
    </>
  );
}
