import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { BackgroundTask, FromTasks, ToTasks } from '../src/protocol';
import { TaskController } from '../src/taskController';

class Setup {
  readonly sent: ToTasks[] = [];
  readonly ended: string[] = [];
  readonly questions: string[] = [];
  hasKey = true;
  agrees = false;
  receive!: (message: FromTasks) => void;
  crash!: (reason: string) => void;
  /** How the engine answers a request. */
  reply: (message: ToTasks) => Omit<Extract<FromTasks, { type: 'task_result' }>, 'type' | 'requestId'> = () => ({ ok: true });

  readonly controller = new TaskController({
    workspace: '/project',
    startEngine: async handlers => {
      if (!this.hasKey) return undefined;
      this.receive = handlers.onMessage;
      this.crash = handlers.onCrash;
      return {
        send: message => {
          this.sent.push(message);
          queueMicrotask(() => handlers.onMessage({ type: 'task_result', requestId: message.requestId!, ...this.reply(message) }));
        },
        dispose: async () => {},
      };
    },
    changed: () => {},
    ended: task => this.ended.push(task.id),
    confirm: async question => {
      this.questions.push(question);
      return this.agrees;
    },
  });

  list(active: boolean, ...tasks: BackgroundTask[]): void {
    this.receive({ type: 'tasks', active, problem: '', tasks });
  }
}

const task = (id: string, state: BackgroundTask['state'], project = '/project'): BackgroundTask =>
  ({ id, state, project, text: 'x', note: '', costUsd: 0, branch: `agent/${id}`, schedule: null });

test('tells once when a task ends, but not about old ones', async () => {
  const setup = new Setup();
  await setup.controller.start();
  setup.list(true, task('old', 'failed'), task('new', 'running'));
  setup.list(true, task('old', 'failed'), task('new', 'needs_review'));
  setup.list(true, task('old', 'failed'), task('new', 'needs_review'));
  assert.deepEqual(setup.ended, ['new']);
});

test('a window that does not do the work only tells about its own project', async () => {
  const setup = new Setup();
  await setup.controller.start();
  setup.list(false, task('mine', 'running'), task('other', 'running', '/other'));
  setup.list(false, task('mine', 'failed'), task('other', 'failed', '/other'));
  assert.deepEqual(setup.ended, ['mine']);
});

test('discard asks first, and a no deletes nothing', async () => {
  const setup = new Setup();
  await setup.controller.start();
  setup.reply = message => message.type === 'discard_task' && !message.confirmed
    ? { ok: false, needsConfirmation: true, message: 'NOT MERGED' } : { ok: true };
  await setup.controller.discard(task('a', 'failed'));
  assert.deepEqual(setup.questions, ['NOT MERGED']);
  assert.equal(setup.sent.length, 1);
  setup.agrees = true;
  await setup.controller.discard(task('a', 'failed'));
  assert.deepEqual(setup.sent.map(message => message.type === 'discard_task' && message.confirmed), [false, false, true]);
});

test('errors reach the user, also without a key and after a crash', async () => {
  const setup = new Setup();
  setup.hasKey = false;
  await assert.rejects(setup.controller.add('x'), /API key/);
  setup.hasKey = true;
  await assert.rejects(setup.controller.add(''), /Say what to do/);
  setup.reply = () => ({ ok: false, message: 'no such folder' });
  await assert.rejects(setup.controller.add('x'), /no such folder/);
  setup.crash('The engine ended with code 1');
  assert.match(setup.controller.problem, /code 1.*starts again/);
  await assert.rejects(setup.controller.steps('a'), /not running/);
  setup.controller.dispose(); // or the timer for the restart keeps the test alive
});
