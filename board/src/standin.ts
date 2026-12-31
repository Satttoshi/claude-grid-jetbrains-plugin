// Stands in for the plugin: invented tasks, and agents that only pretend. For looking at the page in a normal browser.
import type { Answer, Archived, Ask, BoardState, Bridge, FromPlugin, Look, OnAccept, Question, Skill, Slide, Task } from './bridge';

const DARK: Look = {
  dark: true, still: false, size: 13, font: 'Inter', mono: 'JetBrains Mono',
  colours: {
    ground: '#1e1f22', panel: '#2b2d30', line: '#43454a', text: '#dfe1e5', quiet: '#a7aab2', accent: '#3871e1', 'on-accent': '#ffffff',
    link: '#7ba6ff', good: '#73bd79', bad: '#f58a92', idea: '#e5b04b', hover: '#3a3d42',
  },
};
const LIGHT: Look = {
  ...DARK, dark: false,
  colours: {
    ground: '#ffffff', panel: '#f7f8fa', line: '#d3d5db', text: '#1f2024', quiet: '#5f636e', accent: '#3871e1', 'on-accent': '#ffffff',
    link: '#2459c4', good: '#1f7a38', bad: '#c42f3f', idea: '#8f5f00', hover: '#e9ebf0',
  },
};

const minutes = (count: number) => Date.now() - count * 60_000;

const SKILLS: Skill[] = [
  { name: 'app:screenshots', means: 'Takes pictures of every page of the app in both themes, so that they can be compared with those of the last version.', personal: false },
  { name: 'release-notes', means: 'Writes down what has changed since the last version.', hint: '[version]', personal: false },
  { name: 'submit', means: 'Runs the tests, opens a pull request and works through its review.', hint: '[what to look at]', personal: false },
  { name: 'submit-draft', means: 'The same, but the pull request stays a draft.', personal: false },
  { name: 'tidy', means: 'Looks through the last change for what can be left out.', personal: true },
  // Those of plugins come last.
  { name: 'map-kit:new-layer', means: 'Adds a layer to the map, with its legend and a test.', hint: '[what it shows]', personal: false },
  { name: 'map-kit:setup', means: 'Checks the keys and tools the maps need, and says what is missing.', personal: false },
  { name: 'review-tools:security-review', means: 'Looks for ways to misuse the last change.', personal: true },
];

/** A picture of the invented app. */
const drawing = (inside: string, width = 1280, height = 800, ground = '#16324f') => `data:image/svg+xml,${encodeURIComponent(
  `<svg xmlns="http://www.w3.org/2000/svg" width="${width}" height="${height}" viewBox="0 0 ${width} ${height}" font-family="sans-serif" fill="#fff"><rect width="100%" height="100%" fill="${ground}"/>${inside}</svg>`,
)}`;
/** What somebody could have pasted. */
const pasted = new Map([
  ['a1a1a1a1a1a1a1a1.png', drawing('<rect x="90" y="110" width="1100" height="560" rx="24" fill="#ffffff14"/><path d="M150 520L330 380 520 450 700 260 900 330 1120 190" fill="none" stroke="#7ba6ff" stroke-width="14"/><text x="150" y="740" font-size="54">Mon  Tue  Wed  Thu  Fri  Sat  Sun</text>')],
  ['b2b2b2b2b2b2b2b2.png', drawing('<text x="450" y="560" font-size="260" text-anchor="middle">14.27°</text><text x="450" y="760" font-size="90" text-anchor="middle" fill="#ffd166">too many digits</text>', 900, 1300, '#4a2c40')],
]);
const arrow = (turn: number, colour = '#ffd166') => `<g transform="translate(640 380) rotate(${turn})"><circle r="230" fill="none" stroke="#ffffff44" stroke-width="6"/><path d="M0-190L70 120 0 70-70 120z" fill="${colour}"/></g>`;

