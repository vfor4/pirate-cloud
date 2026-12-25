// Runs inside VS Code. Does the Phase 2 task through the same doors the chat panel uses.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import * as vscode from 'vscode';
import type { TestApi } from '../src/extension';
import type { ToChat } from '../src/uiMessages';

export async function run(): Promise<void> {
  const extension = vscode.extensions.getExtension<TestApi>('local.mini-coding-agent');
  assert.ok(extension, 'the extension is not installed');
  const { controller, onChatMessage, setApiKey } = await extension.activate();
  const file = join(vscode.workspace.workspaceFolders![0]!.uri.fsPath, 'Price.java');
  const messages: ToChat[] = [];
  let diffTab: vscode.Tab | undefined;

  // The panel itself: opening it must work with our security policy.
  await vscode.commands.executeCommand('codingAgent.chat.focus');

  const finished = new Promise<void>((resolve, reject) => {
    setTimeout(() => reject(new Error(`Timeout. Messages: ${JSON.stringify(messages).slice(-3000)}`)), 60_000);
    onChatMessage(message => {
      messages.push(message);
      if (message.type === 'turn_finished') resolve();
      if (message.type !== 'approval_request') return;
      const answer = () => controller.handle({ type: 'answer', approvalId: message.approvalId, answer: 'allow_once' });
      if (message.preview.kind !== 'edit') return void answer();
      setTimeout(() => {
        diffTab = vscode.window.tabGroups.all.flatMap(group => group.tabs).find(tab => tab.input instanceof vscode.TabInputTextDiff);
        assert.ok(readFileSync(file, 'utf8').includes('quantity > BULK'), 'nothing may change before the approval');
        void answer();
      }, 1500);
    });
  });

  await setApiKey('test-key-123456');
  await controller.handle({ type: 'send', text: 'Fix the failing test' });
  await finished;

  assert.ok(readFileSync(file, 'utf8').includes('quantity >= BULK'));
  assert.ok(diffTab, 'the change should open in the diff editor');
  const results = messages.filter(message => message.type === 'tool_finished');
  assert.deepEqual(results.map(result => result.status), ['error', 'ok', 'ok', 'ok']);
  assert.match(results.at(-1)!.text, /All tests passed$/);

  await vscode.commands.executeCommand('codingAgent.openInspector');
  const steps = controller.steps;
  assert.deepEqual(steps.map(step => step.kind),
    ['model_call', 'tool_call', 'model_call', 'tool_call', 'model_call', 'tool_call', 'model_call', 'tool_call', 'model_call']);
  const first = (await controller.traceDetail(0)) as { request: { model: string } };
  assert.equal(first.request.model, 'claude-sonnet-5-6');
  const edit = (await controller.traceDetail(5)) as { permission: string; why: string };
  assert.equal(edit.permission, 'allowed once by the user');
  assert.ok(!JSON.stringify(await controller.traceDetail(8)).includes('test-key-123456'));

  // A new engine goes on with the same session, like after a crash.
  controller.restart();
  await controller.handle({ type: 'send', text: '/cost' });
  const cost = messages.findLast(message => message.type === 'notice');
  assert.ok(cost?.type === 'notice' && cost.text.includes('5 model calls'), JSON.stringify(cost));

  await controller.handle({ type: 'send', text: '/rewind 1' });
  assert.ok(readFileSync(file, 'utf8').includes('quantity > BULK'));
}
