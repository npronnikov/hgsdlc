import { describe, it, expect, beforeEach } from 'vitest';
import {
  parseAssistantProposal,
  flowEditPayloadOf,
  getAssistantProposals,
  subscribeAssistantProposals,
  upsertAssistantProposal,
  markAssistantProposalDecided,
  dismissAssistantProposal,
  resetAssistantProposals,
  FLOW_EDIT_TYPE,
} from './proposalStore';

const wireProposal = (overrides: Record<string, unknown> = {}): Record<string, unknown> => ({
  id: 'p-1',
  conversation_id: 'c-1',
  type: 'flow_edit',
  title: 'Add retry',
  description: 'Adds a retry policy',
  payload: { flowId: 'f-1', yaml: 'id: f-1\nnodes:\n  - id: n1\n' },
  status: 'PENDING',
  created_at: '2026-08-14T10:00:00Z',
  ...overrides,
});

describe('parseAssistantProposal (wire normalization)', () => {
  it('maps snake_case wire fields to the domain shape', () => {
    expect(parseAssistantProposal(wireProposal())).toEqual({
      id: 'p-1',
      conversationId: 'c-1',
      type: 'flow_edit',
      title: 'Add retry',
      description: 'Adds a retry policy',
      payload: { flowId: 'f-1', yaml: 'id: f-1\nnodes:\n  - id: n1\n' },
      status: 'PENDING',
      createdAt: '2026-08-14T10:00:00Z',
    });
  });

  it('tolerates missing description/payload/created_at', () => {
    const parsed = parseAssistantProposal({
      id: 'p-2',
      conversation_id: 'c-1',
      type: 'flow_edit',
      title: 'T',
      status: 'ACCEPTED',
    });
    expect(parsed?.description).toBeNull();
    expect(parsed?.payload).toEqual({});
    expect(parsed?.createdAt).toBe('');
  });

  it('rejects malformed rows (no id / bad status / not an object)', () => {
    expect(parseAssistantProposal(null)).toBeNull();
    expect(parseAssistantProposal('x')).toBeNull();
    expect(parseAssistantProposal(wireProposal({ id: '' }))).toBeNull();
    expect(parseAssistantProposal(wireProposal({ status: 'MAYBE' }))).toBeNull();
    expect(parseAssistantProposal(wireProposal({ payload: ['array'] }))).not.toBeNull();
  });
});

describe('flowEditPayloadOf', () => {
  it('extracts flowId+yaml for flow_edit', () => {
    const p = parseAssistantProposal(wireProposal());
    expect(flowEditPayloadOf(p!)).toEqual({
      flowId: 'f-1',
      yaml: 'id: f-1\nnodes:\n  - id: n1\n',
    });
  });

  it('null for other types or malformed payload', () => {
    // unknown kinds are rejected by the parser (mirrors the backend enum)
    expect(parseAssistantProposal(wireProposal({ type: 'note' }))).toBeNull();
    const noYaml = parseAssistantProposal(wireProposal({ payload: { flowId: 'f-1' } }))!;
    expect(flowEditPayloadOf(noYaml)).toBeNull();
    expect(FLOW_EDIT_TYPE).toBe('flow_edit');
  });

  it('parses a delta, with endLine 0 = insertion at the top (backend contract)', () => {
    const deltaOf = (delta: Record<string, unknown>) =>
      parseAssistantProposal(wireProposal({ payload: { flowId: 'f-1', delta } }))!;
    expect(flowEditPayloadOf(deltaOf({ startLine: 1, endLine: 0, content: '# top', baseLineCount: 7 })))
      .toEqual({ flowId: 'f-1', delta: { startLine: 1, endLine: 0, content: '# top', baseLineCount: 7 } });
    expect(flowEditPayloadOf(deltaOf({ startLine: 3, content: 'x', baseLineCount: 7 })))
      .toEqual({ flowId: 'f-1', delta: { startLine: 3, content: 'x', baseLineCount: 7 } });
    expect(flowEditPayloadOf(deltaOf({ startLine: 1, endLine: 1.5, content: 'x', baseLineCount: 7 }))).toBeNull();
    expect(flowEditPayloadOf(deltaOf({ startLine: 0, content: 'x', baseLineCount: 7 }))).toBeNull();
    expect(flowEditPayloadOf(deltaOf({ startLine: 1, content: 'x' }))).toBeNull();
  });
});

describe('proposal store', () => {
  beforeEach(() => {
    resetAssistantProposals();
  });

  it('upsert is idempotent by id and notifies subscribers', () => {
    const seen: string[][] = [];
    const unsubscribe = subscribeAssistantProposals(() => {
      seen.push(getAssistantProposals().map((p) => p.id));
    });
    upsertAssistantProposal(parseAssistantProposal(wireProposal())!);
    upsertAssistantProposal(parseAssistantProposal(wireProposal({ status: 'ACCEPTED' }))!);
    expect(getAssistantProposals()).toHaveLength(1);
    expect(getAssistantProposals()[0]!.status).toBe('ACCEPTED');
    expect(seen).toEqual([['p-1'], ['p-1']]);
    unsubscribe();
    upsertAssistantProposal(parseAssistantProposal(wireProposal({ id: 'p-9' }))!);
    expect(seen).toHaveLength(2);
  });

  it('snapshot is referentially stable until a mutation', () => {
    upsertAssistantProposal(parseAssistantProposal(wireProposal())!);
    const before = getAssistantProposals();
    const unsubscribe = subscribeAssistantProposals(() => {});
    expect(getAssistantProposals()).toBe(before);
    unsubscribe();
  });

  it('markAssistantProposalDecided ignores unknown ids and no-op statuses', () => {
    markAssistantProposalDecided('missing', 'DECLINED');
    expect(getAssistantProposals()).toEqual([]);
    upsertAssistantProposal(parseAssistantProposal(wireProposal())!);
    markAssistantProposalDecided('p-1', 'PENDING');
    expect(getAssistantProposals()[0]!.status).toBe('PENDING');
    markAssistantProposalDecided('p-1', 'DECLINED');
    expect(getAssistantProposals()[0]!.status).toBe('DECLINED');
  });

  it('dismiss removes the record', () => {
    upsertAssistantProposal(parseAssistantProposal(wireProposal())!);
    dismissAssistantProposal('p-1');
    expect(getAssistantProposals()).toEqual([]);
  });

  it('caps the store at the newest 20 records', () => {
    for (let i = 0; i < 25; i += 1) {
      upsertAssistantProposal(
        parseAssistantProposal(
          wireProposal({ id: `p-${i}`, created_at: `2026-08-14T10:00:${String(i).padStart(2, '0')}Z` }),
        )!,
      );
    }
    const ids = getAssistantProposals().map((p) => p.id);
    expect(ids).toHaveLength(20);
    expect(ids[0]).toBe('p-5');
    expect(ids[19]).toBe('p-24');
  });
});