/** A tone that fades, as a sound file. */
function tone(pitch: number, seconds: number, loud: number) {
  const rate = 8000;
  const count = Math.round(rate * seconds);
  const view = new DataView(new ArrayBuffer(44 + count));
  const word = (at: number, text: string) => [...text].forEach((letter, index) => view.setUint8(at + index, letter.charCodeAt(0)));
  word(0, 'RIFF'); view.setUint32(4, 36 + count, true); word(8, 'WAVEfmt '); view.setUint32(16, 16, true); view.setUint16(20, 1, true); view.setUint16(22, 1, true);
  view.setUint32(24, rate, true); view.setUint32(28, rate, true); view.setUint16(32, 1, true); view.setUint16(34, 8, true); word(36, 'data'); view.setUint32(40, count, true);
  for (let at = 0; at < count; at++) view.setUint8(44 + at, 128 + 120 * loud * (1 - at / count) * Math.sin((2 * Math.PI * pitch * at) / rate));
  return `data:audio/wav;base64,${btoa(Array.from(new Uint8Array(view.buffer), (byte) => String.fromCharCode(byte)).join(''))}`;
}

const slides = (): Slide[] => [
  { title: 'The wind is an arrow now', text: 'It points where the wind goes. Before, you had to know what **WNW** means.', show: [
    { kind: 'picture', src: drawing(`${arrow(68)}<text x="640" y="720" font-size="56" text-anchor="middle">23 km/h</text>`), before: drawing('<text x="640" y="430" font-size="150" text-anchor="middle">WNW</text><text x="640" y="720" font-size="56" text-anchor="middle">23 km/h</text>'), caption: 'The start page, at the same moment' }] },
  { title: 'It turns the short way round', text: 'From north-west to north-east it goes over the north, never once around.', show: [
    { kind: 'picture', src: drawing(`${arrow(-45, '#ffffff33')}${arrow(0, '#ffffff66')}${arrow(45)}`), caption: 'Three moments of the turn in one picture (a sketch)' }] },
  { title: 'A gust sounds softer', text: 'The old sound was sharp and made people look for an error.', show: [
    { kind: 'sound', src: tone(330, 1.4, 0.5), before: tone(990, 0.6, 1), caption: 'When a gust begins' }, { kind: 'sound', src: tone(220, 75, 0.4), caption: 'New: a quiet hum while it blows' }] },
  { title: 'On the phone it is large, on the watch only the arrow', text: 'I left out the number on the watch because nobody could read it. Say so if you want it back.', show: [
    { kind: 'picture', src: drawing(`<g transform="translate(-340 160)">${arrow(68)}</g><text x="300" y="980" font-size="60" text-anchor="middle">23 km/h</text>`, 600, 1200), caption: 'Phone' },
    { kind: 'picture', src: drawing(`<g transform="translate(-340 -80)">${arrow(68)}</g>`, 600, 600, '#000'), caption: 'Watch' }] },
  { title: 'Try it yourself', text: 'Open the app and pull down to load again. `npm run demo` changes the wind every two seconds.\n\nI could not check it on a real watch.', show: [] },
];
const choices = (): Slide[] => [
  { title: 'Two ways to go on', text: 'With the password nothing changes at the gauge. With a reset it forgets the last year.', show: [
    { kind: 'picture', src: drawing('<text x="640" y="430" font-size="110" text-anchor="middle">A: Password</text>'), caption: 'Sketch' }, { kind: 'picture', src: drawing('<text x="640" y="430" font-size="110" text-anchor="middle">B: Reset</text>', 1280, 800, '#4a2c40'), caption: 'Sketch' }] },
  { title: 'What the gauge answers', show: [{ kind: 'picture', src: 'data:image/png,nothing', before: drawing('<text x="640" y="430" font-size="110" text-anchor="middle">Locked</text>') }] },
];

const pull = (number: number) => ({ name: `Pull request ${number}`, url: `https://example.org/weather/pull/${number}` });

/** What happens to a task while an agent has it: after so many steps it asks, or it is done. */
interface Script { steps: number; questions?: Question[]; said: string }

