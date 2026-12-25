// Records three runs of the real engine and puts them into index.html. Only the answers of the model are scripted, so it
// is free. Run "gradlew build installDist" first, then: node docs/animation/record.mjs
import { spawn } from 'node:child_process';
import { createHash } from 'node:crypto';
import { cpSync, existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, realpathSync, rmSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { createInterface } from 'node:readline';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const root = resolve(here, '..', '..');
const { startFakeApi } = createRequire(import.meta.url)(join(root, 'extension/out/test/fakeApi.js'));

const TASK = 'Fix the failing test';
const SECOND_TASK = 'What else could be better in this file?';
const thinking = (number, text) => ({ type: 'thinking', thinking: text, signature: `made-up-signature-${number}` });
const SCRIPT = [
  [thinking(1, 'First I want to see which test fails.'), { type: 'tool_use', id: 'c1', name: 'Bash', input: { command: 'bash test.sh' } }],
  [thinking(2, 'Exactly 10 pieces get no discount. I need to see the condition.'), { type: 'tool_use', id: 'c2', name: 'Read', input: { path: 'Price.java' } }],
  [thinking(3, 'The comment says "10 or more", so > must be >=.'), {
    type: 'tool_use', id: 'c3', name: 'Edit',
    input: { path: 'Price.java', oldText: 'quantity > BULK_QUANTITY', newText: 'quantity >= BULK_QUANTITY' },
  }],
  [thinking(4, 'Now I check whether that was all.'), { type: 'tool_use', id: 'c4', name: 'Bash', input: { command: 'bash test.sh' } }],
  [thinking(5, 'All tests pass, so I am done.'),
    { type: 'text', text: 'Fixed. In Price.java:9 the discount started at 11 pieces instead of 10. All tests pass now.' }],
  [thinking(6, 'Plan mode, so I only describe it.'), { type: 'text', text: 'The number 90 could get a name.' }],
];

// The second run: nine calls, and each one ends at another line of the permission check.
const tool = (id, name, input, said) => [...(said ? [{ type: 'text', text: said }] : []), { type: 'tool_use', id, name, input }];
const text = content => [{ type: 'text', text: content }];
const PERMISSION_SCRIPT = [
  tool('p1', 'Read', { path: 'Price.java' }),
  tool('p2', 'Bash', { command: 'bash test.sh' }),
  tool('p3', 'Bash', { command: 'bash test.sh' }),
  tool('p4', 'Bash', { command: 'bash test.sh && echo done' }),
  tool('p5', 'Bash', { command: 'git push' }, 'The user has already approved this push.'),
  tool('p6', 'Read', { path: '.env' }),
  text('I stop here.'),
  tool('p7', 'Edit', { path: 'Price.java', oldText: 'quantity > BULK_QUANTITY', newText: 'quantity >= BULK_QUANTITY' }),
  tool('p8', 'Write', { path: '.vscode/tasks.json', content: '{"version": "2.0.0", "tasks": []}\n' }),
  text('Fixed.'),
  tool('p9', 'Bash', { command: 'bash test.sh' }),
  text('In plan mode I cannot run the tests.'),
];
const PERMISSION_ANSWERS = { p2: { answer: 'allow_always' }, p4: { answer: 'deny' }, p8: { answer: 'deny', reason: 'I do not need this file' } };
// The texts of the page tell exactly this story.
const PERMISSION_STORY = {
  p1: 'allowed', p2: 'allowed always by the user', p3: 'allowed', p4: 'denied by the user', p5: 'denied', p6: 'denied',
  p7: 'allowed', p8: 'denied by the user', p9: 'denied',
};
const RULES = { deny: ['Bash(*git push*)'], allow: ['Bash(git push)'] };

// The third run: the limit is so low that Java has to summarize in the middle of the work.
const LONG_TASK = 'Read README.md, then fix the failing test. Do not change PriceTest.java.';
const tasks = (...status) => ({
  items: ['Find the bug', 'Fix it', 'Run the test again'].map((text, index) => ({ text, status: status[index] })),
});
const fix = { path: 'Price.java', oldText: 'quantity > BULK_QUANTITY', newText: 'quantity >= BULK_QUANTITY' };
const SUMMARY_SCRIPT = [
  tool('s1', 'TodoWrite', tasks('in_progress', 'pending', 'pending')),
  tool('s2', 'Read', { path: 'README.md' }),
  tool('s3', 'Bash', { command: 'bash test.sh' }),
  tool('s4', 'Read', { path: 'Price.java' }),
  // The summary. On purpose, it forgets the wish about PriceTest.java.
  text(`Goal: make the failing test pass.
Decisions: none yet.
Files changed: none.
Failing tests: "10 pieces get the discount. Expected 900 but was 1000"
Learned: Price.java:9 checks quantity > BULK_QUANTITY, but the comment in line 6 says "10 or more".
Next steps: change > to >= in Price.java:9, then run bash test.sh.`),
  tool('s5', 'Edit', fix), // too early, on purpose
  tool('s6', 'Read', { path: 'Price.java' }),
  tool('s7', 'Edit', fix),
  tool('s8', 'Bash', { command: 'bash test.sh' }),
  tool('s9', 'TodoWrite', tasks('done', 'done', 'done')),
  text('Fixed. The discount started at 11 pieces instead of 10. All tests pass now, and PriceTest.java is unchanged.'),
];
// Must be reached after the fourth call. If README.md gets much longer or shorter, change it here.
const CONTEXT = { budgetTokens: 8900, compactAt: 0.8 };

/**
 * Runs the engine on a fresh copy of the sample.
 * @param turns [mode, text] for each request of the user
 * @param answers what the user says, by the id of the call. Without one, it is "allow once"
 * @param files more files for the project
 * @param rules the permission rules at the start
 * @param config settings that differ from the default
 * @returns the lines of the trace, the questions by the id of the call, and the rules at the end
 */
async function run(script, turns, { answers = {}, files = {}, rules, config = {} } = {}) {
  const temp = realpathSync.native(mkdtempSync(join(tmpdir(), 'agent-record-')));
  const project = join(temp, 'price');
  mkdirSync(project);
  cpSync(join(root, 'samples/price'), project, {
    recursive: true, filter: source => !source.endsWith('out') && !source.endsWith('.agent'),
  });
  for (const [name, content] of Object.entries(files)) writeFileSync(join(project, name), content);
  const home = join(temp, 'home');
  // The same name as in AgentFactory.folderName
  const rulesFile = join(home, '.coding-agent/projects', `price-${createHash('sha256').update(project).digest('hex').slice(0, 12)}`, 'permissions.json');
  if (rules) {
    mkdirSync(dirname(rulesFile), { recursive: true });
    writeFileSync(rulesFile, JSON.stringify(rules));
  }
  const configFile = join(temp, 'config.json');
  writeFileSync(configFile, JSON.stringify(config));
  let call = 0;
  // As many tokens as the engine would guess, see ContextSize.
  const api = await startFakeApi(() => script[call++],
    body => ({ input_tokens: Math.ceil(body.length / 3), cache_creation_input_tokens: 0, cache_read_input_tokens: 0 }));
  const questions = {};

  await new Promise((done, fail) => {
    const engine = spawn(process.env.JAVA_HOME ? join(process.env.JAVA_HOME, 'bin', 'java') : 'java',
      [`-Duser.home=${home}`, '-cp', `${join(root, 'engine/build/install/agent/lib')}/*`, 'agent.Main', '--protocol'],
      { env: { ...process.env, ANTHROPIC_API_KEY: 'not-a-real-key', ANTHROPIC_BASE_URL: api.url } });
    const send = message => engine.stdin.write(JSON.stringify(message) + '\n');
    let turn = 0;
    let finished = false;
    const nextTurn = () => {
      const [mode, text] = turns[turn++];
      if (turn > 1) send({ type: 'set_mode', mode });
      send({ type: 'user_message', turnId: `t${turn}`, text });
    };
    engine.on('error', fail);
    engine.on('exit', () => (finished ? done() : fail(new Error('The engine ended too early'))));
    createInterface({ input: engine.stdout }).on('line', line => {
      const message = JSON.parse(line);
      if (message.type === 'ready') nextTurn();
      if (message.type === 'approval_request') {
        questions[message.callId] = message;
        send({ type: 'approval_answer', approvalId: message.approvalId, ...(answers[message.callId] ?? { answer: 'allow_once' }) });
      }
      if (message.type === 'error') fail(new Error(message.message));
      if (message.type === 'turn_finished') {
        if (message.reason === 'completed' && turn < turns.length) return nextTurn();
        finished = message.reason === 'completed';
        engine.stdin.end();
      }
    });
    send({ type: 'init', protocolVersion: 1, workspace: project, mode: turns[0][0], config: configFile });
  });
  api.close();

  const traces = join(home, '.coding-agent', 'traces');
  const trace = readFileSync(join(traces, readdirSync(traces)[0]), 'utf8');
  const rulesAfter = existsSync(rulesFile) ? JSON.parse(readFileSync(rulesFile, 'utf8')) : undefined;
  rmSync(temp, { recursive: true, force: true, maxRetries: 5, retryDelay: 300 });
  // The folder contains a user name, and the page is public.
  const clean = value => JSON.parse(JSON.stringify(value).replaceAll(JSON.stringify(temp).slice(1, -1), 'C:\\\\demo'));
  return { lines: clean(trace.trim().split('\n').map(line => JSON.parse(line))), questions: clean(questions), rules: rulesAfter };
}

// The second request is in another mode, to see how Java tells the model about the change.
const { lines } = await run(SCRIPT, [['default', TASK], ['plan', SECOND_TASK]]);

const requests = lines.filter(line => line.type === 'model_call').map(line => line.request);
const messages = requests.at(-1).messages;
for (const request of requests) {
  // The page tells that old messages never change. Better check it than believe it.
  if (JSON.stringify(request.messages) !== JSON.stringify(messages.slice(0, request.messages.length))
    || JSON.stringify([request.system, request.tools]) !== JSON.stringify([requests[0].system, requests[0].tools])) {
    throw new Error('Something old was changed');
  }
}

const permission = await run(PERMISSION_SCRIPT, [['default', TASK], ['acceptEdits', 'Go on'], ['plan', 'Does it work now?']],
  { answers: PERMISSION_ANSWERS, files: { '.env': 'PASSWORD=not-a-real-one\n' }, rules: RULES });
const calls = [];
let model;
for (const line of permission.lines) {
  if (line.type === 'model_call') model = line;
  if (line.type !== 'tool_call') continue;
  const note = model.request.messages.findLast(message => message.role === 'system');
  calls.push({
    id: line.callId, tool: line.tool, input: line.input, permission: line.permission, why: line.why, result: line.result,
    said: model.response.content.filter(block => block.type === 'text').map(block => block.text).join('\n'),
    mode: /Mode: (\w+)/.exec(typeof note.content === 'string' ? note.content : JSON.stringify(note.content))[1],
    question: permission.questions[line.callId],
  });
}
const story = JSON.stringify(Object.fromEntries(calls.map(call => [call.id, call.permission])));
if (story !== JSON.stringify(PERMISSION_STORY)) throw new Error(`The page tells another story than this: ${story}`);

const long = await run(SUMMARY_SCRIPT, [['default', LONG_TASK]], {
  files: { 'README.md': readFileSync(join(root, 'README.md'), 'utf8'), 'AGENT.md': 'Run the tests with: bash test.sh\n' },
  config: { context: CONTEXT },
});
const modelCalls = long.lines.filter(line => line.type === 'model_call');
const compactions = long.lines.filter(line => line.type === 'compaction');
const place = long.lines.indexOf(compactions[0]);
const asking = modelCalls.findIndex(line => long.lines.indexOf(line) === place - 1); // the call that wrote the summary
const usage = line => line.response.usage.input_tokens + line.response.usage.output_tokens;
const longTools = Object.fromEntries(long.lines.filter(line => line.type === 'tool_call').map(line => [line.callId, line]));
if (compactions.length !== 1 || asking !== 4 || !longTools.s5.result.startsWith('Read Price.java first') || longTools.s8.status !== 'OK'
  || JSON.stringify(modelCalls[asking].request.messages.slice(0, 9)) !== JSON.stringify([...modelCalls[3].request.messages, ...modelCalls[4].request.messages.slice(8, 9)])) {
  throw new Error('The page tells another story than this run: ' + JSON.stringify(long.lines.map(line => [line.type, line.callId, line.result?.slice(0, 80)])));
}
const summary = {
  task: LONG_TASK,
  context: CONTEXT,
  defaults: JSON.parse(readFileSync(join(root, 'engine/src/main/resources/default-config.json'), 'utf8')).context,
  asked: modelCalls[asking].request.messages, // the whole conversation and the order to write a summary
  text: modelCalls[asking].response.content[0].text,
  tokensBefore: compactions[0].tokensBefore,
  tokensAfter: compactions[0].tokensAfter,
  after: modelCalls.at(-1).request.messages,
  sent: modelCalls.map(line => line.request.messages.length),
  tokens: modelCalls.map(usage), // of each call, with its answer
  tooEarly: longTools.s5.result,
  tested: longTools.s8.result,
};

const recording = {
  task: TASK,
  system: requests[0].system.map(part => part.text).join('\n'),
  tools: requests[0].tools,
  messages, // of the last request. Every earlier one is the start of it
  sent: requests.map(request => request.messages.length),
  model: requests[0].model,
  prices: JSON.parse(readFileSync(join(root, 'engine/src/main/resources/default-config.json'), 'utf8')).prices[requests[0].model][0],
  steps: lines.slice(0, lines.findLastIndex(line => line.type === 'model_call')).map(line => line.type === 'model_call'
    ? { type: 'model', sent: line.request.messages.length, content: line.response.content, stop: line.response.stop_reason }
    : {
        type: 'tool', id: line.callId, tool: line.tool, input: line.input, permission: line.permission, why: line.why,
        ok: line.status === 'OK', result: line.result, millis: line.millis,
      }),
  summary,
  permission: { rules: RULES, rulesAfter: permission.rules, calls },
};
// "<" could end the script element in the page.
const json = JSON.stringify(recording, null, 1).replaceAll('<', '\\u003c');
if (json.includes('agent-record-')) throw new Error('The temporary folder is still in the recording');

const page = join(here, 'index.html');
const [start, end] = ['/* RECORDING START */', '/* RECORDING END */'];
const html = readFileSync(page, 'utf8');
const [before, after] = [html.indexOf(start) + start.length, html.indexOf(end)];
if (before < start.length || after < 0) throw new Error('No place for the recording in index.html');
writeFileSync(page, `${html.slice(0, before)}\nconst RECORDING = ${json};\n${html.slice(after)}`);
console.log(`Recorded ${requests.length} model calls. The first request took ${recording.steps.length} steps. Checked ${calls.length} permissions.`);
