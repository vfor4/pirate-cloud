import { randomUUID } from 'node:crypto';
import type { EngineOptions } from './engineProcess';
import type { ApprovalRequest, EditorContext, FromEngine, Mode, ToEngine, TraceStep } from './protocol';
import { PROTOCOL_VERSION } from './protocol';
import type { FromChat, ToChat } from './uiMessages';

export interface Engine {
  send(message: ToEngine): void;
  dispose(): void;
}

/** What the controller needs from VS Code. An interface, so that the logic can be tested without an editor. */
export interface Host {
  workspace: string;
  startMode: Mode;
  configFile?: string;
  /** Undefined if the user did not give an API key. */
  startEngine(handlers: Pick<EngineOptions, 'onMessage' | 'onCrash'>): Promise<Engine | undefined>;
  /** Saves open files first, because the agent reads the disk and not the editor. */
  prepareTurn(): Promise<EditorContext | undefined>;
  showDiff(request: ApprovalRequest): void;
  closeDiff(approvalId: string): void;
  toChat(message: ToChat): void;
  toInspector(step: TraceStep): void;
  clearInspector(): void;
  pickRequest(requests: string[]): Promise<number | undefined>;
}

const MAX_CRASHES_PER_MINUTE = 3;

/** Moves messages between the chat panel and the engine, and keeps the engine alive. All agent logic is in Java. */
export class AgentController {
  private engine?: Engine;
  private starting?: Promise<boolean>;
  private ready?: (ok: boolean) => void;
  private turnId?: string;
  private mode: Mode;
  private sessionId?: string;
  private crashes: number[] = [];
  private readonly history: ToChat[] = [];
  private readonly approvals = new Map<string, ApprovalRequest>();
  private readonly waiting = new Map<string, (message: FromEngine) => void>();
  readonly steps: TraceStep[] = [];

  constructor(private readonly host: Host) {
    this.mode = host.startMode;
  }

  // ---- from the chat panel ----

  async handle(message: FromChat): Promise<void> {
    switch (message.type) {
      case 'loaded':
        // The panel lost its content, for example because it was moved. Draw everything again.
        this.host.toChat({ type: 'reset' });
        for (const old of this.history) this.host.toChat(old);
        this.sendState();
        return;
      case 'send':
        return this.submit(message.text.trim());
      case 'stop':
        if (this.turnId) this.engine?.send({ type: 'cancel', turnId: this.turnId });
        return;
      case 'set_mode':
        this.setMode(message.mode);
        return;
      case 'show_diff': {
        const request = this.approvals.get(message.approvalId);
        if (request) this.host.showDiff(request);
        return;
      }
      case 'answer':
        this.answer(message);
        return;
    }
  }

  private async submit(text: string): Promise<void> {
    if (!text) return;
    if (this.turnId) return this.notice('The agent is still working. Stop it first.', 'error');
    if (text.startsWith('/')) return this.command(text);
    // Taken now, so that a second click cannot start a second turn while files are being saved.
    const turnId = randomUUID();
    this.turnId = turnId;
    this.sendState();
    const context = await this.host.prepareTurn();
    if (!(await this.ensureEngine())) {
      this.turnId = undefined;
      this.sendState();
      return;
    }
    const note = context && `${context.activeFile}${context.selection ? `:${context.selection.startLine}-${context.selection.endLine}` : ''}`;
    this.show({ type: 'user', text, note });
    this.engine?.send({ type: 'user_message', turnId, text, context });
  }

  private setMode(mode: Mode): void {
    this.mode = mode;
    this.engine?.send({ type: 'set_mode', mode });
    this.sendState();
  }

  private answer(message: Extract<FromChat, { type: 'answer' }>): void {
    if (!this.approvals.delete(message.approvalId)) return;
    this.host.closeDiff(message.approvalId);
    this.engine?.send({ ...message, type: 'approval_answer' });
    const outcome = { allow_once: 'Allowed once', allow_always: 'Always allowed', deny: 'Denied' }[message.answer];
    this.show({
      type: 'approval_closed',
      approvalId: message.approvalId,
      outcome: message.reason ? `${outcome}: ${message.reason}` : outcome,
    });
  }

  private async command(line: string): Promise<void> {
    const [name = '', argument = ''] = line.slice(1).split(/\s+/, 2);
    if (name === 'mode') {
      if (argument === 'default' || argument === 'acceptEdits' || argument === 'plan') this.setMode(argument);
      return this.notice(`Mode: ${this.mode}`);
    }
    if (!(await this.ensureEngine())) return;
    this.show({ type: 'user', text: line });
    try {
      const args = await this.argumentsFor(name, argument);
      if (!args) return;
      const data = await this.ask(name, args);
      if (name === 'clear') {
        this.history.length = 0;
        this.host.toChat({ type: 'reset' });
      }
      this.notice(describeResult(name, args, data));
    } catch (error) {
      this.notice((error as Error).message, 'error');
    }
  }

  /** Undefined if the user closed the list without choosing. */
  private async argumentsFor(name: string, argument: string): Promise<Record<string, unknown> | undefined> {
    if (name !== 'rewind') return argument ? { value: argument } : {};
    if (argument) return { to: Number(argument) };
    const { requests } = (await this.ask('rewind', {})) as { requests: string[] };
    if (requests.length === 0) throw new Error('There is nothing to go back to.');
    const index = await this.host.pickRequest(requests);
    return index === undefined ? undefined : { to: index + 1 };
  }

