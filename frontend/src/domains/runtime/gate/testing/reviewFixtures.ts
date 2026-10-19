import type { GateReview, GateReviewPermissions } from '../model/reviewTypes';
export const assigneePermissions: GateReviewPermissions = {
  can_approve: true, can_rework: true, can_start_review: false, can_comment: true,
  can_review_decide: false, can_takeover: true, reviewer_role: null,
  reviewer_slot_id: null, reviewer_slot_version: null,
};
export function reviewFixture(overrides: Partial<GateReview> = {}): GateReview {
  return {
    gate_id: 'gate-1', run_id: 'run-1', phase: 'AWAITING_ASSIGNEE_DECISION',
    gate_version: 3, assignee_role: 'PRODUCT_OWNER', initial_verdict: null,
    initial_decision_payload: null, cycle: null, slots: [], final_decision: null,
    gate: { id: 'gate-1', run_id: 'run-1', node_id: 'review', node_execution_id: 'exec-1',
      gate_kind: 'HUMAN_APPROVAL', status: 'AWAITING_ASSIGNEE_DECISION',
      assignee_role: 'PRODUCT_OWNER', opened_at: '2026-10-08T10:00:00Z', closed_at: null, resource_version: 3 },
    permissions: { ...assigneePermissions }, comment_summary: { count: 0, latest_created_at: null },
    ...overrides,
  };
}
export function activeReviewFixture(overrides: Partial<GateReview> = {}): GateReview {
  return reviewFixture({
    phase: 'REVIEW_IN_PROGRESS', initial_verdict: 'APPROVE', initial_decision_payload: { comment: 'initial' },
    cycle: { id: 'cycle-1', initial_verdict: 'APPROVE', initial_decision_payload: { comment: 'initial' },
      initiated_by_user_id: 'owner', initiated_by_username: 'owner', status: 'IN_PROGRESS',
      started_at: '2026-10-08T10:01:00Z', completed_at: null, version: '7' },
    slots: [{ id: 'slot-qa', reviewer_role: 'QA', reviewer_user_id: null, reviewer_username: null,
      status: 'PENDING', decision_comment: null, claimed_at: null, decided_at: null, version: '4' }],
    permissions: { ...assigneePermissions, can_approve: false, can_rework: false, can_takeover: false,
      can_review_decide: true, reviewer_role: 'QA', reviewer_slot_id: 'slot-qa', reviewer_slot_version: '4' },
    ...overrides,
  });
}
