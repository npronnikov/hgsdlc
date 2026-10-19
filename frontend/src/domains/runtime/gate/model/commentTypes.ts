import type { CodeSelectionContext } from '@domains/runtime/code';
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
  context_type?: 'CODE' | 'GENERAL';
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
export type CreateGateReviewCommentRequest = {
  expected_slot_version?: ReviewVersion;
  reviewer_role?: ReviewRole;
  body: string;
  client_request_id: string;
} & ({ repository_alias: string; file_path: string; diff_side: 'BASE' | 'HEAD'; base_sha: string; head_sha: string;
  range: NonNullable<GateReviewComment['range']>; selected_text: string } | {
  repository_alias?: never; file_path?: never; diff_side?: never; base_sha?: never; head_sha?: never;
  range?: never; selected_text?: never;
});
export interface GateReviewCommentDraft { context: CodeSelectionContext; body: string }
export function commentSelection(comment: GateReviewComment): CodeSelectionContext | null {
  if (comment.context_type === 'GENERAL' || !comment.repository_alias || !comment.file_path || !comment.diff_side
    || !comment.base_sha || !comment.head_sha || !comment.range || !comment.selected_text) return null;
  return { repositoryAlias: comment.repository_alias, filePath: comment.file_path,
    diffSide: comment.diff_side, baseSha: comment.base_sha, headSha: comment.head_sha,
    range: { startLineNumber: comment.range.start_line, startColumn: comment.range.start_column,
      endLineNumber: comment.range.end_line, endColumn: comment.range.end_column },
    selectedText: comment.selected_text };
}