  // ---- requests with an answer ----

  private ask(name: string, args: Record<string, unknown>): Promise<unknown> {
    return this.request(requestId => ({ type: 'command', requestId, name, args })).then(answer => {
      if (answer.type !== 'command_result' || !answer.ok) {
        throw new Error((answer.type === 'command_result' && answer.message) || 'The command failed.');
      }
      return answer.data;
    });
  }

  async traceDetail(stepId: number): Promise<unknown> {
    const answer = await this.request(requestId => ({ type: 'get_trace', requestId, stepId }));
    return answer.type === 'trace_detail' ? answer.record : answer;
  }

  private request(build: (requestId: string) => ToEngine): Promise<FromEngine> {
    const engine = this.engine;
    if (!engine) return Promise.reject(new Error('The engine is not running.'));
    const requestId = randomUUID();
    return new Promise(resolve => {
      this.waiting.set(requestId, resolve);
      engine.send(build(requestId));
    });
  }

  // ---- engine ----

  private ensureEngine(): Promise<boolean> {
    // One start at a time, however many callers are waiting for it.
    this.starting ??= this.startEngine();
    return this.starting;
  }

  private async startEngine(): Promise<boolean> {
    const engine = await this.host.startEngine({
      onMessage: message => this.receive(message),
      onCrash: reason => this.crashed(reason),
    });
    if (!engine) {
      this.starting = undefined;
      return false;
    }
    this.engine = engine;
    return new Promise(resolve => {
      this.ready = resolve;
      engine.send({
        type: 'init',
        protocolVersion: PROTOCOL_VERSION,
        workspace: this.host.workspace,
        mode: this.mode,
        config: this.host.configFile || undefined,
        resumeSessionId: this.sessionId,
      });
    });
  }

  private receive(message: FromEngine): void {
    switch (message.type) {
      case 'ready':
        if (this.sessionId !== message.sessionId) {
          this.steps.length = 0; // the numbers of an old session would open the wrong records
          this.host.clearInspector();
        }
        this.sessionId = message.sessionId;
        this.ready?.(true);
        break;
      case 'approval_request':
        this.approvals.set(message.approvalId, message);
        this.show(message);
        if (message.preview.kind === 'edit') this.host.showDiff(message);
        break;
      case 'trace_step':
        this.steps.push(message);
        this.host.toInspector(message);
        break;
      case 'command_result':
      case 'trace_detail':
        this.waiting.get(message.requestId)?.(message);
        this.waiting.delete(message.requestId);
        break;
      case 'turn_finished':
        this.show(message);
        this.endTurn();
        break;
      case 'error':
        this.notice(message.message, 'error');
        for (const resolve of this.waiting.values()) resolve(message);
        this.waiting.clear();
        break;
      default:
        this.show(message);
    }
  }

  private crashed(reason: string): void {
    const wasReady = this.sessionId !== undefined;
    this.engine = undefined;
    this.starting = undefined;
    for (const resolve of this.waiting.values()) {
      resolve({ type: 'error', code: 'crashed', message: reason, fatal: true });
    }
    this.waiting.clear();
    const wasRunning = this.turnId !== undefined;
    this.endTurn();
    this.ready?.(false);
    this.ready = undefined;

    const now = Date.now();
    this.crashes = [...this.crashes.filter(time => now - time < 60_000), now];
    const giveUp = !wasReady || this.crashes.length >= MAX_CRASHES_PER_MINUTE;
    this.notice(
      `${reason}. ${wasRunning ? 'The running work was lost. ' : ''}${giveUp ? 'It starts again with your next message. See the output channel "Coding Agent".' : 'Starting it again.'}`,
      'error',
    );
    if (!giveUp) void this.ensureEngine();
  }

  private endTurn(): void {
    this.turnId = undefined;
    // A question of a turn that is over can no longer be answered.
    for (const id of this.approvals.keys()) {
      this.host.closeDiff(id);
      this.show({ type: 'approval_closed', approvalId: id, outcome: 'Not answered' });
    }
    this.approvals.clear();
    this.sendState();
  }

  restart(): void {
    this.engine?.dispose();
    this.engine = undefined;
    this.starting = undefined;
    this.endTurn();
    this.notice('The engine starts again with your next message.');
  }

  dispose(): void {
    this.engine?.dispose();
  }

  // ---- to the chat panel ----

  private show(message: ToChat): void {
    this.history.push(message);
    this.host.toChat(message);
  }

  private notice(text: string, level: 'info' | 'error' = 'info'): void {
    this.show({ type: 'notice', text, level });
  }

  private sendState(): void {
    this.host.toChat({ type: 'state', running: this.turnId !== undefined, mode: this.mode });
  }
}

function describeResult(name: string, args: Record<string, unknown>, data: unknown): string {
  if (name === 'clear') return 'New conversation. The files stay as they are.';
  if (name === 'rewind') {
    const { restored, kept } = data as { restored: string[]; kept: string[] };
    return [
      `Back to before request ${args['to']}. Files restored: ${restored.join(', ') || 'none'}.`,
      kept.length ? `NOT restored, because they were changed after the agent's edit: ${kept.join(', ')}.` : '',
      'Changes made by commands are not undone.',
    ].filter(Boolean).join('\n');
  }
  const text = (data as { text?: string } | undefined)?.text;
  return text ?? 'Done.';
}
