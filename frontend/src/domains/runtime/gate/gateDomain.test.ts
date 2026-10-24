// Слитный сьют: 2 исходных файлов (рецепт merge-suites v2 + канонический мок-харнесс).

import { beforeEach, describe, expect, it, vi } from 'vitest';
import { apiRequest } from '@shared/api/request';
import { approveGate, loadGateReview, startGateReview, submitGateReviewDecision } from './api/gateApi';
import type { GateArtifact, ReworkRequest } from './model/types';
import { shortSha, formatGateAssigneeRoleLabel, isNoNewTakeoverCommitsConflict, artifactEditablePath, formatRange, buildReworkInstruction, composeReworkInstruction, resolveDiscardUnavailableReason, resolveReworkDiscardBlockedReason, resolvePortalContainer, resolveTakeoverPanelConfig, TAKEOVER_PANEL_CONFIG, DISCARD_DESTRUCTIVE_WARNING, EMPTY_REQUEST_DRAFT, firstActionPath, resolveProducedArtifactFocus, takeoverModeLabel } from './model/gateUtils';

vi.mock('@shared/api/request', () => ({ apiRequest: vi.fn() }));

describe('gateReviewApi.test', () => {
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
});

describe('gateUtils.test', () => {
const ART = (v: Partial<GateArtifact>): GateArtifact => v as GateArtifact;
const REQ = (v: Partial<ReworkRequest>): ReworkRequest => v as ReworkRequest;

describe('gateUtils', () => {
  it('shortSha truncates to 10 chars and handles empty', () => {
    expect(shortSha('abcdef0123456789')).toBe('abcdef0123');
    expect(shortSha('')).toBe('—');
    expect(shortSha(null)).toBe('—');
  });

  it('takeoverModeLabel maps local and ide labels to i18n keys', () => {
    expect(takeoverModeLabel('local')).toBe('gate.browserEditor');
    expect(takeoverModeLabel('ide')).toBe('gate.externalIde');
    expect(takeoverModeLabel('')).toBe('gate.externalIde');
  });

  it('formatGateAssigneeRoleLabel uses catalog labels and preserves unknown ids', () => {
    expect(formatGateAssigneeRoleLabel('server-role', [{ id: 'server-role', label: 'Server role' }])).toBe('Server role');
    expect(formatGateAssigneeRoleLabel('unknown_ROLE')).toBe('unknown_ROLE');
    expect(formatGateAssigneeRoleLabel('')).toBe('');
  });

  it('isNoNewTakeoverCommitsConflict detects the conflict message', () => {
    expect(isNoNewTakeoverCommitsConflict(new Error('conflict: Takeover branch has no new commits to continue'))).toBe(true);
    expect(isNoNewTakeoverCommitsConflict(new Error('some other error'))).toBe(false);
    expect(isNoNewTakeoverCommitsConflict(undefined)).toBe(false);
  });

  it('firstActionPath возвращает первый changed-файл, совпадающий с editablePaths', () => {
    const changes = [
      { path: '.gitignore' },
      { path: 'src/demo/Sample.java' },
      { path: 'input/questionnaire.json' },
    ];
    expect(firstActionPath(changes, ['input/questionnaire.json', 'src/demo/Sample.java']))
      .toBe('src/demo/Sample.java');
  });

  it('firstActionPath возвращает пусто, если нет совпадений или пустые входы', () => {
    expect(firstActionPath([{ path: 'a.js' }], ['b.js'])).toBe('');
    expect(firstActionPath([{ path: 'a.js' }], [])).toBe('');
    expect(firstActionPath(null, ['a.js'])).toBe('');
  });

  it('artifactEditablePath prefers workspace_path over path', () => {
    expect(artifactEditablePath(ART({ workspace_path: 'ws/a.md', path: 'a.md' }))).toBe('ws/a.md');
    expect(artifactEditablePath(ART({ path: 'a.md' }))).toBe('a.md');
    expect(artifactEditablePath(ART({}))).toBe('');
  });

  it('resolveProducedArtifactFocus matches main-prefixed project artifacts against workspace paths', () => {
    const focus = resolveProducedArtifactFocus({
      run: {
        current_node_id: 'review',
        flow_snapshot: {
          nodes: [
            {
              id: 'review',
              produced_artifacts: [{ scope: 'project', path: 'main/docs/spec.md' }],
            },
          ],
        },
      } as Parameters<typeof resolveProducedArtifactFocus>[0]['run'],
      gate: { node_id: 'review' } as Parameters<typeof resolveProducedArtifactFocus>[0]['gate'],
      changes: [{ path: 'docs/spec.md', workspace_path: 'main/docs/spec.md' }] as Parameters<typeof resolveProducedArtifactFocus>[0]['changes'],
      runScopeChanges: [],
    });

    expect(focus).toEqual({ path: 'docs/spec.md', panel: 'changes' });
  });

  it('formatRange renders line/column range and handles null', () => {
    expect(formatRange({ startLineNumber: 1, startColumn: 2, endLineNumber: 3, endColumn: 4 }))
      .toBe('L1:C2 - L3:C4');
    expect(formatRange(null)).toBe('');
  });

  it('buildReworkInstruction lists requests with optional range/selection', () => {
    const out = buildReworkInstruction([
      REQ({ path: 'a.md', scope: 'file', instruction: 'fix it' }),
      REQ({
        path: 'b.md', scope: 'selection', instruction: 'tighten', range: { startLineNumber: 1, startColumn: 1, endLineNumber: 2, endColumn: 5 }, selectedText: 'hello',
      }),
    ]);
    expect(out).toMatch(/Path: a\.md/);
    expect(out).toMatch(/Instruction: fix it/);
    expect(out).toMatch(/Range: L1:C1 - L2:C5/);
    expect(out).toMatch(/hello/);
  });

  it('composeReworkInstruction merges manual text and request list', () => {
    const out = composeReworkInstruction('manual', [REQ({ path: 'a', scope: 'file', instruction: 'fix' })]);
    expect(out).toMatch(/manual/);
    expect(out).toMatch(/fix/);
  });

  it('composeReworkInstruction handles empty inputs', () => {
    expect(composeReworkInstruction('', [])).toBe('');
    expect(composeReworkInstruction('   ', [])).toBe('');
  });

  it('resolveDiscardUnavailableReason maps known reason codes to i18n keys', () => {
    expect(resolveDiscardUnavailableReason('rework_target_missing')).toBe('gate.reworkTargetMissing');
    expect(resolveDiscardUnavailableReason('rework_target_kind_unsupported')).toBe('gate.reworkTargetKindUnsupported');
    expect(resolveDiscardUnavailableReason('rework_target_checkpoint_disabled')).toBe('gate.reworkTargetCheckpointDisabled');
    expect(resolveDiscardUnavailableReason('target_checkpoint_not_found')).toBe('gate.reworkTargetCheckpointNotFound');
    expect(resolveDiscardUnavailableReason('unknown_code')).toBe('gate.discardUnavailable');
  });

  it('resolveReworkDiscardBlockedReason prioritizes pending-requests reason', () => {
    expect(resolveReworkDiscardBlockedReason('rework_target_missing', true)).toBe('gate.rollbackDisabledByRequests');
    expect(resolveReworkDiscardBlockedReason('rework_target_missing', false)).toBe('gate.reworkTargetMissing');
  });

  it('resolvePortalContainer falls back to fullscreenElement or body', () => {
    const result = resolvePortalContainer();
    expect(result === document.body || result === document.fullscreenElement).toBe(true);
  });

  it('TAKEOVER_PANEL_CONFIG has start and outcome-specific continue entries', () => {
    expect(TAKEOVER_PANEL_CONFIG.start).toMatchObject({
      mode: 'start',
      submitAction: 'takeover-start',
      showExpectedRemoteHeadSha: false,
    });
    expect(TAKEOVER_PANEL_CONFIG.continueApprove).toMatchObject({
      mode: 'continue',
      completionMode: 'approve_and_continue',
      outcomeColor: 'success',
      outcomeLabel: 'gate.flowWillContinue',
      submitAction: 'takeover-continue',
      showExpectedRemoteHeadSha: true,
    });
    expect(TAKEOVER_PANEL_CONFIG.continueReturn).toMatchObject({
      mode: 'continue',
      completionMode: 'return_to_gate',
      outcomeColor: 'warning',
      outcomeLabel: 'gate.gateRemainsOpen',
      submitAction: 'takeover-continue',
      showExpectedRemoteHeadSha: true,
    });
    expect(resolveTakeoverPanelConfig(null, 'approve_and_continue')).toBeNull();
    expect(resolveTakeoverPanelConfig('start', 'return_to_gate')).toBe(
      TAKEOVER_PANEL_CONFIG.start,
    );
    expect(resolveTakeoverPanelConfig('continue', 'approve_and_continue')).toBe(
      TAKEOVER_PANEL_CONFIG.continueApprove,
    );
    expect(resolveTakeoverPanelConfig('continue', 'return_to_gate')).toBe(
      TAKEOVER_PANEL_CONFIG.continueReturn,
    );
  });

  it('DISCARD_DESTRUCTIVE_WARNING and EMPTY_REQUEST_DRAFT are stable constants', () => {
    expect(DISCARD_DESTRUCTIVE_WARNING).toBe('gate.discardDestructiveWarning');
    expect(EMPTY_REQUEST_DRAFT).toEqual({
      scope: 'file', path: '', selectedText: '', range: null, instruction: '',
    });
  });
});
});
