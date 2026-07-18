import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const css = readFileSync(new URL('./styles.css', import.meta.url), 'utf8');

test('Flow Designer gives Outline more height than Node Library on desktop', () => {
  assert.match(css, /\.flow-workspace-panel--library\s*\{[^}]*flex:\s*36 1 0;/s);
  assert.match(css, /\.flow-workspace-panel--outline\s*\{[^}]*flex:\s*64 1 0;/s);
});

test('Flow Designer restores content-driven panels at the narrow breakpoint', () => {
  assert.match(
    css,
    /@media \(max-width: 1100px\)[\s\S]*\.flow-workspace-panel--library,\s*\.flow-workspace-panel--outline[^}]*flex:\s*0 0 auto;/,
  );
});
