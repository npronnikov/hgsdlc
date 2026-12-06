export type DiffLineKind = 'add' | 'remove' | 'hunk' | 'meta' | 'context';

export interface DiffLine {
  kind: DiffLineKind;
  text: string;
}

/** Разметка unified diff для подсветки строк. */
export function classifyDiff(diff: string): DiffLine[] {
  if (!diff) return [];
  return diff.replace(/\n$/, '').split('\n').map((text) => {
    if (text.startsWith('@@')) return { kind: 'hunk', text };
    if (text.startsWith('+++') || text.startsWith('---') || text.startsWith('diff --git')
      || text.startsWith('index ') || text.startsWith('new file') || text.startsWith('deleted file')
      || text.startsWith('similarity') || text.startsWith('rename ') || text.startsWith('Binary files')) {
      return { kind: 'meta', text };
    }
    if (text.startsWith('+')) return { kind: 'add', text };
    if (text.startsWith('-')) return { kind: 'remove', text };
    return { kind: 'context', text };
  });
}
