/**
 * F13 regression: the preview/banner record must be selected per OPEN FLOW, not as
 * the globally newest flow_edit — with two PENDING proposals (flow-a older, flow-b
 * newer) the editor of flow-a must still preview flow-a, and a cross-surface DECLINE
 * of flow-a must discard its draft.
 */
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { renderHook, act, waitFor } from '@testing-library/react';
import {
  resetAssistantProposals,
  upsertAssistantProposal,
  type AssistantProposal,
} from '@domains/assistant/model';
import { decideAssistantProposal } from '@domains/assistant';
import { message } from '@shared/index';
import { useFlowEditProposal } from './useFlowEditProposal';
import type { UseFlowEditorResult } from './useFlowEditor';

vi.mock('@domains/assistant', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@domains/assistant')>();
  return { ...actual, decideAssistantProposal: vi.fn(async () => null) };
});

const decideSpy = vi.mocked(decideAssistantProposal);
const warnSpy = vi.spyOn(message, 'warning');
const errorSpy = vi.spyOn(message, 'error');

// The editor's yaml is stateful: buildFlowYaml must reflect what importFlowYaml
// last applied, so a wrongly snapshotted baseline is observable in the restore.
function fakeEditor(flowId: string, rawFlowYaml = ''): UseFlowEditorResult {
  let yaml = 'pre-yaml';
  return {
    flowMeta: { flowId },
    canManageCatalog: true,
    isEditing: true,
    currentStatus: 'published',
    latestPublishedVersion: '1.0',
    rawFlowYaml,
    buildFlowYaml: () => yaml,
    importFlowYaml: vi.fn((value: string) => {
      yaml = value;
      return true;
    }),
    cancelEdit: vi.fn(async () => true),
    beginEditDraft: vi.fn(async () => undefined),
    startDraftFromPublished: vi.fn(),
    setIsEditing: vi.fn(),
  } as unknown as UseFlowEditorResult;
}

let seq = 0;

function proposal(flowId: string, status: AssistantProposal['status'] = 'PENDING'): AssistantProposal {
  seq += 1;
  return {
    id: `p-${flowId}-${seq}`,
    conversationId: 'conv-1',
    type: 'flow_edit',
    title: `Edit ${flowId}`,
    description: null,
    payload: { flowId, yaml: `nodes-${flowId}` },
    status,
    createdAt: `2026-08-14T10:${String(seq).padStart(2, '0')}:00Z`,
  };
}

