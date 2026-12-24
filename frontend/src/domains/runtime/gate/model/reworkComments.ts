import i18n, { getCurrentLocale } from '@shared/i18n';
import { selectionLabel, type VisualProposal } from '@domains/runtime/code';
import { commentSelection, commentTarget, commentTargetPath, visualCommentTarget } from './commentTypes';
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
  return comments.filter((comment) => commentTarget(comment) !== null);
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

function visualXPath(id?: string, path?: string): string | undefined {
  if (id) return `//*[@data-design-id='${id}']`;
  if (path) return '/html/body' + path.split('.').map(segment => `/*[${Number(segment) + 1}]`).join('');
}

/** The root gives selected replies their context, even for a partially selected branch. */
// Render saved suggestions in the language selected when composing Rework.
function changeText(operation: VisualProposal, saved: string): string {
  const language = getCurrentLocale();
  if (language === (operation.language ?? 'ru')) return saved;
  const changes = operation.type === 'batch' ? operation.changes : [operation];
  if (!changes?.length) return saved;
  return changes.map(item => {
    if (item.type === 'replace_text') {
      return language === 'en' ? 'Change text from “' + item.old + '” to “' + item.new + '”'
        : 'Изменить текст с «' + item.old + '» на «' + item.new + '»';
    }
    const label = i18n.t('designReview.fields.' + item.property, { lng: language }).toLowerCase();
    const value = item.type === 'set_style_token' ? 'var(' + item.new + ')' : item.new;
    return language === 'en' ? 'Change ' + label + ' to ' + value
      : 'Изменить ' + label + ' (' + item.property + ') на ' + value;
  }).join('\n');
}

export function composeCommentReworkInstruction(manual: string, comments: GateReviewComment[], selectedIds: ReadonlySet<string>,
  reasons: readonly ReviewerReworkReason[] = [], selectedReasonIds: ReadonlySet<string> = new Set()): string {
  const parts = [manual.trim()];
  for (const reason of reasons) if (selectedReasonIds.has(reason.id)) parts.push(`• ${reason.author} (${reason.role}):\n${quote(reason.body)}`);
  for (const root of codeReworkComments(comments)) {
    const replies = (root.replies ?? []).filter((reply) => selectedIds.has(reply.id));
    const includeRoot = selectedIds.has(root.id);
    if (!includeRoot && !replies.length) continue;
    const operation = root.visual_context?.operation;
    const label = operation ? 'Change request' : 'Comment';
    const messages = [
      ...(includeRoot ? [`${label}:\n${quote(operation ? changeText(operation, root.body) : root.body)}`] : []),
      ...replies.map(reply => `Reply:\n${quote(reply.body)}`),
    ].join('\n');
    const visual = visualCommentTarget(root);
    if (visual) {
      const anchor = visual.visualContext;
      const xpath = visualXPath(anchor.element_id, anchor.element_path);
      parts.push(`File: ${commentTargetPath(visual)}\n${xpath ? `XPath: ${xpath}\n` : ''}${messages}`);
      continue;
    }
    const context = commentSelection(root)!;
    const range = context.range;
    parts.push(`${context.contextType === 'RUN_ARTIFACT' ? 'Historical artifact evidence: ' : ''}${selectionLabel(context)} · L${range.startLineNumber}:${range.startColumn}–L${range.endLineNumber}:${range.endColumn}\n`
      + (context.contextType === 'RUN_ARTIFACT' ? `SHA-256: ${context.artifactContext.content_sha256}\n`
        + (context.artifactContext.producer_node_id ? `Producer: ${context.artifactContext.producer_node_id}\n` : '')
        + (context.artifactContext.producer_node_execution_id ? `Execution: ${context.artifactContext.producer_node_execution_id}\n` : '')
        + 'If rerunning its producer, write the current declared output; the historical path identifies evidence, not the output destination. '
        + 'If reworking project files, use this artifact as context for those changes.\n'
        + `Source excerpt:\n${quote(context.selectedText)}\n` : '')
      + (includeRoot ? messages : `Comment:\n${quote(root.body)}\n${messages}`));
  }
  return parts.filter(Boolean).join('\n\n');
}
