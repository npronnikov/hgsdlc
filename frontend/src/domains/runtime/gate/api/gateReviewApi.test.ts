import { beforeEach, describe, expect, it, vi } from 'vitest';
import { apiRequest } from '@shared/api/request';
import { approveGate, loadGateReview, startGateReview, submitGateReviewDecision } from './gateApi';

vi.mock('@shared/api/request', () => ({ apiRequest: vi.fn() }));
const key = '3b48acbd-e548-4028-ac26-1b5714b1b123';
beforeEach(() => { vi.mocked(apiRequest).mockReset(); });
describe('gate review API', () => {
  it('loads selected history with AbortSignal without a workspace request', async () => {
    const controller = new AbortController();
    vi.mocked(apiRequest).mockResolvedValue({ phase: 'APPROVED', permissions: { can_approve: false } });
    expect(await loadGateReview('old', controller.signal)).toMatchObject({ phase: 'APPROVED' });
    expect(apiRequest).toHaveBeenCalledWith('/runtime/gates/old/review', { signal: controller.signal });
  });
  it('sends atomic initial Rework including policies and opaque gate version', async () => {
    const body = { expected_gate_version: '17', initial_verdict: 'REWORK' as const,
      comment: 'context', client_request_id: key, rework: { instruction: 'fix', keep_changes: true,
        session_policy: 'new_session', reviewed_artifact_version_ids: [] } };
    await startGateReview('g', body);
    expect(apiRequest).toHaveBeenCalledWith('/runtime/gates/g/start-review', {
      method: 'POST', headers: { 'Idempotency-Key': key }, body: JSON.stringify(body),
    });
  });
  it('sends only reviewer verdict fields with the same UUID header', async () => {
    const body = { expected_cycle_version: '29', reviewer_role: 'QA' as const, verdict: 'REWORK' as const,
      comment: 'bug', client_request_id: key };
    await submitGateReviewDecision('g', body);
    expect(apiRequest).toHaveBeenCalledWith('/runtime/gates/g/review-decision', {
      method: 'POST', headers: { 'Idempotency-Key': key }, body: JSON.stringify(body),
    });
  });
  it('preserves direct approval body and explicit UUID on replay', async () => {
    const body = { expectedGateVersion: '9', comment: 'ok', reviewedArtifactVersionIds: [] };
    await approveGate('g', body, key);
    await approveGate('g', body, key);
    const calls = vi.mocked(apiRequest).mock.calls;
    expect(calls[0]?.[1]).toEqual(calls[1]?.[1]);
    expect(calls[0]?.[1]).toMatchObject({ headers: { 'Idempotency-Key': key },
      body: JSON.stringify({ expected_gate_version: '9', comment: 'ok', reviewed_artifact_version_ids: [] }) });
  });
});
