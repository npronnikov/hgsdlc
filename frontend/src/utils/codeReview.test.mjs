import test from 'node:test';
import assert from 'node:assert/strict';
import {
  changeStatusMeta,
  formatChangeStat,
  diffBaseLabel,
  sortTreeNodes,
  baseName,
} from './codeReview.js';

test('changeStatusMeta maps known statuses and falls back', () => {
  assert.equal(changeStatusMeta('modified').short, 'M');
  assert.equal(changeStatusMeta('untracked').short, 'U');
  assert.equal(changeStatusMeta(null), null);
  assert.equal(changeStatusMeta('weird').short, '•');
});

test('formatChangeStat renders +/- and handles binary/zero', () => {
  assert.equal(formatChangeStat({ added: 5, removed: 2 }), '+5 −2');
  assert.equal(formatChangeStat({ added: 3, removed: 0 }), '+3');
  assert.equal(formatChangeStat({ added: 0, removed: 0 }), '');
  assert.equal(formatChangeStat({ is_binary: true }), 'binary');
});

test('diffBaseLabel describes the baseline', () => {
  assert.equal(diffBaseLabel('run_base'), 'Since run start');
  assert.equal(diffBaseLabel('head'), 'Since last commit');
  assert.equal(diffBaseLabel('other'), '');
});

test('sortTreeNodes puts directories first then alphabetical', () => {
  const sorted = sortTreeNodes([
    { name: 'Zed.java', kind: 'file' },
    { name: 'src', kind: 'dir' },
    { name: 'app', kind: 'dir' },
    { name: 'README.md', kind: 'file' },
  ]).map((n) => n.name);
  assert.deepEqual(sorted, ['app', 'src', 'README.md', 'Zed.java']);
});

test('baseName extracts the final path segment', () => {
  assert.equal(baseName('src/main/App.java'), 'App.java');
  assert.equal(baseName('README.md'), 'README.md');
  assert.equal(baseName('dir/'), 'dir');
});