const tasks = (): Omit<Task, 'seen'>[] => [
  { key: 't31', number: 31, place: 'App', state: 'check', pane: true, text: 'Show the wind as an arrow that turns', slides: slides(), pullRequest: pull(12),
    said: 'The arrow points where the wind goes and turns the short way round. The number stays below it.\n\nTo see it: open the app and pull down to load again. `npm run demo` changes the wind every two seconds.\n\nThe page is at http://localhost:4173/wind.' },
  { key: 't34', number: 34, place: 'App', state: 'ask', answerable: true, pane: true, since: minutes(6), text: 'Warn before frost\nA short message on the phone, not a sound.',
    questions: [{ question: 'When should the warning come?', options: [
      { label: 'The evening before', description: 'At 18:00, if the night is forecast below 0 °C' },
      { label: 'When it gets cold', description: 'As soon as a sensor measures less than 3 °C' }] }] },
  { key: 't29', number: 29, place: 'Sensors', state: 'stuck', pane: true, text: 'Read the old rain gauge', slides: choices(),
    said: 'The gauge answers only with a password, and I found none in the project. I need it, or somebody who can reset the gauge.' },
  { key: 't35', number: 35, place: 'App', state: 'working', pane: true, since: minutes(3), text: 'Draw the week as one line\nToday is thicker than the other days.' },
  { key: 't36', number: 36, place: 'Website', state: 'ready', text: 'Round the temperature to half degrees\nThen /submit it. See https://example.org/rounding (only the first part).\n![](pictures/b2b2b2b2b2b2b2b2.png)' },
  { key: 't44', number: 44, place: 'App', state: 'ready', text: 'Set the units in one place\nEvery number of the app reads them from there.' },
  { key: 't45', number: 45, place: 'App', state: 'ready', text: 'Let the week be swiped sideways' },
  { key: 't46', number: 46, place: 'Docs', state: 'ready', text: 'Describe what the colours of the map mean' },
  { key: 't37', number: null, place: 'Sensors', state: 'idea', pictures: 2, text: 'Say when a sensor has been silent for an hour\nOnly once, and again when it is back. The gap in [Image #1] is one, the number in [Image #2] is not.\n![Image #1](pictures/a1a1a1a1a1a1a1a1.png) ![Image #2](pictures/b2b2b2b2b2b2b2b2.png)' },
  { key: 't38', number: null, place: 'Website', state: 'idea', text: 'Let visitors choose between °C and °F, and remember it for the next visit without asking for an account' },
  { key: 't39', number: null, place: 'Docs', state: 'idea', text: 'Explain how to hang up a sensor\nWith a drawing: **north side**, two metres high, never above a <b>dark</b> roof.' },
];

/** What is seldom there. */
const rare = (): Omit<Task, 'seen'>[] => [
  { key: 't47', number: 47, place: 'Website', state: 'stuck', answerable: true, pane: true, text: 'Show the weather of last year',
    said: 'I need to know where the old numbers come from. Until then the page only has an empty chart.\n\nNot committed: `site/history.html` and `site/chart.js`.',
    questions: [{ question: 'Which numbers should it show?', options: [
      { label: 'Our own sensors (Recommended)', description: 'They go back to March' },
      { label: 'The weather service', description: 'Ten years, but only for the next town' }] }] },
  { key: 't32', number: 32, place: 'Website', state: 'ask', pane: true, since: minutes(1), text: 'Put the forecast on the website', permission: 'It wants to run `npm publish --dry-run`' },
  { key: 't33', number: 33, place: 'Sensors', state: 'ask', pane: true, since: minutes(12), text: 'Count how often the wind turns',
    questions: [{ question: 'Is a gust of one second a turn?', options: [{ label: 'Yes' }, { label: 'No' }] }] },
  { key: 't42', number: 42, place: 'App', state: 'sent', pane: true, text: 'Show the moon as well', said: 'The moon is on the start page now, with its phase.', pullRequest: pull(13),
    sent: { message: 'Nice, but it is **too bright** at night.\nMake it half as bright, and /tidy when that is done.', at: minutes(4) } },
  { key: 't40', number: 40, place: 'App', state: 'sent', pane: true, text: 'Round the temperatures', said: 'They have no decimals any more.',
    sent: { message: 'Half degrees, please.', at: minutes(3), lost: 'Your message did not reach the agent. Start it, and its conversation is opened again with your message. What stands in the way may be in its pane.' } },
  { key: 't52', number: 52, place: 'App', state: 'ready', text: 'Show how long it will rain', held: 'You stopped its agent, so it waits until you start it.', pullRequest: pull(17) },
  { key: 't43', number: 43, place: 'Sensors', state: 'working', pane: true, since: minutes(2), text: 'Name the sensors after their rooms',
    sent: { message: 'The one in the attic is called "Room 7".', at: minutes(5) } },
  { key: 't48', number: 48, place: 'Website', state: 'stuck', pane: true, accepted: 'merge', text: 'Write the wind in words as well', pullRequest: pull(14),
    said: 'I did not merge [pull request 14](https://example.org/weather/pull/14). Since you looked at it, somebody has changed the same sentence on `main`: it says "breeze" where I have "light wind". Which one should stay?' },
  { key: 't49', number: 49, place: 'App', state: 'sent', pane: true, accepted: 'merge', text: 'Remember the last city', said: 'The app opens with the city you looked at last.', pullRequest: pull(15), sent: { at: minutes(1) } },
  { key: 't50', number: 50, place: 'App', state: 'working', pane: true, accepted: 'merge', since: minutes(1), text: 'Show the sunrise', pullRequest: pull(16) },
  { key: 't51', number: 51, place: 'Docs', state: 'check', elsewhere: true, text: 'List the sensors that work', said: '2026-12-01, done: They are in a table now.' },
  { key: 't41', number: 41, place: 'Docs', state: 'idea', text: 'Draw the wiring of the rain gauge', hint: 'It is approved in the list, but not by you on this computer.' },
];

