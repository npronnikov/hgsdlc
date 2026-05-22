/**
 * Тест-пин контракта save-body (план 0.4): POST /flows/:id/save из DraftYamlEditor
 * обязан нести метаданные загруженной версии + base_version + resource_version —
 * иначе FlowService.save молча зануляет метаданные, а major-draft ловит 409.
 *
 * Мокается транспорт (debug api, editor flow api); @shared/index-зависимости — стабы.
 */
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { renderHook, act, waitFor } from '@testing-library/react';

vi.mock('../api/flowDebugApi', () => ({
  saveFlow: vi.fn(),
}));

vi.mock('@domains/runtime/flow-editor/api/flowApi', async () => {
  const actual = await vi.importActual<typeof import('@domains/runtime/flow-editor/api/flowApi')>('@domains/runtime/flow-editor/api/flowApi');
  return {
    fetchFlowVersion: vi.fn(),
    buildDraftSaveBody: actual.buildDraftSaveBody,
  };
});

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    message: { error: vi.fn(), warning: vi.fn(), success: vi.fn(), errorFrom: vi.fn() },
  };
});

import * as debugApi from '../api/flowDebugApi';
import * as flowApi from '@domains/runtime/flow-editor/api/flowApi';
import { useDraftYaml } from './useDraftYaml';
import type { FlowApiResponse } from '@domains/runtime/flow-editor/api/flowApi';

const versionResponse: FlowApiResponse = {
  flow_id: 'flow-1',
  flow_yaml: 'initial: yaml',
  coding_agent: 'claude',
  team_code: 'team-a',
  platform_code: 'hgsdlc',
  tags: ['infra'],
  flow_kind: 'build',
  risk_level: 'low',
  scope: 'team',
  lifecycle_status: 'draft',
  forked_from: 'flow-0@1.0',
  source_ref: 'main',
  source_path: 'flows/my-flow.yaml',
  version: '1.1',
  resource_version: 3,
};

describe('useDraftYaml — save-body contract', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(flowApi.fetchFlowVersion).mockResolvedValue(versionResponse);
    vi.mocked(debugApi.saveFlow).mockResolvedValue(versionResponse);
  });

  it('save sends version metadata + base_version + resource_version in the POST body', async () => {
    const { result } = renderHook(() => useDraftYaml({
      baseFlowId: 'flow-1',
      draftVersion: { version: '1.1' },
    }));
    await waitFor(() => expect(result.current.loading).toBe(false));

    await act(async () => { await result.current.save(); });

    expect(debugApi.saveFlow).toHaveBeenCalledTimes(1);
    const [flowId, body] = vi.mocked(debugApi.saveFlow).mock.calls[0] ?? [];
    expect(flowId).toBe('flow-1');
    expect(body).toMatchObject({
      flow_id: 'flow-1',
      flow_yaml: 'initial: yaml',
      team_code: 'team-a',
      tags: ['infra'],
      risk_level: 'low',
      forked_from: 'flow-0@1.0',
      source_ref: 'main',
      source_path: 'flows/my-flow.yaml',
      base_version: '1.1',
      resource_version: 3,
      publish: false,
    });
  });

  it('second consecutive save posts the resource_version returned by the first save', async () => {
    vi.mocked(debugApi.saveFlow)
      .mockResolvedValueOnce({ ...versionResponse, resource_version: 4 })
      .mockResolvedValueOnce({ ...versionResponse, resource_version: 5 });
    const { result } = renderHook(() => useDraftYaml({
      baseFlowId: 'flow-1',
      draftVersion: { version: '1.1' },
    }));
    await waitFor(() => expect(result.current.loading).toBe(false));

    act(() => result.current.setYaml('edit-1'));
    await act(async () => { await result.current.save(); });
    act(() => result.current.setYaml('edit-2'));
    await act(async () => { await result.current.save(); });

    expect(debugApi.saveFlow).toHaveBeenCalledTimes(2);
    expect(vi.mocked(debugApi.saveFlow).mock.calls[0]?.[1]).toMatchObject({
      resource_version: 3,
      flow_yaml: 'edit-1',
    });
    expect(vi.mocked(debugApi.saveFlow).mock.calls[1]?.[1]).toMatchObject({
      resource_version: 4,
      flow_yaml: 'edit-2',
    });
  });

  it('save sends the edited yaml after setYaml', async () => {
    const { result } = renderHook(() => useDraftYaml({
      baseFlowId: 'flow-1',
      draftVersion: { version: '1.1' },
    }));
    await waitFor(() => expect(result.current.loading).toBe(false));

    act(() => result.current.setYaml('edited: yaml'));
    await act(async () => { await result.current.save(); });

    expect(vi.mocked(debugApi.saveFlow).mock.calls[0]?.[1]).toMatchObject({
      flow_yaml: 'edited: yaml',
    });
  });

  it('dirty-flag lifecycle: false after load, true on edit, false after save', async () => {
    const onDirtyChange = vi.fn();
    const { result } = renderHook(() => useDraftYaml({
      baseFlowId: 'flow-1',
      draftVersion: { version: '1.1' },
      onDirtyChange,
    }));
    await waitFor(() => expect(result.current.loading).toBe(false));
    await waitFor(() => expect(onDirtyChange).toHaveBeenLastCalledWith(false));

    act(() => result.current.setYaml('edited: yaml'));
    await waitFor(() => expect(onDirtyChange).toHaveBeenLastCalledWith(true));

    await act(async () => { await result.current.save(); });
    await waitFor(() => expect(onDirtyChange).toHaveBeenLastCalledWith(false));
  });

  it('failed save keeps the draft dirty', async () => {
    vi.mocked(debugApi.saveFlow).mockRejectedValueOnce(new Error('network down'));
    const onDirtyChange = vi.fn();
    const { result } = renderHook(() => useDraftYaml({
      baseFlowId: 'flow-1',
      draftVersion: { version: '1.1' },
      onDirtyChange,
    }));
    await waitFor(() => expect(result.current.loading).toBe(false));

    act(() => result.current.setYaml('edited: yaml'));
    await waitFor(() => expect(onDirtyChange).toHaveBeenLastCalledWith(true));

    await act(async () => { await result.current.save(); });
    expect(onDirtyChange).toHaveBeenLastCalledWith(true);
  });
});
