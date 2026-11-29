'use strict';

const assert = require('node:assert/strict');
const { PassThrough } = require('node:stream');
const { test } = require('node:test');
const { selectAgent } = require('../npm/hgsdlc-cli/lib/agents');

function terminal(tty = true) {
  const input = new PassThrough();
  const output = new PassThrough();
  input.isTTY = output.isTTY = tty;
  input.setRawMode = (raw) => { input.isRaw = raw; };
  let text = '';
  output.on('data', c => { text += c; });
  return { input, output, text: () => text };
}

for (const [answer, id] of [['1', 'gigacode'], ['2', 'qwen'], ['3', 'claude'], ['4', 'codex'], ['5', 'opencode'], [' CODEX ', 'codex']]) {
  test(`menu selects ${id} for ${answer}`, async () => {
    const io = terminal();
    const pending = selectAgent(io);
    io.input.write(answer + '\n');
    assert.equal(await pending, id);
    assert.equal(io.input.listenerCount('keypress'), 0);
  });
}
test('invalid choice is retried without selecting an agent', async () => {
  const io = terminal();
  const pending = selectAgent(io);
  io.input.write('invalid\n');
  assert.match(io.text(), /1.*5/);
  io.input.write('4\n');
  assert.equal(await pending, 'codex');
});
for (const cancel of ['\n', '\x03', '\x04', null]) {
  test(`cancel ${JSON.stringify(cancel)} closes the menu`, async () => {
    const io = terminal();
    const pending = selectAgent(io);
    if (cancel === null) io.input.end();
    else io.input.write(cancel);
    assert.equal(await pending, null);
    assert.equal(io.input.listenerCount('keypress'), 0);
  });
}
test('non-TTY requires explicit agent without reading stdin', async () => {
  const io = terminal(false);
  io.input.on = () => assert.fail('must not read stdin');
  await assert.rejects(selectAgent(io), /--agent/);
});
