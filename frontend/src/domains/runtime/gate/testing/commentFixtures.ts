import type { GateReviewComment } from '../model/commentTypes';
import type { CodeSelectionContext } from '../../code/model/types';
export const selectionContext: CodeSelectionContext = {
  repositoryAlias: 'backend', filePath: 'src/a.ts', diffSide: 'BASE',
  baseSha: 'a'.repeat(40), headSha: 'b'.repeat(40),
  range: { startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 4 }, selectedText: 'old',
};
export function commentFixture(overrides: Partial<GateReviewComment> = {}): GateReviewComment {
  return { id: 'server-1', gate_id: 'gate-1', review_cycle_id: null,
    author_user_id: 'author-id', author_username: 'original-login', author_role: 'QA',
    created_at: '2026-10-08T10:00:00Z', repository_alias: 'backend', file_path: 'src/a.ts',
    diff_side: 'BASE', base_sha: 'a'.repeat(40), head_sha: 'b'.repeat(40),
    range: { start_line: 1, start_column: 1, end_line: 1, end_column: 4 },
    selected_text: 'old', body: 'fix this', client_request_id: 'original-key', ...overrides };
}

export function generalCommentFixture(overrides: Partial<GateReviewComment> = {}): GateReviewComment {
  return commentFixture({ context_type: 'GENERAL', repository_alias: null, file_path: null, diff_side: null,
    base_sha: null, head_sha: null, range: null, selected_text: null, body: 'general topic', ...overrides });
}
