import { VERSION, type Answer, type Bridge, type FromPlugin } from './bridge';
import { standIn } from './standin';

/** The page of the plugin has no stand-in in it: what nobody can reach is left out of it. */
const ALONE = import.meta.env.DEV || import.meta.env.MODE === 'alone';

/** To the plugin if the page is in the IDE, else to its stand-in. */
export function connect(): Bridge {
  const plugin = window.claudeGrid;
  if (!plugin) {
    if (ALONE) return standIn();
    throw new Error('This page belongs into the IDE. To look at it alone, use “npm run dev”.');
  }
  if (plugin.version !== VERSION) throw new Error(`The page speaks version ${VERSION}, the plugin ${plugin.version}`);
  const ears = new Set<(message: FromPlugin) => void>();
  const asked = new Map<number, (answer: Answer) => void>();
  let last = 0;
  let pictures = plugin.first.state?.pictures ?? '';
  plugin.hear = (message) => {
    if (message.is === 'state') pictures = message.state.pictures;
    if (message.is !== 'answer') return ears.forEach((hear) => hear(message));
    asked.get(message.id)?.(message.answer);
    asked.delete(message.id);
  };
  const say = (message: object) => plugin.send(JSON.stringify({ version: VERSION, ...message }));
  return {
    first: plugin.first,
    tell: say,
    ask: (ask) => new Promise((resolve) => {
      asked.set(++last, resolve);
      say({ id: last, ...ask });
    }),
    listen: (hear) => {
      ears.add(hear);
      return () => ears.delete(hear);
    },
    pictureAt: (name) => pictures + name,
  };
}
