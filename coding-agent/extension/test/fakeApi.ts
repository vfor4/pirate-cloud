import { createServer } from 'node:http';
import type { AddressInfo } from 'node:net';

type Block = { type: 'text'; text: string } | { type: 'tool_use'; id: string; name: string; input: unknown };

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

function events(block: Block): unknown[] {
  const isText = block.type === 'text';
  return [
    {
      type: 'message_start',
      message: {
        id: 'msg_1', type: 'message', role: 'assistant', model: 'claude-sonnet-5-6', content: [], stop_reason: null, stop_sequence: null,
        usage: { input_tokens: 100, cache_creation_input_tokens: 500, cache_read_input_tokens: 4000, output_tokens: 1 },
      },
    },
    { type: 'content_block_start', index: 0, content_block: isText ? { type: 'text', text: '' } : { ...block, input: {} } },
    {
      type: 'content_block_delta', index: 0,
      delta: isText ? { type: 'text_delta', text: block.text } : { type: 'input_json_delta', partial_json: JSON.stringify(block.input) },
    },
    { type: 'content_block_stop', index: 0 },
    { type: 'message_delta', delta: { stop_reason: isText ? 'end_turn' : 'tool_use', stop_sequence: null }, usage: { output_tokens: 50 } },
    { type: 'message_stop' },
  ];
}

export async function startFakeApi(): Promise<{ url: string; close: () => void }> {
  const server = createServer((request, response) => {
    let body = '';
    request.setEncoding('utf8').on('data', data => (body += data)).on('end', () => {
      // The place in the script comes from the conversation, so a background task can play it too.
      const { messages } = JSON.parse(body) as { messages: { role: string }[] };
      const block = SCRIPT[messages.filter(message => message.role === 'assistant').length] ?? { type: 'text', text: 'Nothing more to do.' };
      response.writeHead(200, { 'content-type': 'text/event-stream' });
      for (const event of events(block)) response.write(`event: ${(event as { type: string }).type}\ndata: ${JSON.stringify(event)}\n\n`);
      response.end();
    });
  });
  await new Promise<void>(done => server.listen(0, '127.0.0.1', done));
  return { url: `http://127.0.0.1:${(server.address() as AddressInfo).port}`, close: () => server.close() };
}
