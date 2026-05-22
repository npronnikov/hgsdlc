import { describe, it, expect } from 'vitest';

import {
  baseName,
  changeStatusMeta,
  diffBaseLabel,
  formatChangeStat,
  sortTreeNodes,
} from './codeReview';
import type { CodeChange, CodeTreeNode } from './types';

describe('codeReview helpers', () => {
  it('changeStatusMeta maps known statuses and falls back', () => {
    expect(changeStatusMeta('modified')?.short).toBe('M');
    expect(changeStatusMeta('untracked')?.short).toBe('U');
    expect(changeStatusMeta(null)).toBeNull();
    expect(changeStatusMeta('weird')?.short).toBe('•');
  });

  it('formatChangeStat renders +/- and handles binary/zero', () => {
    expect(formatChangeStat({ added: 5, removed: 2 } as CodeChange)).toBe('+5 −2');
    expect(formatChangeStat({ added: 3, removed: 0 } as CodeChange)).toBe('+3');
    expect(formatChangeStat({ added: 0, removed: 0 } as CodeChange)).toBe('');
    expect(formatChangeStat({ is_binary: true } as CodeChange)).toBe('binary');
  });

  it('diffBaseLabel describes the baseline', () => {
    expect(diffBaseLabel('run_base')).toBe('Since run start');
    expect(diffBaseLabel('head')).toBe('Since last commit');
    expect(diffBaseLabel('other')).toBe('');
  });

  it('sortTreeNodes puts directories first then alphabetical', () => {
    const sorted = sortTreeNodes<CodeTreeNode>([
      { name: 'Zed.java', kind: 'file', path: 'Zed.java' },
      { name: 'src', kind: 'dir', path: 'src' },
      { name: 'app', kind: 'dir', path: 'app' },
      { name: 'README.md', kind: 'file', path: 'README.md' },
    ]).map((n) => n.name);
    expect(sorted).toEqual(['app', 'src', 'README.md', 'Zed.java']);
  });

  it('baseName extracts the final path segment', () => {
    expect(baseName('src/main/App.java')).toBe('App.java');
    expect(baseName('README.md')).toBe('README.md');
    expect(baseName('dir/')).toBe('dir');
  });
});
