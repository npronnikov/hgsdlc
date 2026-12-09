import { selectionLabel } from '@domains/runtime/code';
import { commentSelection } from './commentTypes';
import type { GateReviewComment } from './commentTypes';
import type { GateReviewSlot } from './reviewTypes';

export interface ReworkDiscussionSelection {
  expectedDiscussionVersion: string;
  manualInstruction: string;
  selectedMessageIds: string[];
  selectedReviewSlotIds: string[];
}

export function confirmedReworkSelection(version: string | undefined, instruction: string, messages: ReadonlySet<string>,
  reviewerSlots: ReadonlySet<string>): ReworkDiscussionSelection | undefined {
  if (version === undefined) return undefined;
  return { expectedDiscussionVersion: version, manualInstruction: instruction,
    selectedMessageIds: [...messages], selectedReviewSlotIds: [...reviewerSlots] };
}

export interface ReviewerReworkReason { id: string; author: string; role: string; body: string }

export function reviewerReworkReasons(slots: readonly GateReviewSlot[]): ReviewerReworkReason[] {
  return slots.flatMap((slot) => {
    const body = slot.decision_comment;
    if (slot.status !== 'REWORK_REQUESTED' || !body?.trim()) return [];
    return [{ id: slot.id, author: slot.reviewer_display_name?.trim() || slot.reviewer_username || slot.reviewer_role,
      role: slot.reviewer_role, body }];
  });
}

export function codeReworkComments(comments: GateReviewComment[]): GateReviewComment[] {
  return comments.filter((comment) => commentSelection(comment) !== null);
}

export function reworkBranchState(comment: GateReviewComment, selectedIds: ReadonlySet<string>) {
  const replies = comment.replies ?? [];
  if (!replies.length) return { checked: selectedIds.has(comment.id), indeterminate: false };
  const count = replies.filter((reply) => selectedIds.has(reply.id)).length;
  // Тире показывает частичный выбор ответов и перекрывает галочку корня;
  // сам корень при этом остаётся выбранным (в selectedIds).
  const partial = count > 0 && count < replies.length;
  return { checked: selectedIds.has(comment.id) && !partial, indeterminate: partial };
}

function quote(value: string): string { return value.split(/\r?\n/).map(line => `> ${line}`).join('\n'); }

/** The root gives selected replies their context, even for a partially selected branch. */
export function composeCommentReworkInstruction(manual: string, comments: GateReviewComment[], selectedIds: ReadonlySet<string>,
  reasons: readonly ReviewerReworkReason[] = [], selectedReasonIds: ReadonlySet<string> = new Set()): string {
  const parts = [manual.trim()];
  for (const reason of reasons) if (selectedReasonIds.has(reason.id)) parts.push(`• ${reason.author} (${reason.role}):\n${quote(reason.body)}`);
  for (const root of codeReworkComments(comments)) {
    const replies = (root.replies ?? []).filter((reply) => selectedIds.has(reply.id));
    if (!selectedIds.has(root.id) && !replies.length) continue;
    const context = commentSelection(root)!;
    const range = context.range;
    const author = (message: { author_display_name?: string | null; author_username: string; author_role: string }) =>
      `${message.author_display_name?.trim() || message.author_username} (${message.author_role})`;
    parts.push(`${context.contextType === 'RUN_ARTIFACT' ? 'Historical artifact evidence: ' : ''}${selectionLabel(context)} · L${range.startLineNumber}:${range.startColumn}–L${range.endLineNumber}:${range.endColumn}\n`
      + (context.contextType === 'RUN_ARTIFACT' ? `SHA-256: ${context.artifactContext.content_sha256}\n`
        + (context.artifactContext.producer_node_id ? `Producer: ${context.artifactContext.producer_node_id}\n` : '')
        + (context.artifactContext.producer_node_execution_id ? `Execution: ${context.artifactContext.producer_node_execution_id}\n` : '')
        + 'If rerunning its producer, write the current declared output; the historical path identifies evidence, not the output destination. '
        + 'If reworking project files, use this artifact as context for those changes.\n'
        + `Source excerpt:\n${quote(context.selectedText)}\n` : '')
      + `• ${author(root)}:\n${quote(root.body)}`
      + replies.map((reply) => `\n  ↳ ${author(reply)}:\n${quote(reply.body)}`).join(''));
  }
  return parts.filter(Boolean).join('\n\n');
}
