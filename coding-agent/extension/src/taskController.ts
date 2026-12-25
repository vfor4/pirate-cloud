import { randomUUID } from 'node:crypto';
import type { EngineOptions } from './engineProcess';
import type { BackgroundTask, FromTasks, ToTasks, TraceStep } from './protocol';

export interface TaskEngine {
  send(message: ToTasks): void;
  dispose(): Promise<void>;
}

/** What this needs from VS Code. An interface, so that the logic can be tested without an editor. */
export interface TaskHost {
  workspace: string;
  /** Undefined if there is no API key. */
  startEngine(handlers: Pick<EngineOptions<FromTasks>, 'onMessage' | 'onCrash'>): Promise<TaskEngine | undefined>;
  /** The list or the problem is different now. */
  changed(): void;
  /** A task has just ended. */
  ended(task: BackgroundTask): void;
  /** Asks before something is deleted. */
  confirm(question: string): Promise<boolean>;
}

const RESTART_AFTER_MS = 10_000;
const MAX_CRASHES = 3;

type Answer = Extract<FromTasks, { type: 'task_result' }>;

export const isOver = (task: BackgroundTask): boolean => task.state !== 'queued' && task.state !== 'running';

/** Talks to the engine that runs background tasks. It is a second process, so a chat and its restarts do not disturb them. */
export class TaskController {
  private engine?: TaskEngine;
  private starting?: Promise<boolean>;
  private closing: Promise<void> = Promise.resolve();
  private crashes = 0;
  private timer?: NodeJS.Timeout;
  private known?: Map<string, BackgroundTask>;
  private readonly waiting = new Map<string, (answer: Answer) => void>();
  tasks: BackgroundTask[] = [];
  /** Why nothing starts at the moment, or empty. */
  problem = '';

  constructor(private readonly host: TaskHost) {}

  /** False if there is no API key. */
  start(): Promise<boolean> {
    this.starting ??= this.startEngine();
    return this.starting;
  }

  private async startEngine(): Promise<boolean> {
    await this.closing;
    this.engine = await this.host.startEngine({
      onMessage: message => this.receive(message),
      onCrash: reason => this.crashed(reason),
    });
    if (!this.engine) this.starting = undefined;
    return this.engine !== undefined;
  }

  async add(text: string): Promise<string> {
    if (!text) throw new Error('Say what to do: /background <task>');
    if (!(await this.start())) throw new Error('Background tasks need an API key.');
    await this.ask({ type: 'add_task', project: this.host.workspace, text });
    return 'The task is in the queue. It works on a copy of your last commit. See the Tasks view.';
  }

  cancel(task: BackgroundTask): Promise<unknown> {
    return this.ask({ type: 'cancel_task', id: task.id });
  }

  async discard(task: BackgroundTask): Promise<void> {
    const answer = await this.request({ type: 'discard_task', id: task.id, confirmed: false });
    if (answer.needsConfirmation) {
      if (await this.host.confirm(answer.message ?? '')) await this.ask({ type: 'discard_task', id: task.id, confirmed: true });
    } else if (!answer.ok) {
      throw new Error(answer.message);
    }
  }

  async steps(id: string): Promise<TraceStep[]> {
    return ((await this.ask({ type: 'get_steps', id })) as { steps: TraceStep[] }).steps;
  }

  async step(id: string, stepId: number): Promise<unknown> {
    return ((await this.ask({ type: 'get_step', id, stepId })) as { record: unknown }).record;
  }

  /** Unfinished tasks go on with the new engine. */
  async restart(): Promise<void> {
    this.stop();
    await this.start();
  }

  dispose(): void {
    this.stop();
  }

  private stop(): void {
    clearTimeout(this.timer);
    if (this.engine) this.closing = this.engine.dispose();
    this.engine = undefined;
    this.starting = undefined;
    this.failAll('The engine for background tasks was stopped.');
  }

  private async ask(message: ToTasks): Promise<unknown> {
    const answer = await this.request(message);
    if (!answer.ok) throw new Error(answer.message);
    return answer.data;
  }

  private request(message: ToTasks): Promise<Answer> {
    const engine = this.engine;
    if (!engine) return Promise.reject(new Error('The engine for background tasks is not running.'));
    const requestId = randomUUID();
    return new Promise(resolve => {
      this.waiting.set(requestId, resolve);
      engine.send({ ...message, requestId });
    });
  }

  private receive(message: FromTasks): void {
    if (message.type === 'task_result') {
      this.waiting.get(message.requestId)?.(message);
      this.waiting.delete(message.requestId);
    } else if (message.type === 'tasks') {
      this.crashes = 0;
      this.tasks = message.tasks;
      this.problem = message.problem;
      const before = this.known;
      this.known = new Map(message.tasks.map(task => [task.id, task]));
      this.host.changed();
      for (const task of message.tasks) {
        const old = before?.get(task.id);
        // Several windows can be open. The one that did the work tells you, and the one with the project.
        const concernsUs = message.active || task.project === this.host.workspace;
        if (old && !isOver(old) && isOver(task) && concernsUs) this.host.ended(task);
      }
    }
  }

  private crashed(reason: string): void {
    this.engine = undefined;
    this.starting = undefined;
    this.failAll(reason);
    const again = ++this.crashes <= MAX_CRASHES;
    this.problem = `${reason}. ${again ? 'It starts again in a moment.' : 'See the output channel "Coding Agent".'}`;
    this.host.changed();
    if (again) this.timer = setTimeout(() => void this.start(), RESTART_AFTER_MS);
  }

  private failAll(message: string): void {
    for (const [requestId, resolve] of this.waiting) resolve({ type: 'task_result', requestId, ok: false, message });
    this.waiting.clear();
  }
}
