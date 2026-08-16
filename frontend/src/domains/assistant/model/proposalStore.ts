// FEAT-1: client-side store of assistant proposals (assistant-proposal blocks the
// agent embeds in replies). Pure module state + subscribers — like
// flowEditorLiveState, no React/api — so the chat window and the Flow Editor (via
// the domain barrel) observe the same records without cross-domain wiring.

export type AssistantProposalStatus = 'PENDING' | 'ACCEPTED' | 'DECLINED';

/** Proposal kind carrying a Flow YAML draft (backend ProposalKind.FLOW_EDIT). */
export const FLOW_EDIT_TYPE = 'flow_edit' as const;

export type AssistantProposalKind = typeof FLOW_EDIT_TYPE;

export interface AssistantProposal {
  id: string;
  conversationId: string;
  type: AssistantProposalKind;
  title: string;
  description: string | null;
  payload: Record<string, unknown>;
  status: AssistantProposalStatus;
  createdAt: string;
}

/**
 * Line-delta variant of a flow_edit payload (large flows): replace the inclusive
 * 1-based line range [startLine..endLine] with `content`; endLine omitted → pure
 * insertion before startLine; empty content → deletion. `baseLineCount` is the
 * line count of the YAML the coordinates were computed against — the editor
 * refuses the apply when the current text no longer matches.
 */
export interface FlowEditDelta {
  startLine: number;
  endLine?: number;
  content: string;
  baseLineCount: number;
}

/** `payload` of a flow_edit proposal: the target flow + full yaml OR a line delta. */
export interface FlowEditPayload {
  flowId: string;
  yaml?: string;
  delta?: FlowEditDelta;
}

function asStatus(raw: unknown): AssistantProposalStatus | null {
  return raw === 'PENDING' || raw === 'ACCEPTED' || raw === 'DECLINED' ? raw : null;
}

function text(raw: unknown): string | null {
  return typeof raw === 'string' && raw.length > 0 ? raw : null;
}

/** Normalize the wire shape (ProposalResponse / SSE `proposal` frame); null when malformed. */
export function parseAssistantProposal(raw: unknown): AssistantProposal | null {
  const r = raw as Record<string, unknown>;
  const id = text(r?.id);
  const conversationId = text(r?.conversation_id);
  const type = text(r?.type);
  const title = text(r?.title);
  const status = asStatus(r?.status);
  if (!id || !conversationId || type !== FLOW_EDIT_TYPE || !title || !status) return null;
  return {
    id,
    conversationId,
    type,
    title,
    description: text(r?.description),
    payload: r?.payload && typeof r.payload === 'object' && !Array.isArray(r.payload)
      ? (r.payload as Record<string, unknown>)
      : {},
    status,
    createdAt: text(r?.created_at) ?? '',
  };
}

/** Extract the flow_edit payload; null on a malformed payload (no yaml and no complete delta). */
export function flowEditPayloadOf(proposal: AssistantProposal): FlowEditPayload | null {
  const flowId = text(proposal.payload?.flowId);
  if (!flowId) return null;
  const yaml = typeof proposal.payload.yaml === 'string' && proposal.payload.yaml.length > 0
    ? proposal.payload.yaml
    : undefined;
  const delta = parseFlowEditDelta(proposal.payload.delta);
  if (yaml) return { flowId, yaml };
  if (delta) return { flowId, delta };
  return null;
}

function parseFlowEditDelta(raw: unknown): FlowEditDelta | null {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return null;
  const d = raw as Record<string, unknown>;
  const startLine = intAtLeast(d.startLine, 1);
  const baseLineCount = intAtLeast(d.baseLineCount, 1);
  // endLine optional: absent/null, or 0 = the startLine-1 insertion encoding (top of
  // file, as the backend tolerates); present but otherwise invalid = malformed.
  const endLine = d.endLine == null ? undefined : intAtLeast(d.endLine, 0);
  if (startLine === null || baseLineCount === null || endLine === null || typeof d.content !== 'string') {
    return null;
  }
  return { startLine, endLine, content: d.content, baseLineCount };
}

function intAtLeast(raw: unknown, min: number): number | null {
  return typeof raw === 'number' && Number.isInteger(raw) && raw >= min ? raw : null;
}

// ─── Store ───

// Session-memory cap: proposals carry YAML payloads, keep the newest few only.
const MAX_PROPOSALS = 20;

const records = new Map<string, AssistantProposal>();
const listeners = new Set<() => void>();
// useSyncExternalStore requires a referentially stable snapshot per state.
let snapshot: AssistantProposal[] = [];

function publish(): void {
  snapshot = [...records.values()].sort((a, b) => (a.createdAt < b.createdAt ? -1 : 1));
  listeners.forEach((listener) => listener());
}

/** Subscribe to store changes; returns the unsubscribe handle. */
export function subscribeAssistantProposals(listener: () => void): () => void {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}

/** Stable (per-state) snapshot of all known proposals, oldest first. */
export function getAssistantProposals(): AssistantProposal[] {
  return snapshot;
}

/** Insert/replace a proposal (idempotent by id — SSE echo after a local decide). */
export function upsertAssistantProposal(proposal: AssistantProposal): void {
  records.set(proposal.id, proposal);
  while (records.size > MAX_PROPOSALS) {
    const oldest = [...records.values()].sort((a, b) => (a.createdAt < b.createdAt ? -1 : 1))[0];
    if (!oldest) break;
    records.delete(oldest.id);
  }
  publish();
}

/** Apply a `proposal_decided` frame; unknown ids (page reload, foreign decision) are ignored. */
export function markAssistantProposalDecided(
  id: string,
  status: AssistantProposalStatus,
): void {
  const existing = records.get(id);
  if (!existing || existing.status === status) return;
  upsertAssistantProposal({ ...existing, status });
}

/** Drop a consumed record (after the Flow Editor applied/decided it). */
export function dismissAssistantProposal(id: string): void {
  if (!records.delete(id)) return;
  publish();
}

/** Test hook: restore the pristine state. */
export function resetAssistantProposals(): void {
  records.clear();
  publish();
}
