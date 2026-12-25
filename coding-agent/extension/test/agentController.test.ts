import assert from 'node:assert/strict';
import { test } from 'node:test';
import { AgentController, type Host } from '../src/agentController';
import type { FromEngine, ToEngine } from '../src/protocol';
import type { ToChat } from '../src/uiMessages';

/** An engine that only records what it gets. The test plays the answers. */
class Setup {
  readonly sent: ToEngine[] = [];
  readonly chat: ToChat[] = [];
  readonly diffs: string[] = [];
  starts = 0;
  receive!: (message: FromEngine) => void;
  crash!: (reason: string) => void;

  readonly controller = new AgentController({
    workspace: '/project',
    startMode: 'default',
    startEngine: async handlers => {
      this.starts++;
      this.receive = handlers.onMessage;
      this.crash = handlers.onCrash;
      return {
        send: message => {
          this.sent.push(message);
          if (message.type === 'init') {
            queueMicrotask(() => handlers.onMessage({ type: 'ready', protocolVersion: 1, sessionId: 's1', model: 'm', mode: 'default' }));
          }
        },
        dispose: async () => {},
      };
    },
    prepareTurn: async () => undefined,
    showDiff: request => this.diffs.push(`open ${request.approvalId}`),
    closeDiff: id => this.diffs.push(`close ${id}`),
    toChat: message => this.chat.push(message),
    toInspector: () => {},
    clearInspector: () => {},
    addBackgroundTask: async text => `queued: ${text}`,
    pick: async () => 0,
  } satisfies Host);

  last<T extends ToEngine['type']>(type: T): Extract<ToEngine, { type: T }> {
    const found = this.sent.findLast(message => message.type === type);
    assert.ok(found, `no ${type} was sent`);
    return found as Extract<ToEngine, { type: T }>;
  }

  async startTurn(): Promise<string> {
    await this.controller.handle({ type: 'send', text: 'Fix it' });
    return this.last('user_message').turnId;
  }

  askForEdit(turnId: string): void {
    this.receive({
      type: 'approval_request', turnId, approvalId: 'a1', callId: 'c1', tool: 'Edit', title: 'A.java', rule: 'default mode',
      preview: { kind: 'edit', path: 'A.java', before: 'a', after: 'b' },
    });
  }
}

test('two quick clicks start one turn and one engine', async () => {
  const setup = new Setup();
  await Promise.all([setup.controller.handle({ type: 'send', text: 'one' }), setup.controller.handle({ type: 'send', text: 'two' })]);
  assert.equal(setup.starts, 1);
  assert.equal(setup.sent.filter(message => message.type === 'user_message').length, 1);
});

test('an approval is answered once, and the diff opens and closes', async () => {
  const setup = new Setup();
  setup.askForEdit(await setup.startTurn());
  await setup.controller.handle({ type: 'answer', approvalId: 'a1', answer: 'deny', reason: 'wrong file' });
  await setup.controller.handle({ type: 'answer', approvalId: 'a1', answer: 'allow_once' });
  assert.deepEqual(setup.sent.filter(message => message.type === 'approval_answer'),
    [{ type: 'approval_answer', approvalId: 'a1', answer: 'deny', reason: 'wrong file' }]);
  assert.deepEqual(setup.diffs, ['open a1', 'close a1']);
});

test('the end of a turn closes its open questions', async () => {
  const setup = new Setup();
  const turnId = await setup.startTurn();
  setup.askForEdit(turnId);
  setup.receive({ type: 'turn_finished', turnId, reason: 'cancelled', text: '', steps: 1, costUsd: 0 });
  await setup.controller.handle({ type: 'answer', approvalId: 'a1', answer: 'allow_once' });
  assert.equal(setup.sent.filter(message => message.type === 'approval_answer').length, 0);
  assert.deepEqual(setup.chat.findLast(message => message.type === 'state'), { type: 'state', running: false, mode: 'default' });
});

test('after a crash the engine starts again with the same session, but not forever', async () => {
  const setup = new Setup();
  await setup.startTurn();
  setup.crash('boom');
  await new Promise(setImmediate);
  assert.equal(setup.starts, 2);
  assert.equal(setup.last('init').resumeSessionId, 's1');
  setup.crash('boom');
  await new Promise(setImmediate);
  setup.crash('boom');
  await new Promise(setImmediate);
  assert.equal(setup.starts, 3, 'after three crashes in a minute it waits for the user');
  await setup.startTurn();
  assert.equal(setup.starts, 4);
});

test('an old session is opened by a new engine and shown', async () => {
  const setup = new Setup();
  const turnId = await setup.startTurn();
  setup.receive({ type: 'turn_finished', turnId, reason: 'completed', text: '', steps: 1, costUsd: 0 });
  const resuming = setup.controller.handle({ type: 'send', text: '/resume' });
  await new Promise(setImmediate);
  setup.receive({
    type: 'command_result', requestId: setup.last('command').requestId, ok: true, data: { sessions: [{ id: 's0', title: 'Old' }] },
  });
  await resuming;
  assert.equal(setup.starts, 2);
  assert.equal(setup.last('init').resumeSessionId, 's0');
});

test('a fatal error is not tried again with the same session', async () => {
  const setup = new Setup();
  await setup.startTurn();
  setup.receive({ type: 'error', code: 'failed', message: 'This session is already open somewhere else.', fatal: true });
  await setup.startTurn();
  assert.equal(setup.starts, 2);
  assert.equal(setup.last('init').resumeSessionId, undefined);
});

test('a panel that was closed gets its content again', async () => {
  const setup = new Setup();
  const turnId = await setup.startTurn();
  setup.receive({ type: 'text_delta', turnId, text: 'Hello' });
  setup.chat.length = 0;
  await setup.controller.handle({ type: 'loaded' });
  assert.deepEqual(setup.chat.map(message => message.type), ['reset', 'user', 'text_delta', 'state']);
});

test('/background keeps the whole text and needs no chat engine', async () => {
  const setup = new Setup();
  await setup.controller.handle({ type: 'send', text: '/background Fix the  bug in A.java' });
  assert.equal(setup.starts, 0);
  assert.deepEqual(setup.chat.at(-1), { type: 'notice', text: 'queued: Fix the  bug in A.java', level: 'info' });
});
