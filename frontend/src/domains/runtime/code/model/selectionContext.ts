import type { CodeDiffContext, CodeRevisionContext, CodeSelectionContext, DiffResult } from './types';
export function revisionContext(diff?: DiffResult | null): CodeRevisionContext | undefined {
  if (!diff?.repository_alias || !diff.file_path || !diff.base_sha || !diff.head_sha) return undefined;
  return { repositoryAlias: diff.repository_alias, filePath: diff.file_path, baseSha: diff.base_sha, headSha: diff.head_sha };
}
export function matchesRevision(selection: CodeSelectionContext, current?: CodeRevisionContext | null): boolean {
  return !!current && selection.repositoryAlias === current.repositoryAlias && selection.filePath === current.filePath
    && selection.baseSha === current.baseSha && selection.headSha === current.headSha;
}
/** Strict Monaco coordinates; never clamp a stale range onto another line. */
export function textInRange(text: string, range: CodeSelectionContext['range']): string | null {
  const { startLineNumber: start, endLineNumber: end, startColumn, endColumn } = range;
  const lines = text.split(/\r\n|\r|\n/);
  if (![start, end, startColumn, endColumn].every((value) => Number.isInteger(value) && value > 0)
      || end < start || end > lines.length || startColumn > lines[start - 1]!.length + 1
      || endColumn > lines[end - 1]!.length + 1 || (start === end && endColumn <= startColumn)) return null;
  const selected = lines.slice(start - 1, end);
  selected[selected.length - 1] = selected[selected.length - 1]!.slice(0, endColumn - 1);
  selected[0] = selected[0]!.slice(startColumn - 1);
  // Monaco models normalize EOL. Preserve the model's EOL for multiline selection comparison.
  return selected.join(text.includes('\r\n') ? '\r\n' : '\n');
}
export function matchesSelection(selection: CodeSelectionContext, current?: CodeDiffContext | null): boolean {
  if (!matchesRevision(selection, current) || !current?.visibleSides.includes(selection.diffSide)) return false;
  return textInRange(selection.diffSide === 'BASE' ? current.originalContent : current.modifiedContent, selection.range) === selection.selectedText;
}