describe('useFlowEditProposal (F13: per-open-flow selection)', () => {
  beforeEach(() => {
    resetAssistantProposals();
    decideSpy.mockClear();
    warnSpy.mockClear();
    errorSpy.mockClear();
    seq = 0;
  });

  it('previews the PENDING proposal of the open flow even when a newer one targets another flow', async () => {
    const a = proposal('flow-a');
    const b = proposal('flow-b');
    upsertAssistantProposal(a);
    upsertAssistantProposal(b);
    const editor = fakeEditor('flow-a');

    const { result } = renderHook(() => useFlowEditProposal(editor, 'flow-a'));

    await waitFor(() => expect(editor.importFlowYaml).toHaveBeenCalledWith('nodes-flow-a'));
    expect(editor.importFlowYaml).not.toHaveBeenCalledWith('nodes-flow-b');
    expect(result.current.open).toBe(true);
    expect(result.current.title).toBe('Edit flow-a');
  });

  it('keeps the flow-a banner when flow-b arrives and discards the draft when flow-a is declined cross-surface', async () => {
    const a = proposal('flow-a');
    upsertAssistantProposal(a);
    const editor = fakeEditor('flow-a');
    const { result } = renderHook(() => useFlowEditProposal(editor, 'flow-a'));
    await waitFor(() => expect(editor.importFlowYaml).toHaveBeenCalledWith('nodes-flow-a'));

    act(() => {
      upsertAssistantProposal(proposal('flow-b'));
    });
    expect(result.current.open).toBe(true);
    expect(result.current.title).toBe('Edit flow-a');
    expect(editor.importFlowYaml).not.toHaveBeenCalledWith('nodes-flow-b');

    act(() => {
      upsertAssistantProposal({ ...a, status: 'DECLINED' });
    });
    await waitFor(() => expect(editor.importFlowYaml).toHaveBeenCalledWith('pre-yaml', { silent: true }));
    expect(result.current.open).toBe(false);
  });

  it('shows no banner for a flow without proposals', () => {
    upsertAssistantProposal(proposal('flow-b'));
    const editor = fakeEditor('flow-a');

    const { result } = renderHook(() => useFlowEditProposal(editor, 'flow-a'));

    expect(result.current.open).toBe(false);
    expect(editor.importFlowYaml).not.toHaveBeenCalled();
  });

  it("create screen previews a flowId 'new' proposal (the agent has no uuid yet)", async () => {
    upsertAssistantProposal(proposal('new'));
    const editor = fakeEditor('');

    const { result } = renderHook(() => useFlowEditProposal(editor, 'create', true));

    await waitFor(() => expect(editor.importFlowYaml).toHaveBeenCalledWith('nodes-new'));
    expect(result.current.open).toBe(true);
    expect(result.current.title).toBe('Edit new');
  });

  it("create screen ignores proposals targeting other flows despite flowId 'new' absence", () => {
    upsertAssistantProposal(proposal('flow-a'));
    const editor = fakeEditor('');

    const { result } = renderHook(() => useFlowEditProposal(editor, 'create', true));

    expect(result.current.open).toBe(false);
    expect(editor.importFlowYaml).not.toHaveBeenCalled();
  });

  it('R5: keeps the user baseline when a second same-flow proposal replaces the first preview', async () => {
    upsertAssistantProposal(proposal('flow-a'));
    const editor = fakeEditor('flow-a');
    const { result } = renderHook(() => useFlowEditProposal(editor, 'flow-a'));
    await waitFor(() => expect(editor.importFlowYaml).toHaveBeenCalledWith('nodes-flow-a'));

    const second = {
      ...proposal('flow-a'),
      payload: { flowId: 'flow-a', yaml: 'nodes-flow-a-2' },
    };
    act(() => {
      upsertAssistantProposal(second);
    });
    await waitFor(() => expect(editor.importFlowYaml).toHaveBeenCalledWith('nodes-flow-a-2'));
    expect(result.current.open).toBe(true);

    act(() => {
      upsertAssistantProposal({ ...second, status: 'DECLINED' });
    });
    await waitFor(() => expect(editor.importFlowYaml).toHaveBeenCalledWith('pre-yaml', { silent: true }));
    expect(editor.importFlowYaml).not.toHaveBeenCalledWith('nodes-flow-a', { silent: true });
  });

  it('decline on the banner restores the pre-proposal baseline (one step back)', async () => {
    upsertAssistantProposal(proposal('flow-a'));
    const editor = fakeEditor('flow-a');
    const { result } = renderHook(() => useFlowEditProposal(editor, 'flow-a'));
    await waitFor(() => expect(result.current.canAccept).toBe(true));

    act(() => {
      result.current.decline();
    });

    await waitFor(() => expect(decideSpy).toHaveBeenCalledWith('p-flow-a-1', 'decline'));
    expect(editor.importFlowYaml).toHaveBeenCalledWith('pre-yaml', { silent: true });
    expect(result.current.open).toBe(false);
  });

  it('decline exits editing entirely when the preview flipped the editor into edit mode', async () => {
    upsertAssistantProposal(proposal('flow-a'));
    const editor = fakeEditor('flow-a');
    (editor as { isEditing: boolean }).isEditing = false;
    const { result } = renderHook(() => useFlowEditProposal(editor, 'flow-a'));
    await waitFor(() => expect(editor.startDraftFromPublished).toHaveBeenCalled());
    await waitFor(() => expect(result.current.canAccept).toBe(true));

    act(() => {
      result.current.decline();
    });

    await waitFor(() => expect(editor.cancelEdit).toHaveBeenCalled());
    expect(editor.importFlowYaml).not.toHaveBeenCalledWith('pre-yaml', { silent: true });
  });

  it('R6: accept is a no-op until a preview import succeeded', async () => {
    upsertAssistantProposal(proposal('flow-a'));
    const editor = fakeEditor('flow-a');
    vi.mocked(editor.importFlowYaml).mockReturnValueOnce(false);
    const { result } = renderHook(() => useFlowEditProposal(editor, 'flow-a'));

    await waitFor(() => expect(editor.importFlowYaml).toHaveBeenCalled());
    expect(result.current.open).toBe(false);
    expect(result.current.canAccept).toBe(false);
    act(() => {
      result.current.accept();
    });
    expect(decideSpy).not.toHaveBeenCalled();

    act(() => {
      upsertAssistantProposal({
        ...proposal('flow-a'),
        payload: { flowId: 'flow-a', yaml: 'nodes-flow-a-2' },
      });
    });
    await waitFor(() => expect(result.current.canAccept).toBe(true));
    act(() => {
      result.current.accept();
    });
    await waitFor(() => expect(decideSpy).toHaveBeenCalledWith('p-flow-a-2', 'accept'));
  });

  it('previews a line-delta proposal against the live draft', async () => {
    const delta = {
      ...proposal('flow-a'),
      payload: { flowId: 'flow-a', delta: { startLine: 1, endLine: 1, content: 'post-yaml', baseLineCount: 1 } },
    };
    upsertAssistantProposal(delta);
    const editor = fakeEditor('flow-a');
    const { result } = renderHook(() => useFlowEditProposal(editor, 'flow-a'));

    await waitFor(() => expect(editor.importFlowYaml).toHaveBeenCalledWith('post-yaml'));
    expect(result.current.canAccept).toBe(true);
  });

  it('refuses a stale delta (base line count mismatch) without touching the editor', async () => {
    const stale = {
      ...proposal('flow-a'),
      payload: { flowId: 'flow-a', delta: { startLine: 4, content: 'x: 1', baseLineCount: 9 } },
    };
    upsertAssistantProposal(stale);
    const editor = fakeEditor('flow-a');
    const { result } = renderHook(() => useFlowEditProposal(editor, 'flow-a'));

    await waitFor(() => expect(warnSpy).toHaveBeenCalledTimes(1));
    expect(result.current.open).toBe(false);
    expect(editor.importFlowYaml).not.toHaveBeenCalled();
    expect(editor.startDraftFromPublished).not.toHaveBeenCalled();
    expect(result.current.canAccept).toBe(false);
  });

  it('applies a delta against the canonical serialization (currentYaml) even in view mode, ignoring rawFlowYaml', async () => {
    const delta = {
      ...proposal('flow-a'),
      payload: { flowId: 'flow-a', delta: { startLine: 1, endLine: 1, content: 'edited', baseLineCount: 1 } },
    };
    upsertAssistantProposal(delta);
    const editor = fakeEditor('flow-a', 'saved-yaml\nwith\nfive\nlines\nhere');
    (editor as { isEditing: boolean }).isEditing = false;

    renderHook(() => useFlowEditProposal(editor, 'flow-a'));

    // Base is buildFlowYaml() ('pre-yaml', 1 line) — the text FLOW_UNSAVED publishes —
    // NOT the 5-line stored rawFlowYaml (which would fail the baseLineCount guard).
    await waitFor(() => expect(editor.importFlowYaml).toHaveBeenCalledWith('edited'));
  });

  it('declining a refused delta leaves the editor untouched (nothing was applied)', async () => {
    const stale = {
      ...proposal('flow-a'),
      payload: { flowId: 'flow-a', delta: { startLine: 4, content: 'x: 1', baseLineCount: 9 } },
    };
    upsertAssistantProposal(stale);
    const editor = fakeEditor('flow-a');
    (editor as { isEditing: boolean }).isEditing = false;
    const { result } = renderHook(() => useFlowEditProposal(editor, 'flow-a'));
    await waitFor(() => expect(warnSpy).toHaveBeenCalledTimes(1));
    expect(result.current.open).toBe(false);
    expect(editor.importFlowYaml).not.toHaveBeenCalled();

    act(() => {
      result.current.decline();
    });

    await waitFor(() => expect(decideSpy).toHaveBeenCalledWith('p-flow-a-1', 'decline'));
    expect(editor.importFlowYaml).not.toHaveBeenCalled();
    expect(result.current.open).toBe(false);
  });

  it('warns about a refused delta once, not on every proposals-store emission', async () => {
    const stale = {
      ...proposal('flow-a'),
      payload: { flowId: 'flow-a', delta: { startLine: 4, content: 'x: 1', baseLineCount: 9 } },
    };
    upsertAssistantProposal(stale);
    const editor = fakeEditor('flow-a');
    renderHook(() => useFlowEditProposal(editor, 'flow-a'));

    await waitFor(() => expect(warnSpy).toHaveBeenCalledTimes(1));
    act(() => {
      upsertAssistantProposal(proposal('flow-b'));
    });
    await new Promise((resolve) => setTimeout(resolve, 20));
    expect(warnSpy).toHaveBeenCalledTimes(1);
  });

  it('shows the apply-failure error once, not on every proposals-store emission', async () => {
    upsertAssistantProposal(proposal('flow-a'));
    const editor = fakeEditor('flow-a');
    editor.importFlowYaml = vi.fn(() => false);
    renderHook(() => useFlowEditProposal(editor, 'flow-a'));

    await waitFor(() => expect(errorSpy).toHaveBeenCalledTimes(1));
    act(() => {
      upsertAssistantProposal(proposal('flow-b'));
    });
    await new Promise((resolve) => setTimeout(resolve, 20));
    expect(errorSpy).toHaveBeenCalledTimes(1);
  });

  it('chat-card accept ends the chain: a follow-up proposal snapshots the accepted draft as baseline', async () => {
    const a = proposal('flow-a');
    upsertAssistantProposal(a);
    const editor = fakeEditor('flow-a');
    const { result } = renderHook(() => useFlowEditProposal(editor, 'flow-a'));
    await waitFor(() => expect(result.current.canAccept).toBe(true));

    act(() => {
      upsertAssistantProposal({ ...a, status: 'ACCEPTED' });
    });

    const b = { ...proposal('flow-a'), payload: { flowId: 'flow-a', yaml: 'nodes-flow-a-2' } };
    act(() => {
      upsertAssistantProposal(b);
    });
    await waitFor(() => expect(editor.importFlowYaml).toHaveBeenCalledWith('nodes-flow-a-2'));

    act(() => {
      upsertAssistantProposal({ ...b, status: 'DECLINED' });
    });
    await waitFor(() => expect(editor.importFlowYaml).toHaveBeenCalledWith('nodes-flow-a', { silent: true }));
    expect(editor.importFlowYaml).not.toHaveBeenCalledWith('pre-yaml', { silent: true });
  });

  it('does not import the preview when the proposal is declined cross-tab while edit-mode entry is awaited', async () => {
    let resolveEntry!: () => void;
    const entry = new Promise<void>((resolve) => { resolveEntry = resolve; });
    const a = proposal('flow-a');
    upsertAssistantProposal(a);
    const editor = fakeEditor('flow-a');
    (editor as { isEditing: boolean }).isEditing = false;
    (editor as { currentStatus: string }).currentStatus = 'draft';
    editor.beginEditDraft = vi.fn(() => entry);
    const { result } = renderHook(() => useFlowEditProposal(editor, 'flow-a'));

    await waitFor(() => expect(editor.beginEditDraft).toHaveBeenCalled());
    expect(editor.importFlowYaml).not.toHaveBeenCalled();
    act(() => {
      upsertAssistantProposal({ ...a, status: 'DECLINED' });
    });
    await act(async () => {
      resolveEntry();
    });
    expect(editor.importFlowYaml).not.toHaveBeenCalled();
    expect(result.current.open).toBe(false);
  });

  it('view-mode entry waits for the draft reload before importing the preview', async () => {
    let resolveEntry!: () => void;
    const entry = new Promise<void>((resolve) => { resolveEntry = resolve; });
    upsertAssistantProposal(proposal('flow-a'));
    const editor = fakeEditor('flow-a');
    (editor as { isEditing: boolean }).isEditing = false;
    editor.startDraftFromPublished = vi.fn(() => entry);
    renderHook(() => useFlowEditProposal(editor, 'flow-a'));

    await waitFor(() => expect(editor.startDraftFromPublished).toHaveBeenCalled());
    expect(editor.importFlowYaml).not.toHaveBeenCalled();
    await act(async () => {
      resolveEntry();
    });
    await waitFor(() => expect(editor.importFlowYaml).toHaveBeenCalledWith('nodes-flow-a'));
  });

  it("create screen decline restores the pre-proposal snapshot via a silent import", async () => {
    const p = proposal('new');
    upsertAssistantProposal(p);
    const editor = fakeEditor('');
    const { result } = renderHook(() => useFlowEditProposal(editor, 'create', true));
    await waitFor(() => expect(result.current.canAccept).toBe(true));

    act(() => {
      result.current.decline();
    });

    await waitFor(() => expect(decideSpy).toHaveBeenCalledWith(p.id, 'decline'));
    expect(editor.importFlowYaml).toHaveBeenCalledWith('pre-yaml', { silent: true });
    expect(result.current.open).toBe(false);
  });
});
