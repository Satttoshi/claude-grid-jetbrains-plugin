// What the page and the plugin say to each other. Both sides check VERSION, so that a change to this file cannot go
// unnoticed on the other side (dev.claudegrid.board.BoardPage).

export const VERSION = 15;

/**
 * `ask`: an agent waits for an answer. `check`: it says it is done. `stuck`: it cannot go on. `sent`: the user has sent it
 * back, and like `ready` it waits to be started.
 */
export type TaskState = 'idea' | 'ready' | 'working' | 'ask' | 'check' | 'stuck' | 'sent';

/**
 * What happens once the user accepts a task. `archive`: it goes to the archive, and that is all. Otherwise its agent does the
 * rest first: `commit` its changes, `merge` the pull request that agents open then for every task, or what the user has
 * written (`own`).
 */
export type OnAccept = 'archive' | 'commit' | 'merge' | 'own';

export interface Question {
  question: string;
  options: { label: string; description?: string }[];
  multiSelect?: boolean;
}

/**
 * How a text of the user names a picture that was pasted into it: as in Markdown, with the way from the list to the file. The
 * groups are its number, which those of older versions do not have, and its name for `Bridge.pictureAt`.
 */
export const PICTURE = /!\[(?:Image #(\d{1,3})|[^\]\n]*)\]\(pictures\/([0-9a-f]{16}\.(?:png|jpg))\)/;

/** Stands in the words for the picture with this number, as in Claude Code. */
export const MENTION = /\[Image #(\d{1,3})\]/;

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

/**
 * What another task has to do with an approved one: it should start `after` it, or only not while an agent works on it
 * (`apart`). Claude has found that out; the user can remove it.
 */
export interface TaskLink {
  kind: 'after' | 'apart';
  /** The other task. */
  key: string;
  number: number;
  why: string;
  /** In auto mode it does not start because of that right now. */
  holds: boolean;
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
  /** The highest number of a picture in what the user has written about it so far, also in messages that are not here. */
  pictures?: number;
  /** The user has accepted it, and its agent does this before it goes to the archive. */
  accepted?: OnAccept;
  /** No agent on this computer has worked on this text, so accepting it only takes it to the archive. */
  elsewhere?: boolean;
  /** What the agent has reported, or why it cannot go on. */
  said?: string;
  slides?: Slide[];
  /** The one with the work on it, as soon as an agent has reported it, and from then on in every state. */
  pullRequest?: { name: string; url: string };
  /** What its agent asks. One that is stuck has asked while the user was away, and gets the answer once an agent is free. */
  questions?: Question[];
  /** The questions can be answered here. Otherwise they are asked in its pane. */
  answerable?: boolean;
  /** If nobody answers soon, auto mode sets the task aside and goes on with the next one. */
  aside?: boolean;
  /** What it wants to be allowed to do, in one sentence. That is decided in its pane. */
  permission?: string;
  /** Why it has to be approved again. */
  hint?: string;
  /** Why auto mode goes past it, although it is approved. The page marks it then. */
  held?: string;
  /** Only for an approved one, and only as long as the other task is not done. */
  links?: TaskLink[];
  /**
   * What the user has sent back and no agent has got yet, and when, in milliseconds. Without a `message` it is what comes after
   * accepting it. `lost`: it was given to its agent, but did not arrive there. That says why, and how it goes on.
   */
  sent?: { message?: string; at: number; lost?: string };
  /** When the agent has started, in milliseconds. */
  since?: number;
  /** It has a pane, open or in the dock. */
  pane?: boolean;
}

/** A task the user has accepted. */
export interface Archived {
  /** The task has the same one when it is brought back. */
  key: string;
  seen: string;
  number: number | null;
  place: string;
  text: string;
  /** When it was accepted, as in 2026-12-31. */
  day?: string;
  said?: string;
  pullRequest?: { name: string; url: string };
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
  /** Those of one state in their order: the approved ones as they are to start, all others as in the list. */
  tasks: Task[];
  places: Place[];
  /** `limit`: how many may work at the same time, from 1 to `most`. More can be `active`: the user can lower it, or start one anyway. */
  agents: { active: number; limit: number; most: number };
  /** The address of the pictures that texts name, up to their names. */
  pictures: string;
  /** Approved tasks start by themselves. */
  auto: boolean;
  /** Why the plugin has switched that off. */
  autoOff?: string;
  /** What happens once a task is accepted. The `prompt` is only used with `own`, but kept. */
  onAccept: { how: OnAccept; prompt: string };
  /** Claude looks which approved tasks depend on each other. Auto mode waits for that. */
  comparing?: boolean;
  /** Why it could not. */
  notCompared?: string;
  /** How many tasks are in the archive. */
  done: number;
  /** Why the list or the settings of the project cannot be used. */
  problem?: string;
}

export const COLOURS = ['ground', 'panel', 'line', 'text', 'quiet', 'accent', 'on-accent', 'link', 'good', 'bad', 'idea', 'hover'] as const;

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

/** What can be typed as `/name` in a session: a skill or a command, of the project, of the user or of a plugin (`/plugin:name`). */
export interface Skill {
  name: string;
  means: string;
  /** What may follow the name, such as `[issue]`. */
  hint?: string;
  /** From the home directory, or of a plugin the user has switched on for all projects, so it is there in every one. */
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
  | { do: 'approve' | 'unapprove' | 'remove' | 'back'; key: string }
  /** Refused while as many agents are at work as the user allows, unless they want it `anyway`. */
  | { do: 'start'; key: string; anyway?: boolean }
  /** With `only` it goes to the archive, whatever else should happen then. */
  | { do: 'accept'; key: string; only?: boolean }
  /** The message goes out once the task is started, by the user or in auto mode. Until then `unsend` takes it back. */
  | { do: 'reply'; key: string; message: string }
  | { do: 'unsend'; key: string }
  /** Puts an approved task in front of another one, or at the end. In front of one that it needs, that link is gone. */
  | { do: 'move'; key: string; before: string | null }
  /** Removes what holds it back from the `other` one. It is not found again unless one of their texts changes. */
  | { do: 'unlink'; key: string; other: string }
  | { do: 'answer'; key: string; answers: Record<string, string> };

/** Changes something; the plugin may refuse. `seen` is what was on the page. */
export type Ask =
  | (TaskAsk & { seen: string })
  | { do: 'add'; text: string; place: string; approve: boolean }
  | { do: 'auto'; on: boolean }
  /** How many agents may work at the same time. */
  | { do: 'limit'; to: number }
  /** What happens once a task is accepted, from now on. Like the user's buttons it is never read from the project. */
  | { do: 'onAccept'; how: OnAccept; prompt?: string }
  /** Keeps a PNG or JPEG file, given as Base64. The answer has its name. */
  | { do: 'picture'; data: string }
  /** The answer has the tasks that were accepted last, the newest first. */
  | { do: 'archive' }
  /** Takes a task out of the archive: it waits for the user again, as before it was accepted. */
  | { do: 'bringBack'; key: string; seen: string }
  /** Looks again which tasks depend on each other, after that has failed. */
  | { do: 'compare' }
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
  /** The user has thrown this text away. Pictures that only it has named are deleted. */
  | { do: 'drop'; text: string }
  /** The user is about to name a skill, so they are read again. */
  | { do: 'skills' }
  /** Opens a web address in the user's browser. */
  | { do: 'browse'; url: string }
  /** All of them, after the user has changed one. */
  | { do: 'buttons'; buttons: OwnButton[] };

export type Answer = { ok: true; picture?: string; archive?: Archived[] } | { ok: false; error: string };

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
  /** The address of the picture with this name. */
  pictureAt(name: string): string;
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