/** Which tasks depend on each other. */
interface Tie { task: string; other: string; kind: 'after' | 'apart'; why: string }
const ties = (): Tie[] => [
  { task: 't36', other: 't44', kind: 'after', why: 'both change how numbers are written, and that one decides where' },
  { task: 't45', other: 't35', kind: 'apart', why: 'both change the drawing of the week' },
];

const day = (ago: number) => new Date(minutes(ago * 24 * 60)).toLocaleDateString('sv');
/** What was accepted before, the newest first. */
const accepted = (): Archived[] => ([
  { key: 't30', number: 30, place: 'App', day: day(0), text: 'Show how much it has rained since midnight', pullRequest: pull(11), said: 'The start page has a small bar for it, below the temperature.\n\nTo see it: open the app on a rainy day, or run `npm run demo`.' },
  { key: 't28', number: 28, place: 'Website', day: day(1), text: 'When somebody opens the map on a phone, the legend covers half of it, so it should be folded in at first and open with one touch\nOn a large screen it stays as it is.', said: 'The legend is one line on phones now, and a touch opens it.' },
  { key: 't27', number: 27, place: 'Sensors', day: day(1), text: 'Save the battery at night', said: 'The sensors measure every ten minutes between 22:00 and 6:00.' },
  { key: 't25', number: 25, place: 'Docs', day: day(9), text: 'List what to buy for a sensor of your own' },
  ...['Name the winds', 'Draw clouds as clouds', 'Load the map faster', 'Show the pressure', 'Sort the sensors by distance', 'Use the colours of the season', 'Tell when the last value was measured', 'Start with the nearest sensor']
    .map((text, at) => ({ key: `t${24 - at}`, number: 24 - at, place: 'App', day: day(12 + 3 * at), text, said: 'It is built and tried out.' })),
] satisfies Omit<Archived, 'seen'>[]).map((task) => ({ ...task, seen: '' }));

const scripts: Record<string, Script> = {
  t35: { steps: 3, said: 'The week is one line now, and today is drawn thicker.\n\nTo see it: open the app and swipe to “Week”.' },
};

