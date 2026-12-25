import type { ApprovalRequest, FromEngine, TodoItem, UsageUpdate } from '../src/protocol';
import type { FromChat, ToChat } from '../src/uiMessages';
import { byId, el, money, visible, vscode } from './dom.js';

const log = byId('log');
const input = byId<HTMLTextAreaElement>('input');
const mode = byId<HTMLSelectElement>('mode');
const status = byId('status');
const todos = byId('todos');

const tools = new Map<string, HTMLElement>();
const approvals = new Map<string, HTMLElement>();
let text: HTMLElement | undefined; // the paragraph that is being written
let thinking: HTMLElement | undefined;
let unfinished: HTMLElement[] = []; // shown since the last complete answer. Void if the call has to be repeated

const post = (message: FromChat) => vscode.postMessage(message);

function add<T extends HTMLElement>(element: T): T {
  const atEnd = log.scrollHeight - log.scrollTop - log.clientHeight < 60;
  log.append(element);
  if (atEnd) log.scrollTop = log.scrollHeight; // do not pull the user away from something further up
  return element;
}

function append(element: HTMLElement, more: string): void {
  const atEnd = log.scrollHeight - log.scrollTop - log.clientHeight < 60;
  element.append(more);
  if (atEnd) log.scrollTop = log.scrollHeight;
}

function endParagraph(): void {
  text = undefined;
  thinking = undefined;
}

function draw(message: ToChat): void {
  switch (message.type) {
    case 'reset':
      log.replaceChildren();
      tools.clear();
      approvals.clear();
      todos.hidden = true;
      status.textContent = '';
      endParagraph();
      return;
    case 'state':
      byId('stop').hidden = !message.running;
      byId<HTMLButtonElement>('send').disabled = message.running;
      mode.value = message.mode;
      return;
    case 'user':
      endParagraph();
      add(el('div', 'user', message.text));
      if (message.note) add(el('div', 'note', `with ${message.note}`));
      log.scrollTop = log.scrollHeight;
      return;
    case 'notice':
      endParagraph();
      add(el('div', message.level === 'info' ? 'notice' : `notice ${message.level}`, message.text));
      return;
    case 'text_delta':
      thinking = undefined;
      if (!text) unfinished.push((text = add(el('div', 'text'))));
      append(text, message.text);
      return;
    case 'thinking_delta': {
      text = undefined;
      if (!thinking) {
        thinking = el('pre', 'muted');
        const details = add(el('details', '', '', el('summary', 'muted', 'Thinking'), thinking));
        unfinished.push(details);
      }
      append(thinking, message.text);
      return;
    }
    case 'stream_reset':
      for (const element of unfinished) element.classList.add('void');
      unfinished = [];
      endParagraph();
      add(el('div', 'notice', message.reason));
      return;
    case 'usage_update':
      unfinished = [];
      endParagraph();
      showUsage(message);
      return;
    case 'tool_started':
      endParagraph();
      tools.set(message.callId, add(el('details', '', '',
        el('summary', '', `${message.tool}: ${message.title}`, el('span', 'badge', 'running')),
      )));
      return;
    case 'tool_finished':
      return finishTool(message);
    case 'approval_request':
      endParagraph();
      approvals.set(message.approvalId, add(approvalCard(message)));
      log.scrollTop = log.scrollHeight;
      return;
    case 'approval_closed': {
      const card = approvals.get(message.approvalId);
      card?.replaceWith(el('div', 'note', `${card.dataset['title']}: ${message.outcome}`));
      return;
    }
    case 'todo_update':
      return showTodos(message.items);
    case 'context_reduced':
      add(el('div', 'notice', `The conversation was summarized to save space (${message.reason}): `
        + `${message.tokensBefore.toLocaleString()} to about ${message.tokensAfter.toLocaleString()} tokens.`));
      return;
    case 'turn_finished':
      endParagraph();
      unfinished = [];
      if (message.reason !== 'completed') add(el('div', 'notice error', message.text));
      return;
  }
}

