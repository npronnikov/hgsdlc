// Local JSON-RPC peer used by the standalone e2e profile. No SDK, external
// provider or personal CLI state. Only the test marker survives a process exit.
const { randomUUID } = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');
const readline = require('node:readline');

const agent = process.argv[2];
const cwd = process.cwd();
const models = {
  availableModels: [{ modelId: 'e2e-default', name: 'E2E Default' }],
  currentModelId: 'e2e-default',
};
const marker = /test-memory-[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}/i;
let state;

function transcript(id) {
  if (!/^[a-f0-9-]{36}$/.test(id)) throw new Error('Invalid test session');
  const project = cwd.replace(/[^a-zA-Z0-9]/g, '-');
  if (agent === 'claude') return path.join(cwd, '.claude-profile', 'projects', project, id + '.jsonl');
  if (agent === 'codex') {
    return path.join(cwd, '.codex-home', 'sessions', '2026', '12', '30',
      'rollout-2026-12-30T12-00-00-' + id + '.jsonl');
  }
  if (agent === 'qwen' || agent === 'gigacode') {
    return path.join(cwd, '.' + agent, 'runtime', 'projects', project, 'chats', id + '.jsonl');
  }
  throw new Error('Invalid test agent');
}

function send(message) {
  process.stdout.write(JSON.stringify({ jsonrpc: '2.0', ...message }) + '\n');
}

function update(update) {
  send({ method: 'session/update', params: { sessionId: state.sessionId, update } });
}

function chunk(text) {
  update({ sessionUpdate: 'agent_message_chunk', content: { type: 'text', text } });
}

function handle(method, params) {
  if (method === 'initialize') {
    return { protocolVersion: 1, agentInfo: { name: 'e2e-assistant', version: '1.0.0' },
      agentCapabilities: { loadSession: true } };
  }
  if (method === 'session/new') {
    state = { sessionId: randomUUID(), cwd };
    return { sessionId: state.sessionId, models };
  }
  if (method === 'session/load') {
    state = JSON.parse(fs.readFileSync(transcript(params.sessionId), 'utf8'));
    if (state.sessionId !== params.sessionId) throw new Error('Session mismatch');
    chunk('Unexpected replay from session/load');
    return { models };
  }
  if (!state || params.sessionId !== state.sessionId) throw new Error('Unknown session');
  if (method === 'session/set_model') return {};
  if (method !== 'session/prompt') throw new Error('Unsupported request');
  const prompt = params.prompt.map(block => block.text).join('');
  const recall = prompt.includes('test-memory-recall');
  if (recall && marker.test(prompt)) throw new Error('History was injected into the new question');
  if (!recall) state.memory = prompt.match(marker)?.[0] ?? state.memory;
  const file = transcript(state.sessionId);
  fs.mkdirSync(path.dirname(file), { recursive: true });
  fs.writeFileSync(file, JSON.stringify(state) + '\n');
  update({ sessionUpdate: 'tool_call', toolCallId: 'test-read', kind: 'read', status: 'pending' });
  update({ sessionUpdate: 'tool_call_update', toolCallId: 'test-read', status: 'completed' });
  chunk(recall ? state.memory ?? 'No saved marker' : '[e2e stub acp runtime] ask turn completed without invoking a coding agent');
  return { stopReason: 'end_turn', usage: { inputTokens: 321, outputTokens: 54 } };
}

readline.createInterface({ input: process.stdin }).on('line', line => {
  const { id, method, params } = JSON.parse(line);
  if (id === undefined) return;
  try {
    send({ id, result: handle(method, params) });
  } catch {
    send({ id, error: { code: -32603, message: 'E2E assistant request failed' } });
  }
});
