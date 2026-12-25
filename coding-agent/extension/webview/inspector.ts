import type { TraceStep } from '../src/protocol';
import type { FromInspector, ToInspector } from '../src/uiMessages';
import { byId, el, money, vscode } from './dom.js';

const list = byId('steps');
const detail = byId('detail');
const post = (message: FromInspector) => vscode.postMessage(message);
let current = -1;

type Json = Record<string, any>;

function addStep(step: TraceStep): void {
  const button = el('button', step.kind === 'tool_call' ? 'step tool' : 'step', '',
    el('span', step.failed ? 'title error' : 'title', `${step.stepId + 1}. ${{ model_call: 'Model', tool_call: 'Tool', compaction: 'Context' }[step.kind]}: ${step.title}`),
    el('span', 'muted', step.costUsd ? money(step.costUsd) : `${step.durationMs} ms`));
  button.onclick = () => {
    current = step.stepId;
    for (const other of list.children) other.removeAttribute('aria-current');
    button.setAttribute('aria-current', 'true');
    post({ type: 'open', stepId: step.stepId });
  };
  list.append(button);
}

function facts(rows: [string, unknown][]): HTMLElement {
  const table = el('table', 'facts');
  for (const [name, value] of rows) {
    if (value === undefined || value === null || value === '') continue;
    table.append(el('tr', '', '', el('td', '', name), el('td', '', String(value))));
  }
  return table;
}

function section(title: string, content: unknown, open = false): HTMLElement {
  const text = typeof content === 'string' ? content : JSON.stringify(content, null, 2);
  const details = el('details', '', '', el('summary', '', title), el('pre', '', text ?? ''));
  details.open = open;
  return details;
}

function modelCall(record: Json): HTMLElement[] {
  const usage: Json = record['response']?.usage ?? {};
  const read = usage['cache_read_input_tokens'] ?? 0;
  const written = usage['cache_creation_input_tokens'] ?? 0;
  const prompt = (usage['input_tokens'] ?? 0) + read + written;
  const request: Json = record['request'] ?? {};
  const messages: Json[] = request['messages'] ?? [];
  return [
    facts([
      ['Error', record['error']],
      ['Agent', record['agent']],
      ['Model', request['model']],
      ['Stop reason', record['response']?.stop_reason],
      ['Attempt', record['attempt']],
      ['Time', `${record['millis']} ms`],
      ['Tokens in', prompt ? `${prompt.toLocaleString()} (${read.toLocaleString()} from cache, ${written.toLocaleString()} written to cache)` : undefined],
      ['Cache hit rate', prompt ? `${Math.round((100 * read) / prompt)}%` : undefined],
      ['Tokens out', usage['output_tokens']?.toLocaleString()],
      ['Cost', money(record['costUsd'] ?? 0)],
    ]),
    section('Response', record['response']?.content ?? '(none)', true),
    section(`Last message sent (${messages.length} in total)`, messages.at(-1) ?? '(none)', true),
    section('Complete request', request),
  ];
}

function toolCall(record: Json): HTMLElement[] {
  return [
    facts([
      ['Tool', record['tool']],
      ['Result', record['status']],
      ['Permission', record['permission'] || 'not checked, the call was invalid'],
      ['Because of', record['why']],
      ['Time', `${record['millis']} ms`],
    ]),
    section('Input', record['input'], true),
    section('Result', record['result'] ?? '', true),
  ];
}

function show(stepId: number, record: Json): void {
  if (stepId !== current) return; // an older request that took longer
  const type = record['type'];
  const parts = type === 'model_call' ? modelCall(record) : type === 'tool_call' ? toolCall(record) : [section('Record', record, true)];
  detail.replaceChildren(el('h3', '', `Step ${stepId + 1}`), ...parts);
}

window.addEventListener('message', event => {
  const message = event.data as ToInspector;
  if (message.type === 'reset') {
    list.replaceChildren();
    detail.replaceChildren();
  } else if (message.type === 'steps') message.steps.forEach(addStep);
  else show(message.stepId, message.record as Json);
});
post({ type: 'loaded' });
