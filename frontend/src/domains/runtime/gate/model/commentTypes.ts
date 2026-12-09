import type { ArtifactContext, FileSelectionContext } from '@domains/runtime/code';
import type { ReviewRole, ReviewVersion } from './reviewTypes';
export interface GateReviewReply {
  id: string; gate_id: string; root_comment_id: string; author_user_id: string;
  author_username: string; author_display_name?: string | null; author_role: string; body: string; created_at: string; client_request_id: string;
}
export interface GateReviewComment {
  replies?: GateReviewReply[];
  id: string;
  gate_id: string;
  review_cycle_id: string | null;
  author_user_id: string;
  author_username: string;
  author_display_name?: string | null;
  author_role: string;
  created_at: string;
  context_type?: 'CODE' | 'GENERAL' | 'RUN_ARTIFACT';
  artifact_context?: ArtifactContext | null;
  repository_alias: string | null;
  file_path: string | null;
  diff_side: 'BASE' | 'HEAD' | null;
  base_sha: string | null;
  head_sha: string | null;
  range: { start_line: number; start_column: number; end_line: number; end_column: number } | null;
  selected_text: string | null;
  body: string;
  client_request_id: string;
}
type SelectionRange = NonNullable<GateReviewComment['range']>;

export type GateReviewCommentSelection = {
  range: SelectionRange;
  selected_text: string;
} & (
  { artifact_context: Pick<ArtifactContext, 'workspace_path' | 'content_sha256'>;
    repository_alias?: never; file_path?: never; diff_side?: never; base_sha?: never; head_sha?: never }
  | { artifact_context?: never; repository_alias: string; file_path: string; diff_side: 'BASE' | 'HEAD';
      base_sha: string; head_sha: string }
);

export type CreateGateReviewCommentRequest = {
  expected_slot_version?: ReviewVersion;
  reviewer_role?: ReviewRole;
  body: string;
  client_request_id: string;
  context_signature?: string;
} & (GateReviewCommentSelection | {
  artifact_context?: never; repository_alias?: never; file_path?: never; diff_side?: never; base_sha?: never; head_sha?: never;
  range?: never; selected_text?: never;
});

export interface GateReviewCommentDraft { context: FileSelectionContext; body: string; contextSignature?: string }

export function commentSelectionRequest(context: FileSelectionContext): GateReviewCommentSelection {
  const range = { start_line: context.range.startLineNumber, start_column: context.range.startColumn,
    end_line: context.range.endLineNumber, end_column: context.range.endColumn };
  const origin = context.contextType === 'RUN_ARTIFACT'
    ? { artifact_context: { workspace_path: context.artifactContext.workspace_path,
      content_sha256: context.artifactContext.content_sha256 } }
    : { repository_alias: context.repositoryAlias, file_path: context.filePath, diff_side: context.diffSide,
      base_sha: context.baseSha, head_sha: context.headSha };
  return { ...origin, range, selected_text: context.selectedText };
}

export function commentSelection(comment: GateReviewComment): FileSelectionContext | null {
  if (comment.context_type === 'RUN_ARTIFACT' && comment.artifact_context && comment.range && comment.selected_text) return {
    contextType: 'RUN_ARTIFACT', artifactContext: comment.artifact_context, sourceKey: `gate:${comment.gate_id}`, diffSide: 'HEAD',
    range: { startLineNumber: comment.range.start_line, startColumn: comment.range.start_column, endLineNumber: comment.range.end_line, endColumn: comment.range.end_column }, selectedText: comment.selected_text };
  if (comment.context_type === 'GENERAL' || !comment.repository_alias || !comment.file_path || !comment.diff_side
    || !comment.base_sha || !comment.head_sha || !comment.range || !comment.selected_text) return null;
  return { repositoryAlias: comment.repository_alias, filePath: comment.file_path,
    diffSide: comment.diff_side, baseSha: comment.base_sha, headSha: comment.head_sha,
    range: { startLineNumber: comment.range.start_line, startColumn: comment.range.start_column,
      endLineNumber: comment.range.end_line, endColumn: comment.range.end_column },
    selectedText: comment.selected_text };
}
