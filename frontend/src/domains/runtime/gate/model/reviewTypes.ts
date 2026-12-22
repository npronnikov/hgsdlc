/** Current /review state uses uppercase enums; gate summaries and direct receipts stay lowercase. */
export type ReviewVersion = number | string;
export type ReviewRole = string;
export type ReviewVerdict = 'APPROVE' | 'REWORK';
export type ReviewPhase = 'AWAITING_ASSIGNEE_DECISION' | 'REVIEW_IN_PROGRESS'
  | 'AWAITING_FINAL_ASSIGNEE_DECISION' | 'TAKEOVER_IN_PROGRESS' | 'APPROVED'
  | 'REWORK_REQUESTED' | 'CANCELLED';
export interface ReviewDecisionPayload {
  expected_gate_version?: ReviewVersion;
  comment?: string | null;
  instruction?: string;
  keep_changes?: boolean;
  session_policy?: string;
  reviewed_artifact_version_ids?: string[];
  review_comments_included?: boolean;
}
export interface GateReviewCycle {
  id: string;
  initial_verdict: ReviewVerdict;
  initial_decision_payload: ReviewDecisionPayload;
  initiated_by_user_id: string;
  initiated_by_username: string;
  initiated_by_display_name?: string | null;
  status: 'IN_PROGRESS' | 'COMPLETED_UNANIMOUS' | 'RETURNED_TO_ASSIGNEE';
  started_at: string;
  completed_at: string | null;
  version: ReviewVersion;
}
export interface GateReviewSlot {
  id: string;
  reviewer_role: ReviewRole;
  reviewer_user_id: string | null;
  reviewer_username: string | null;
  reviewer_display_name?: string | null;
  status: 'PENDING' | 'IN_PROGRESS' | 'APPROVED' | 'REWORK_REQUESTED';
  decision_comment: string | null;
  claimed_at: string | null;
  decided_at: string | null;
  version: ReviewVersion;
}
export interface GateReviewPermissions {
  can_approve: boolean;
  can_rework: boolean;
  can_start_review: boolean;
  can_comment: boolean;
  can_review_decide: boolean;
  can_takeover: boolean;
  reviewer_role: ReviewRole | null;
  reviewer_slot_id: string | null;
  reviewer_slot_version: ReviewVersion | null;
}
/** Immutable command acknowledgment, intentionally excludes live permissions. */
export interface GateReviewState {
  gate_id: string;
  run_id: string;
  phase: ReviewPhase;
  gate_version: ReviewVersion;
  assignee_role: ReviewRole;
  initial_verdict: ReviewVerdict | null;
  initial_decision_payload: ReviewDecisionPayload | null;
  cycle: GateReviewCycle | null;
  slots: GateReviewSlot[];
}
export interface GateReview extends GateReviewState {
  rework_resume_available?: boolean;
  assignee_roles?: ReviewRole[];
  role_candidates?: { user_id: string; role: ReviewRole; username: string; display_name?: string | null }[];
  gate: { id: string; run_id: string; node_id: string; node_execution_id: string;
    gate_kind: string; status: ReviewPhase; assignee_role: ReviewRole;
    opened_at: string; closed_at: string | null; resource_version: ReviewVersion };
  permissions: GateReviewPermissions;
  final_decision: { verdict: ReviewVerdict; actor_type: string; actor_id: string;
    actor_display_name?: string | null;
    decided_at: string; payload: ReviewDecisionPayload & { mode?: 'keep' | 'discard';
      session_policy_requested?: string; session_policy_effective?: string } } | null;
  comment_summary: { count: number; latest_created_at: string | null };
}
export interface StartGateReviewRequest {
  expected_gate_version: ReviewVersion;
  initial_verdict: ReviewVerdict;
  comment?: string;
  rework?: { instruction: string; keep_changes: boolean; session_policy: string;
    reviewed_artifact_version_ids?: string[]; review_comments_included?: boolean;
    expected_discussion_version?: string; manual_instruction?: string;
    selected_message_ids?: string[]; selected_review_slot_ids?: string[] };
  client_request_id: string;
}
export interface GateReviewDecisionRequest {
  expected_cycle_version: ReviewVersion;
  reviewer_role: ReviewRole;
  verdict: ReviewVerdict;
  comment?: string;
  client_request_id: string;
}
export type GateCommandStatus = 'accepted' | 'applied' | 'conflict' | 'invalid' | 'cancelled';

export type GateSubmission = (kind: 'approve' | 'rework' | 'input' | 'decision' | 'takeover', commandId?: string,
  edits?: readonly { path: string; content: string }[]) => void;

export interface GateCommandReceipt {
  command_id: string;
  resource_version?: ReviewVersion;
}

export function isGateCommandReceipt(receipt: unknown): receipt is GateCommandReceipt {
  return typeof receipt === 'object' && receipt !== null
    && 'command_id' in receipt && typeof receipt.command_id === 'string';
}

export interface GateActionReceipt {
  status: string;
  resource_version?: ReviewVersion;
  next_run_status?: string;
  transition?: string;
}
export function isReviewClosed(phase?: ReviewPhase): boolean {
  return phase === 'APPROVED' || phase === 'REWORK_REQUESTED' || phase === 'CANCELLED';
}
