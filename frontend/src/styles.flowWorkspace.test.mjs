import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const css = readFileSync(new URL('./styles.css', import.meta.url), 'utf8');

test('Flow Editor connects the editor and Problems as one tool window', () => {
  assert.match(
    css,
    /\.flow-editor-center-column\s*\{[^}]*display:\s*flex;[^}]*flex-direction:\s*column;/s,
  );
  assert.match(css, /\.flow-editor-center-card\s*\{[^}]*flex:\s*1 1 auto;/s);
  assert.match(css, /\.flow-problems\s*\{[^}]*border:\s*1px solid var\(--border\);/s);
});

test('Flow Editor uses continuous compact tool-window surfaces', () => {
  assert.match(css, /\.flow-editor-workspace\s*\{[^}]*gap:\s*8px;/s);
  assert.match(css, /\.flow-workspace-panel,[\s\S]*?box-shadow:\s*none;/);
  assert.match(css, /\.flow-debugger-panel-head\s*\{[^}]*min-height:\s*36px;/s);
});

test('Flow Editor stacks before the application sidebar can squeeze the workspace', () => {
  assert.match(css, /@media \(max-width: 1180px\)[\s\S]*\.flow-editor-center-column\s*\{[^}]*min-height:\s*620px;/);
});

test('Flow Editor keeps Problems inside the fullscreen workspace', () => {
  assert.match(
    css,
    /\.flow-canvas-card-shell:fullscreen \.flow-canvas-card\s*\{[^}]*height:\s*auto;[^}]*flex:\s*1 1 auto;/s,
  );
});
