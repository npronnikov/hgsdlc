import type { FileDiffContext, FileRevisionContext, FileSelectionContext, DiffResult } from './types';
export function revisionContext(diff?: DiffResult | null): FileRevisionContext | undefined {
  if (diff?.artifact_context) return { contextType: 'RUN_ARTIFACT', artifactContext: diff.artifact_context, sourceKey: diff.sourceKey };
  if (!diff?.repository_alias || !diff.file_path || !diff.base_sha || !diff.head_sha) return undefined;
  return { repositoryAlias: diff.repository_alias, filePath: diff.file_path, baseSha: diff.base_sha, headSha: diff.head_sha };
}
export function matchesRevision(selection: FileSelectionContext, current?: FileRevisionContext | null): boolean {
  if (!current || selection.sourceKey !== current.sourceKey) return false;
  if (selection.contextType === 'RUN_ARTIFACT' || current.contextType === 'RUN_ARTIFACT') {
    return selection.contextType === 'RUN_ARTIFACT' && current.contextType === 'RUN_ARTIFACT'
      && selection.artifactContext.workspace_path === current.artifactContext.workspace_path
      && selection.artifactContext.content_sha256 === current.artifactContext.content_sha256;
  }
  return selection.repositoryAlias === current.repositoryAlias && selection.filePath === current.filePath
    && selection.baseSha === current.baseSha && selection.headSha === current.headSha;
}
/** Strict Monaco coordinates; never clamp a stale range onto another line. */
export function textInRange(text: string, range: FileSelectionContext['range']): string | null {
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
export function matchesSelection(selection: FileSelectionContext, current?: FileDiffContext | null): boolean {
  if (!matchesRevision(selection, current) || !current?.visibleSides.includes(selection.diffSide)) return false;
  return textInRange(selection.diffSide === 'BASE' ? current.originalContent : current.modifiedContent, selection.range) === selection.selectedText;
}

export function sameFile(first: FileRevisionContext, second?: FileRevisionContext | null): boolean {
  if (!second || first.sourceKey !== second.sourceKey) return false;
  if (first.contextType === 'RUN_ARTIFACT' || second.contextType === 'RUN_ARTIFACT') return first.contextType === 'RUN_ARTIFACT'
    && second.contextType === 'RUN_ARTIFACT' && first.artifactContext.workspace_path === second.artifactContext.workspace_path;
  return first.repositoryAlias === second.repositoryAlias && first.filePath === second.filePath;
}
export function selectionPath(context: FileRevisionContext): string {
  return context.contextType === 'RUN_ARTIFACT' ? context.artifactContext.workspace_path : `${context.repositoryAlias}/${context.filePath}`;
}
export function selectionLabel(context: FileSelectionContext): string {
  return context.contextType === 'RUN_ARTIFACT'
    ? `${selectionPath(context)}${context.artifactContext.producer_attempt_no != null ? ` · #${context.artifactContext.producer_attempt_no}` : ''}`
    : `${selectionPath(context)} · ${context.diffSide}`;
}