export function standIn(): Bridge {
  const wanted = new URLSearchParams(location.search);
  const state: BoardState = {
    tasks: wanted.has('empty') ? [] : [...tasks(), ...(wanted.has('rare') ? rare() : [])].map((task) => ({ ...task, seen: '' })),
    places: [
      { name: 'App', note: 'The app is in `app/`. Try every change with “npm run demo” and look at it in both themes.', seen: '' },
      ...['Sensors', 'Website', 'Docs'].map((name) => ({ name, note: '', seen: '' })),
    ],
    agents: { active: 0, limit: 3, most: 8 }, pictures: '', done: wanted.has('empty') ? 0 : 12,
    onAccept: { how: (wanted.get('accept') ?? 'archive') as OnAccept, prompt: '' },
    auto: wanted.has('auto'), ...(wanted.has('rare') && { autoOff: 'Auto mode is off: an error stopped the agent of task 32 (rate_limit).', notCompared: 'The command claude was not found.', problem: '.claude-grid/board.json cannot be used: elsewhere.md is not in the project.' }),
  };
  const ears = new Set<(message: FromPlugin) => void>();
  const steps = new Map<string, number>();
  const answered = new Set<string>(['t35']);
  /** The accepted ones, with the task they were. */
  let archived: (Archived & { was?: Task })[] = wanted.has('empty') ? [] : accepted();
  /** What a task was before it was sent back. */
  const before = new Map<string, 'check' | 'stuck'>();
  let next = 60;
  let links = ties();

  /** The approved ones, with what they need in front of them, as the plugin does it. */
  const queue = () => {
    const ready = state.tasks.filter((task) => task.state === 'ready');
    const order = new Set<Task>();
    const take = (task: Task) => {
      if (order.has(task)) return;
      for (const { other } of links.filter((link) => link.kind === 'after' && link.task === task.key)) {
        const needed = ready.find(({ key }) => key === other);
        if (needed) take(needed);
      }
      order.add(task);
    };
    ready.forEach(take);
    return [...order];
  };
  const linksOf = (task: Task) => {
    const all = links.filter((link) => link.task === task.key).flatMap(({ kind, other, why }) => {
      const found = state.tasks.find(({ key }) => key === other);
      if (!found?.number || (kind === 'after' ? ['idea', 'check'] : ['idea', 'check', 'stuck', 'sent']).includes(found.state)) return [];
      return [{ kind, key: other, number: found.number, why, holds: kind === 'after' || found.state !== 'ready' }];
    });
    return all.length ? all : undefined;
  };
  const sort = () => {
    const order = queue();
    state.tasks = [...state.tasks.filter((task) => task.state !== 'ready'), ...order];
    for (const task of state.tasks) {
      const found = task.state === 'ready' ? linksOf(task) : undefined;
      if (found) task.links = found; else delete task.links;
    }
  };

  const busy = () => state.tasks.filter((task) => task.state === 'working' || task.state === 'ask').length;
  const picture = (): BoardState => {
    sort();
    const tasks = state.tasks.map((task) => (state.auto && task.state === 'ask' ? { ...task, aside: true } : task));
    return structuredClone({ ...state, tasks, agents: { ...state.agents, active: busy() } });
  };
  const publish = () => ears.forEach((hear) => hear({ is: 'state', state: picture() }));
  const start = (task: Task) => {
    if (task.accepted) answered.add(task.key);
    Object.assign(task, { state: 'working', since: Date.now(), pane: true, said: undefined, slides: undefined, questions: undefined, sent: undefined });
    steps.set(task.key, 0);
  };

  const archive = (task: Task) => {
    state.tasks = state.tasks.filter((one) => one !== task);
    const { key, seen, number, place, text, said, pullRequest } = task;
    archived = [{ key, seen, number, place, text, day: day(0), ...(said && { said }), ...(pullRequest && { pullRequest }), was: task }, ...archived];
    state.done++;
    return null;
  };

  const compare = () => {
    state.comparing = true;
    setTimeout(() => { delete state.comparing; publish(); }, 3000);
  };

  const change = (ask: Exclude<Ask, { do: 'picture' | 'archive' }>): string | null => {
    if (ask.do === 'bringBack') {
      const found = archived.find(({ key }) => key === ask.key);
      if (!found) return 'This task is no longer in the archive.';
      const { was, day: _, ...rest } = found;
      state.tasks.push({ ...rest, ...was, state: 'check', accepted: undefined, elsewhere: !was } as Task);
      archived = archived.filter((one) => one !== found);
      state.done--;
      return null;
    }
    if (ask.do === 'auto') { state.auto = ask.on; delete state.autoOff; return null; }
    if (ask.do === 'limit') { state.agents.limit = ask.to; return null; }
    if (ask.do === 'onAccept') { state.onAccept = { how: ask.how, prompt: ask.prompt ?? state.onAccept.prompt }; return null; }
    if (ask.do === 'add' && ask.text.startsWith('![](')) return 'Say in a few words what is to be done. They are the title of the task.';
    if (ask.do === 'add') {
      const task: Task = { seen: '', key: `t${next}`, number: ask.approve ? next : null, place: ask.place, state: ask.approve ? 'ready' : 'idea', text: ask.text };
      state.tasks.push(task);
      if (ask.approve) compare();
      next++;
      return null;
    }
    if (ask.do === 'compare') { delete state.notCompared; compare(); return null; }
    if (ask.do === 'addPlace') {
      const there = state.places.find(({ name }) => name.toLowerCase() === ask.name.toLowerCase());
      if (there) return `There is already a category called ${there.name}.`;
      state.places.push({ name: ask.name, note: '', seen: '' });
      return null;
    }
    if (ask.do === 'notePlace') {
      state.places = state.places.map((place) => (place.name === ask.name ? { ...place, note: ask.note } : place));
      return null;
    }
    if (ask.do === 'removePlace') {
      const inside = state.tasks.filter((task) => task.place === ask.name);
      if (inside.some((task) => task.state !== 'idea' && task.state !== 'ready')) return `An agent has worked on a task in ${ask.name}. Accept it or put it back first.`;
      if (state.places.length < 2) return 'One category has to stay.';
      state.places = state.places.filter((place) => place.name !== ask.name);
      state.tasks = state.tasks.filter((task) => !inside.includes(task));
      return null;
    }
    const task = state.tasks.find((one) => one.key === ask.key);
    if (!task) return 'This task is no longer in the list.';
    switch (ask.do) {
      case 'approve':
        Object.assign(task, { state: 'ready', number: task.number ?? Number(task.key.slice(1)) });
        delete task.held;
        state.tasks = [...state.tasks.filter((one) => one !== task), task];
        compare();
        return null;
      case 'move': {
        const others = queue().filter((one) => one !== task);
        const at = ask.before ? others.findIndex(({ key }) => key === ask.before) : others.length;
        if (at < 0) return 'The order has changed in the meantime. Look at it again.';
        const order = others.toSpliced(at, 0, task);
        const placeOf = (key: string) => order.findIndex((one) => one.key === key);
        links = links.filter(({ kind, task: one, other }) => kind === 'apart' || placeOf(one) < 0 || placeOf(other) < 0 || placeOf(one) > placeOf(other));
        state.tasks = [...state.tasks.filter((one) => one.state !== 'ready'), ...order];
        return null;
      }
      case 'unlink': links = links.filter((link) => link.task !== ask.key || link.other !== ask.other); return null;
      case 'unapprove': task.state = 'idea'; return null;
      case 'edit': task.text = ask.text; task.place = ask.place; return null;
      case 'remove': state.tasks = state.tasks.filter((one) => one !== task); return null;
      case 'start':
        if (!ask.anyway && busy() >= state.agents.limit) return `${state.agents.limit === 1 ? 'The agent is' : `All ${state.agents.limit} agents are`} busy by now. Start it again if you want it anyway.`;
        // Whoever was sent back has asked its question before.
        if (task.sent) answered.add(task.key);
        start(task);
        return null;
      case 'accept':
        if (state.onAccept.how === 'archive' || ask.only || task.elsewhere) return archive(task);
        task.accepted = state.onAccept.how;
        if (busy() < state.agents.limit) start(task);
        else {
          before.set(task.key, 'check');
          Object.assign(task, { state: 'sent', sent: { at: Date.now() } });
        }
        return null;
      case 'back': Object.assign(task, { accepted: undefined, state: 'ready', held: 'You stopped its agent, so it waits until you start it.', said: undefined, slides: undefined, questions: undefined, since: undefined, pane: false, sent: undefined }); state.tasks = [task, ...state.tasks.filter((one) => one !== task)]; return null;
      case 'unsend':
        if (!task.sent) return 'It was sent in the meantime.';
        Object.assign(task, { state: task.state === 'sent' ? before.get(task.key) ?? 'check' : task.state, sent: undefined, accepted: undefined });
        return null;
      case 'reply':
      case 'answer':
        if (ask.do === 'reply') {
          if (task.state === 'check' || task.state === 'stuck') before.set(task.key, task.state);
          Object.assign(task, { state: 'sent', sent: { message: ask.message, at: Date.now() }, accepted: undefined });
          return null;
        }
        answered.add(task.key);
        if (task.state === 'stuck') {
          before.set(task.key, 'stuck');
          Object.assign(task, { state: 'sent', sent: { message: Object.entries(ask.answers).flat().join('\n'), at: Date.now() } });
          return null;
        }
        start(task);
    }
    return null;
  };

  const tick = () => {
    let changed = false;
    // The user is away sooner here than in the plugin.
    for (const task of state.tasks.filter((one) => state.auto && one.state === 'ask')) {
      const step = (steps.get(task.key) ?? 0) + 1;
      steps.set(task.key, step);
      if (step < 8) continue;
      Object.assign(task, { state: 'stuck', answerable: true, said: 'I cannot go on without your answer. Nothing is half done.' });
      changed = true;
    }
    for (const task of state.tasks.filter((one) => one.state === 'working')) {
      const step = (steps.get(task.key) ?? 0) + 1;
      steps.set(task.key, step);
      if (task.accepted && step >= 2) {
        archive(task);
        changed = true;
      } else if (step === 2 && !answered.has(task.key)) {
        Object.assign(task, { state: 'ask', answerable: true, questions: [{ question: 'Where should it show up first?', options: [{ label: 'On the phone' }, { label: 'On the website' }] }] });
        changed = true;
      } else if (step >= (scripts[task.key]?.steps ?? 4)) {
        Object.assign(task, { state: task.sent ? 'sent' : 'check', said: scripts[task.key]?.said ?? 'It is built and tried out.\n\nTo see it: open the app.' });
        if (state.onAccept.how === 'merge') task.pullRequest ??= pull(Number(task.key.slice(1)) - 20);
        changed = true;
      }
    }
    const [sent] = state.tasks.filter((task) => task.state === 'sent').sort((one, other) => (one.sent?.at ?? 0) - (other.sent?.at ?? 0));
    if (state.auto && sent && busy() < state.agents.limit) { answered.add(sent.key); start(sent); changed = true; }
    const waiting = state.comparing ? undefined : queue().find((task) => !task.held && !linksOf(task)?.some(({ holds }) => holds));
    if (state.auto && waiting && busy() < state.agents.limit) { start(waiting); changed = true; }
    if (changed) publish();
  };
  if (!wanted.has('quiet')) setInterval(tick, 4000);

  const look = wanted.get('look') === 'light' ? LIGHT : DARK;
  return {
    first: { look, drafts: {}, open: null, buttons: wanted.has('buttons') ? [{ id: 'b1', name: 'Submit', prompt: '/submit' }] : [], state: picture() },
    ask: (ask) => new Promise<Answer>((resolve) => setTimeout(() => {
      if (ask.do === 'picture') {
        const data = `data:image/png;base64,${ask.data}`;
        // The same picture has the same name.
        const picture = [...pasted].find(([, one]) => one === data)?.[0] ?? `${Math.floor(Math.random() * 0xffffffff).toString(16).padStart(16, '0')}.png`;
        pasted.set(picture, data);
        return resolve({ ok: true, picture });
      }
      if (ask.do === 'archive') return resolve({ ok: true, archive: structuredClone(archived) });
      const error = change(ask);
      if (!error) publish();
      resolve(error ? { ok: false, error } : { ok: true });
    }, 180)),
    tell: (tell) => {
      console.debug('to the plugin', tell);
      if (tell.do === 'ready') ears.forEach((hear) => hear({ is: 'skills', skills: SKILLS }));
    },
    listen: (hear) => {
      ears.add(hear);
      return () => { ears.delete(hear); };
    },
    pictureAt: (name) => pasted.get(name) ?? '',
  };
}
