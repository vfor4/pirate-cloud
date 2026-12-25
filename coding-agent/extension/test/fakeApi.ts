import { createServer } from 'node:http';
import type { AddressInfo } from 'node:net';

export type Block = { type: 'text'; text: string } | { type: 'thinking'; thinking: string; signature: string } | { type: 'tool_use'; id: string; name: string; input: unknown };

/** The model of the VS Code test: fixes the bug in samples/price. */
const SCRIPT: Block[] = [
  { type: 'tool_use', id: 'c1', name: 'Bash', input: { command: 'bash test.sh' } },
  { type: 'tool_use', id: 'c2', name: 'Read', input: { path: 'Price.java' } },
  {
    type: 'tool_use', id: 'c3', name: 'Edit',
    input: { path: 'Price.java', oldText: 'quantity > BULK_QUANTITY', newText: 'quantity >= BULK_QUANTITY' },
  },
  { type: 'tool_use', id: 'c4', name: 'Bash', input: { command: 'bash test.sh' } },
  { type: 'text', text: 'Fixed <b>it</b>.' },
];

type Usage = { input_tokens: number; cache_creation_input_tokens: number; cache_read_input_tokens: number };
const USAGE: Usage = { input_tokens: 100, cache_creation_input_tokens: 500, cache_read_input_tokens: 4000 };

function events(blocks: Block[], usage: Usage): unknown[] {
  return [
    {
      type: 'message_start',
      message: {
        id: 'msg_1', type: 'message', role: 'assistant', model: 'claude-sonnet-5-6', content: [], stop_reason: null, stop_sequence: null,
        usage: { ...usage, output_tokens: 1 },
      },
    },
    ...blocks.flatMap((block, index) => [
      { type: 'content_block_start', index, content_block: empty(block) },
      ...deltas(block).map(delta => ({ type: 'content_block_delta', index, delta })),
      { type: 'content_block_stop', index },
    ]),
    { type: 'message_delta', delta: { stop_reason: blocks.at(-1)!.type === 'tool_use' ? 'tool_use' : 'end_turn', stop_sequence: null }, usage: { output_tokens: 50 } },
    { type: 'message_stop' },
  ];
}

function empty(block: Block): unknown {
  switch (block.type) {
    case 'text': return { type: 'text', text: '' };
    case 'thinking': return { type: 'thinking', thinking: '', signature: '' };
    case 'tool_use': return { ...block, input: {} };
  }
}

function deltas(block: Block): unknown[] {
  switch (block.type) {
    case 'text': return [{ type: 'text_delta', text: block.text }];
    case 'thinking': return [{ type: 'thinking_delta', thinking: block.thinking }, { type: 'signature_delta', signature: block.signature }];
    case 'tool_use': return [{ type: 'input_json_delta', partial_json: JSON.stringify(block.input) }];
  }
}

/**
 * @param script one answer per model call, or a function that gives the next one
 * @param usage what a request with this body costs
 */
export async function startFakeApi(
  script: Block[][] | (() => Block[]) = SCRIPT.map(block => [block]), usage: (body: string) => Usage = () => USAGE,
): Promise<{ url: string; close: () => void }> {
  const server = createServer((request, response) => {
    let body = '';
    request.setEncoding('utf8').on('data', data => (body += data)).on('end', () => {
      // The place in the script comes from the conversation, so a background task can play it too.
      const { messages } = JSON.parse(body) as { messages: { role: string }[] };
      const blocks = (typeof script === 'function' ? script() : script[messages.filter(message => message.role === 'assistant').length])
        ?? [{ type: 'text', text: 'Nothing more to do.' }];
      response.writeHead(200, { 'content-type': 'text/event-stream' });
      for (const event of events(blocks, usage(body))) response.write(`event: ${(event as { type: string }).type}\ndata: ${JSON.stringify(event)}\n\n`);
      response.end();
    });
  });
  await new Promise<void>(done => server.listen(0, '127.0.0.1', done));
  return { url: `http://127.0.0.1:${(server.address() as AddressInfo).port}`, close: () => server.close() };
}
