import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const css = readFileSync(new URL('./styles.css', import.meta.url), 'utf8');

test('catalog scope cards do not render a left rail pseudo-element', () => {
  assert.equal(/\.resource-card\.scope-(team|organization|unknown)::before/.test(css), false);
});
