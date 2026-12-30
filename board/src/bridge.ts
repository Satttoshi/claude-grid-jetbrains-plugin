// What the page and the plugin say to each other. Both sides check VERSION, so that a change to this file cannot go
// unnoticed on the other side (dev.claudegrid.board.BoardPage).

export const VERSION = 4;

/**
 * `ask`: an agent waits for an answer. `check`: it says it is done. `stuck`: it cannot go on. `sent`: the user has sent it
 * back, and that waits for a free agent.
 */
export type TaskState = 'idea' | 'ready' | 'working' | 'ask' | 'check' | 'stuck' | 'sent';

export interface Question {
  question: string;
  options: { label: string; description?: string }[];
  multiSelect?: boolean;
}

/** Something to look at or listen to. `before` is the same as it was before the agent has changed it. */
export interface Exhibit {
  kind: 'picture' | 'sound' | 'film';
  src: string;
  before?: string;
  caption?: string;
}

/** What an agent shows with its report. */
export interface Slide {
  title: string;
  text?: string;
  show: Exhibit[];
}

export interface Task {
  /** Stays the same as long as the task is there. */
  key: string;
  /** Stands for the text, so that nothing is decided about one that was not on the page. */
  seen: string;
  number: number | null;
  /** The category. */
  place: string;
  state: TaskState;
  /** The first line is the title. */
  text: string;
  /** What the agent has reported, or why it cannot go on. */
  said?: string;
  slides?: Slide[];
  questions?: Question[];
  /** The questions can be answered here. Otherwise they are asked in its pane. */
  answerable?: boolean;
  /** What it wants to be allowed to do, in one sentence. That is decided in its pane. */
  permission?: string;
  /** Why it has to be approved again. */
  hint?: string;
  /** Why auto mode does not start it, although it is approved. */
  held?: string;
  /** What the user has sent back and no agent has got yet. `held` says why it did not go out: then it waits for the user. */
  sent?: { message: string; held?: string };
  /** When the agent has started, in milliseconds. */
  since?: number;
  /** It has a pane, open or in the dock. */
  pane?: boolean;
}

/** A category. */
export interface Place {
  name: string;
  /** What agents are told with every task of this category. */
  note: string;
  /** Stands for what is in it. */
  seen: string;
}

export interface BoardState {
  tasks: Task[];
  places: Place[];
  agents: { active: number; limit: number };
  /** Approved tasks start by themselves. */
  auto: boolean;
  /** Why the plugin has switched that off. */
  autoOff?: string;
  done: number;
  /** Why the list or the settings of the project cannot be used. */
  problem?: string;
}

export const COLOURS = ['ground', 'panel', 'line', 'text', 'quiet', 'accent', 'on-accent', 'link', 'good', 'bad', 'hover'] as const;

/** The theme of the IDE. */
export interface Look {
  dark: boolean;
  colours: Record<(typeof COLOURS)[number], string>;
  font: string;
  mono: string;
  size: number;
  /** The user does not want anything to move. */
  still: boolean;
}

/**
 * A button of the user for finished tasks: it sends a prompt to the agent that has worked on the task. The plugin keeps
 * them on this computer and never reads them from the project, so that no repository can bring one.
 */
export interface OwnButton {
  id: string;
  name: string;
  prompt: string;
}

/** What can be typed as `/name` in a session: a skill or a command, of the project or of the user. */
export interface Skill {
  name: string;
  means: string;
  /** What may follow the name, such as `[issue]`. */
  hint?: string;
  /** From the home directory, so it is there in every project. */
  personal: boolean;
}

/** What the page needs before it draws anything, so that its first picture is the right one. */
export interface First {
  look: Look;
  /** Null if the list was not read yet. */
  state: BoardState | null;
  /** Texts somebody was typing, by the name of their field. */
  drafts: Record<string, string>;
  open: string | null;
  buttons: OwnButton[];
}

/** Changes one task. */
export type TaskAsk =
  | { do: 'edit'; key: string; text: string; place: string }
  | { do: 'approve' | 'unapprove' | 'remove' | 'start' | 'accept' | 'back'; key: string }
  /** If no agent is free, the message goes out as soon as one is. Until then `unsend` takes it back. */
  | { do: 'reply'; key: string; message: string }
  | { do: 'unsend'; key: string }
  | { do: 'answer'; key: string; answers: Record<string, string> };

/** Changes something; the plugin may refuse. `seen` is what was on the page. */
export type Ask =
  | (TaskAsk & { seen: string })
  | { do: 'add'; text: string; place: string; approve: boolean }
  | { do: 'auto'; on: boolean }
  /** Removing a category removes its tasks as well. */
  | { do: 'removePlace'; name: string; seen: string }
  | { do: 'addPlace'; name: string }
  | { do: 'notePlace'; name: string; note: string };

/** Needs no answer. */
export type Tell =
  /** The page is drawn and hears what the plugin says. */
  | { do: 'ready' }
  /** The user does not want anything to move. Only the page can ask the system for that. */
  | { do: 'still'; on: boolean }
  /** The pointer is on this task, or it is chosen with the keys: its pane lights up. */
  | { do: 'point'; key: string | null }
  /** Brings its pane to the front; `focus` puts the cursor there as well. */
  | { do: 'show'; key: string; focus: boolean }
  /** Back to the pane the user came from. */
  | { do: 'leave' }
  | { do: 'open'; key: string | null }
  /** Slides are shown, and want the whole tool window for that; or no longer. */
  | { do: 'present'; on: boolean }
  | { do: 'draft'; name: string; text: string }
  /** The user is about to name a skill, so they are read again. */
  | { do: 'skills' }
  /** Opens a web address in the user's browser. */
  | { do: 'browse'; url: string }
  /** All of them, after the user has changed one. */
  | { do: 'buttons'; buttons: OwnButton[] };

export type Answer = { ok: true } | { ok: false; error: string };

export type FromPlugin =
  | { is: 'look'; look: Look }
  | { is: 'state'; state: BoardState }
  | { is: 'answer'; id: number; answer: Answer }
  | { is: 'skills'; skills: Skill[] }
  /** The user has chosen the pane of this task. */
  | { is: 'chosen'; key: string }
  /** The user has come here with the keys. */
  | { is: 'focus' }
  /** A page that nobody sees must not go on drawing. The browser does not tell it. */
  | { is: 'seen'; seen: boolean };

export interface Bridge {
  first: First;
  ask(ask: Ask): Promise<Answer>;
  tell(tell: Tell): void;
  listen(hear: (message: FromPlugin) => void): () => void;
}

/** What the plugin puts into the page in place of the comment in index.html. */
export interface Plugin {
  version: number;
  first: First;
  send(message: string): void;
  hear?(message: FromPlugin): void;
}

declare global {
  interface Window {
    claudeGrid?: Plugin;
  }
}
