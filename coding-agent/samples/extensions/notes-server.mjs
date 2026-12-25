// A complete MCP server without any library, to show how little there is to it: one JSON message per line.
// It keeps notes in memory. A real one would talk to your issue tracker or your database.
import { createInterface } from 'node:readline';

const notes = [];

const tools = [
  {
    name: 'add_note',
    description: 'Saves a short note for the user.',
    inputSchema: { type: 'object', properties: { text: { type: 'string' } }, required: ['text'] },
  },
  {
    name: 'list_notes',
    description: 'Returns all saved notes.',
    inputSchema: { type: 'object', properties: {} },
  },
];

function text(value, isError = false) {
  return { content: [{ type: 'text', text: value }], isError };
}

function call(name, input) {
  if (name === 'add_note') {
    if (!input.text.trim()) return text('The note is empty.', true);
    notes.push(input.text);
    return text(`Saved note ${notes.length}.`);
  }
  return text(notes.map((note, i) => `${i + 1}. ${note}`).join('\n') || 'No notes yet.');
}

function answer(method, params) {
  switch (method) {
    case 'initialize':
      return {
        protocolVersion: params.protocolVersion,
        capabilities: { tools: {} },
        serverInfo: { name: 'notes', version: '1.0' },
      };
    case 'tools/list':
      return { tools };
    case 'tools/call':
      return call(params.name, params.arguments ?? {});
    case 'ping':
      return {};
    default:
      return undefined;
  }
}

for await (const line of createInterface({ input: process.stdin })) {
  const { id, method, params } = JSON.parse(line);
  if (id === undefined) continue; // a notification, nobody waits for an answer
  const result = answer(method, params);
  const body = result ? { result } : { error: { code: -32601, message: `Unknown method ${method}` } };
  console.log(JSON.stringify({ jsonrpc: '2.0', id, ...body }));
}
