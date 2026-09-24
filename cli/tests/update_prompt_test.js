'use strict';

const assert = require('node:assert/strict');
const { PassThrough } = require('node:stream');
const { test } = require('node:test');
const { confirmUpdate } = require('../npm/hgsdlc-cli/lib/update-prompt');

function terminal(inputTTY = true, outputTTY = true) {
  const input = new PassThrough();
  const output = new PassThrough();
  input.isTTY = inputTTY;
  output.isTTY = outputTTY;
  input.setRawMode = (raw) => { input.isRaw = raw; };
  let text = '';
  output.on('data', (chunk) => { text += chunk; });
  return { input, output, text: () => text };
}

const versions = { localVersion: '1.0.0', remoteVersion: '2.0.0' };

for (const [answer, expected] of [
  ['да', true], [' Д ', true], ['YES', true], ['y', true],
  ['нет', false], [' Н ', false], ['NO', false], ['n', false], ['', false],
]) {
  test(`answer ${JSON.stringify(answer)} means ${expected}`, async () => {
    const io = terminal();
    const result = confirmUpdate(versions, io);
    io.input.write(`${answer}\n`);
    assert.equal(await result, expected);
    assert.match(io.text(), /1\.0\.0.*2\.0\.0/);
    assert.match(io.text(), /Да \/ Нет \[Нет\]/);
    assert.equal(io.input.listenerCount('keypress'), 0);
    assert.equal(io.input.listenerCount('end'), 0);
    assert.equal(io.input.isRaw, false);
    assert.ok(io.input.isPaused());
    // A second dialog on the same streams must not inherit the previous listeners.
    const second = confirmUpdate(versions, io);
    io.input.write('n\n');
    assert.equal(await second, false);
    io.input.destroy();
    io.output.destroy();
  });
}

test('invalid response repeats question until a recognized answer', async () => {
  const io = terminal();
  const result = confirmUpdate(versions, io);
  io.input.write('maybe\n');
  assert.match(io.text(), /Введите «Да» или «Нет»/);
  io.input.write('да\n');
  assert.equal(await result, true);
});

for (const cancellation of ['end', 'ctrl-c', 'ctrl-d']) {
  test(`${cancellation} cancels and removes terminal listeners`, async () => {
    const io = terminal();
    const result = confirmUpdate(versions, io);
    const rejected = assert.rejects(result, /Запуск отменён/);
    if (cancellation === 'end') io.input.end();
    else io.input.write(cancellation === 'ctrl-c' ? '\x03' : '\x04');
    await rejected;
    assert.equal(io.input.listenerCount('keypress'), 0);
    assert.equal(io.input.listenerCount('end'), 0);
    assert.equal(io.input.isRaw, false);
  });
}

for (const [inputTTY, outputTTY] of [[false, false], [true, false], [false, true]]) {
  test(`non-interactive stdin=${inputTTY} stdout=${outputTTY} never reads input`, async () => {
    const io = terminal(inputTTY, outputTTY);
    io.input.on = () => assert.fail('must not attach input listeners');
    io.input.resume = () => assert.fail('must not read stdin');
    assert.equal(await confirmUpdate(versions, io), false);
    assert.match(io.text(), /2\.0\.0.*локальная 1\.0\.0/);
    assert.match(io.text(), /hgsdlc run в интерактивном терминале/);
  });
}
