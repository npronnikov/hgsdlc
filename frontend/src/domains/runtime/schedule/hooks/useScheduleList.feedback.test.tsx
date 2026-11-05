/**
 * Фикстуры readable-validation-errors 9.5: персистентная обратная связь
 * сохранения расписания (structured + legacy), диалог не закрывается при отказе.
 */

import { act, renderHook, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';

import { ApiRequestError } from '@shared/index';
import { createSchedule } from '../api';
import { useScheduleList } from './useScheduleList';

vi.mock('@shared/index', async () => ({
  ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  message: { success: vi.fn(), error: vi.fn(), errorFrom: vi.fn(), info: vi.fn(), warning: vi.fn() },
}));
vi.mock('@shared/rbac/PermissionModal', () => ({
  usePermissionModal: () => ({ confirm: vi.fn() }),
}));
vi.mock('@shared/rbac/PermissionVisibility', () => ({
  usePermissionVisibility: () => true,
}));
vi.mock('../api', () => ({
  buildRepositoryLaunchPayload: vi.fn(),
  fetchProjects: vi.fn().mockResolvedValue([]),
  fetchFlows: vi.fn().mockResolvedValue([]),
  fetchRuntimeSettings: vi.fn().mockResolvedValue({ coding_agent: 'qwen' }),
  fetchScheduleGatePreflight: vi.fn().mockResolvedValue([]),
  listSchedules: vi.fn().mockResolvedValue([]),
  createSchedule: vi.fn(),
  updateSchedule: vi.fn(),
  pauseSchedule: vi.fn(),
  resumeSchedule: vi.fn(),
  triggerSchedule: vi.fn(),
  deleteSchedule: vi.fn(),
}));

function renderList(closeDialog = vi.fn()) {
  const form = {
    validateFields: vi.fn().mockResolvedValue({ project_id: 'p1', name: 'nightly' }),
    setFields: vi.fn(),
    getFieldInstance: vi.fn().mockReturnValue({}),
    setFieldValue: vi.fn(),
    getFieldValue: vi.fn(),
    setFieldsValue: vi.fn(),
  };
  const flow = { flow_id: 'f1', canonical_name: 'flow-a' } as never;
  const { result } = renderHook(() => useScheduleList({
    form: form as never,
    flowById: new Map([['f1', flow]]),
    flowIdByCanonicalName: new Map([['flow-a', 'f1']]),
    projectById: new Map([['p1', { id: 'p1', name: 'P1' } as never]]),
    selectedProjectId: 'p1',
    editingSchedule: null,
    selectedFlowId: 'f1',
    flowDetails: flow,
    repositoryAliasMapping: {},
    selectedFlowIsMultirepository: false,
    closeDialog,
    openEditDialog: vi.fn(),
    applyInitialProjectFields: vi.fn(),
  }));
  return { result, form, closeDialog };
}

beforeEach(() => {
  vi.clearAllMocks();
});

describe('useScheduleList save feedback', () => {
  it('records structured violations and keeps the dialog open', async () => {
    vi.mocked(createSchedule).mockRejectedValue(new ApiRequestError(
      'validation_error: Check the submitted values',
      'validation_error',
      [],
      400,
      [
        { code: 'invalid_format', location: 'body', path: '/cron', message: 'x' },
        { code: 'max_length', location: 'body', path: '/name', message: 'y', params: { max: 100, unit: 'characters' } },
      ],
    ));
    const { result, closeDialog } = renderList();
    await waitFor(() => expect(result.current.loading).toBe(false));

    await act(async () => {
      await result.current.submitSchedule();
    });

    expect(result.current.saveFeedback.summaryError).toBeTruthy();
    expect(result.current.saveFeedback.fieldErrors).toHaveProperty('cron');
    expect(result.current.saveFeedback.fieldErrors).toHaveProperty('name');
    // ложного успеха нет: диалог не закрыт
    expect(closeDialog).not.toHaveBeenCalled();
  });

  it('records an unknown legacy message verbatim', async () => {
    vi.mocked(createSchedule).mockRejectedValue(new ApiRequestError(
      'conflict: Schedule queue is full for this project',
      'conflict',
      ['Schedule queue is full for this project'],
      409,
    ));
    const { result, closeDialog } = renderList();
    await waitFor(() => expect(result.current.loading).toBe(false));

    await act(async () => {
      await result.current.submitSchedule();
    });

    expect(result.current.saveFeedback.summaryError).toBeTruthy();
    expect(closeDialog).not.toHaveBeenCalled();
  });

  it('clears feedback and closes the dialog on success', async () => {
    vi.mocked(createSchedule).mockResolvedValue({ id: 's1' } as never);
    const { result, closeDialog } = renderList();
    await waitFor(() => expect(result.current.loading).toBe(false));

    await act(async () => {
      await result.current.submitSchedule();
    });

    expect(result.current.saveFeedback.summaryError).toBeNull();
    expect(closeDialog).toHaveBeenCalled();
  });
});
