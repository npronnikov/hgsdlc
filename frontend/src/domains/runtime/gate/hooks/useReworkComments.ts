import { useMemo, useState } from 'react';
import type { GateReviewComment } from '../model/commentTypes';
import { codeReworkComments, reviewerReworkReasons } from '../model/reworkComments';
import type { ReviewerReworkReason } from '../model/reworkComments';
import type { GateReviewSlot } from '../model/reviewTypes';

export interface ReworkCommentSelectionController {
  comments: GateReviewComment[];
  reasons: ReviewerReworkReason[];
  selectedReasonIds: ReadonlySet<string>;
  toggleReason: (id: string, checked: boolean) => void;
  selectedIds: ReadonlySet<string>;
  selectedCount: number;
  allSelected: boolean;
  toggle: (id: string, checked: boolean) => void;
  toggleAll: (checked: boolean) => void;
  reset: () => void;
}
interface UseReworkCommentsArgs {
  gateId?: string | null;
  actorId?: string;
  comments: GateReviewComment[];
  reviewerSlots?: readonly GateReviewSlot[];
}

export function useReworkComments({ gateId, actorId, comments, reviewerSlots }: UseReworkCommentsArgs): ReworkCommentSelectionController {
  const identity = JSON.stringify([gateId, actorId]);
  const [selection, setSelection] = useState<{ identity: string; choices: Record<string, boolean> }>(() => ({ identity, choices: {} }));
  // Reset during render so an old actor's choices cannot appear for even one frame.
  if (selection.identity !== identity) setSelection({ identity, choices: {} });
  const choices = selection.identity === identity ? selection.choices : {};
  const roots = useMemo(() => codeReworkComments(comments), [comments]);
  const reasons = useMemo(() => reviewerReworkReasons(reviewerSlots ?? []), [reviewerSlots]);
  const selectedReasonIds = new Set(reasons.filter((reason) => choices[`reason:${reason.id}`] !== false).map((reason) => reason.id));
  const selectedIds = new Set<string>();
  let total = 0;
  for (const root of roots) {
    const replies = root.replies ?? [];
    total += 1 + replies.length;
    // Корень выбирается независимо: снятие всех ответов не снимает его галочку —
    // только явный клик по корню (toggle(root)) переключает ветку целиком.
    if (choices[root.id] !== false) selectedIds.add(root.id);
    for (const reply of replies) {
      if ((choices[reply.id] ?? choices[root.id]) !== false) selectedIds.add(reply.id);
    }
  }
  const update = (ids: string[], checked: boolean) => setSelection((previous) => ({ identity,
    choices: { ...(previous.identity === identity ? previous.choices : {}), ...Object.fromEntries(ids.map((id) => [id, checked])) } }));
  return {
    comments: roots,
    reasons,
    selectedReasonIds,
    toggleReason: (id, checked) => { if (reasons.some((reason) => reason.id === id)) update([`reason:${id}`], checked); },
    selectedIds,
    selectedCount: selectedIds.size,
    allSelected: total > 0 && selectedIds.size === total,
    toggle: (id, checked) => {
      const root = roots.find((comment) => comment.id === id);
      if (root) update([root.id, ...(root.replies ?? []).map((reply) => reply.id)], checked);
      else if (roots.some((comment) => comment.replies?.some((reply) => reply.id === id))) update([id], checked);
    },
    toggleAll: (checked) => update(roots.flatMap((root) => [root.id, ...(root.replies ?? []).map((reply) => reply.id)]), checked),
    reset: () => setSelection({ identity, choices: {} }),
  };
}
