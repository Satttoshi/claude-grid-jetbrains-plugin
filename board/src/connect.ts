import { VERSION, type Bridge, type FromPlugin } from './bridge';
import { standIn } from './standin';

/** To the plugin if the page is in the IDE, else to its stand-in. */
export function connect(): Bridge {
  const plugin = window.claudeGrid;
  if (!plugin) return standIn();
  if (plugin.version !== VERSION) throw new Error(`The page speaks version ${VERSION}, the plugin ${plugin.version}`);
  const ears = new Set<(message: FromPlugin) => void>();
  plugin.hear = (message) => ears.forEach((hear) => hear(message));
  const say = (message: object) => plugin.send(JSON.stringify({ version: VERSION, ...message }));
  // Until the tasks come from the project (stage 2), they are invented here as well.
  return standIn({ first: plugin.first, tell: say, listen: (hear) => { ears.add(hear); return () => ears.delete(hear); } });
}