function finishTool(message: Extract<FromEngine, { type: 'tool_finished' }>): void {
  // A call that never started, for example because it was denied, has no card yet.
  const card = tools.get(message.callId) ?? add(el('details', '', '', el('summary', '', message.tool, el('span', 'badge'))));
  const badge = card.querySelector('.badge')!;
  badge.textContent = message.status === 'ok' ? `${message.durationMs} ms` : message.status;
  badge.classList.toggle('bad', message.status !== 'ok');
  card.append(el('pre', '', message.text));
}

function approvalCard(request: ApprovalRequest): HTMLElement {
  const card = el('div', 'approval', '', el('strong', '', `${request.tool} needs your approval`), el('div', 'note', visible(request.rule)));
  card.dataset['title'] = `${request.tool} ${request.title}`;
  const { preview, approvalId } = request;
  if (preview.kind === 'edit') {
    const open = el('button', 'secondary', 'Show the change');
    open.onclick = () => post({ type: 'show_diff', approvalId });
    card.append(el('div', '', `${preview.before === null ? 'New file' : 'Change'} ${visible(preview.path)}`), el('div', 'row', '', open));
  } else {
    card.append(el('pre', '', visible(preview.kind === 'command' ? preview.command : preview.text)));
    if (preview.kind === 'command') card.append(el('div', 'note', `in ${preview.cwd}`));
  }

  const reason = el('input');
  reason.placeholder = 'Reason for no (optional)';
  const button = (label: string, className: string, answer: 'allow_once' | 'allow_always' | 'deny') => {
    const element = el('button', className, label);
    element.onclick = () => post({ type: 'answer', approvalId, answer, reason: answer === 'deny' ? reason.value.trim() : undefined });
    return element;
  };
  const buttons = el('div', 'row', '', button('Allow once', '', 'allow_once'));
  if (request.alwaysRule) {
    const always = button('Always in this project', 'secondary', 'allow_always');
    always.title = `Stores the rule: allow ${visible(request.alwaysRule)}`;
    buttons.append(always);
  }
  card.append(buttons, el('div', 'row', '', reason, button('Deny', 'secondary', 'deny')));
  reason.onkeydown = event => {
    if (event.key === 'Enter') post({ type: 'answer', approvalId, answer: 'deny', reason: reason.value.trim() });
  };
  return card;
}

function showUsage(usage: UsageUpdate): void {
  const prompt = usage.input + usage.cacheRead + usage.cacheWrite;
  const cached = prompt ? Math.round((100 * usage.cacheRead) / prompt) : 0;
  const size = usage.contextBudget
    ? `context ${Math.round((100 * (usage.contextTokens ?? 0)) / usage.contextBudget)}% · `
    : '';
  status.textContent = `${size}${cached}% from cache · this turn ${money(usage.turnCostUsd)} · session ${money(usage.sessionCostUsd)}`;
}

function showTodos(items: TodoItem[]): void {
  todos.hidden = items.length === 0;
  const mark = { pending: '○', in_progress: '▶', done: '✓' };
  todos.replaceChildren(...items.map(item => el('div', item.status, `${mark[item.status]} ${item.text}`)));
}

function send(): void {
  if (!input.value.trim() || byId<HTMLButtonElement>('send').disabled) return;
  post({ type: 'send', text: input.value });
  input.value = '';
}

byId('send').onclick = send;
byId('stop').onclick = () => post({ type: 'stop' });
mode.onchange = () => post({ type: 'set_mode', mode: mode.value as 'default' | 'acceptEdits' | 'plan' });
input.onkeydown = event => {
  if (event.key === 'Enter' && !event.shiftKey && !event.isComposing) {
    event.preventDefault();
    send();
  }
};
window.addEventListener('message', event => draw(event.data as ToChat));
post({ type: 'loaded' });
