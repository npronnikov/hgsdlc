/**
 * Фикстуры readable-validation-errors 11.5 (O03): frontend различает
 * completed / completed_with_errors / failed отчёт индексации, показывает
 * per-task причины и сохраняет введённый каталог при top-level отказе.
 */

import { renderHook, waitFor, act } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { message } from '@shared/index';
import { getProjectTasksDir, updateProjectTasksDir } from '../../suites/api/suitesApi';
import { useTasksDir } from './useTasksDir';

vi.mock('@shared/index', async () => ({
  ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  message: { success: vi.fn(), error: vi.fn(), errorFrom: vi.fn(), warning: vi.fn(), info: vi.fn() },
}));
vi.mock('../../suites/api/suitesApi', () => ({
  getProjectTasksDir: vi.fn(),
  updateProjectTasksDir: vi.fn(),
}));

async function renderWithDir(dir: string) {
  vi.mocked(getProjectTasksDir).mockResolvedValue({ benchTasksDir: null });
  const { result } = renderHook(() => useTasksDir('p1'));
  await waitFor(() => expect(getProjectTasksDir).toHaveBeenCalled());
  act(() => result.current.setValue(dir));
  return result;
}

beforeEach(() => {
  vi.clearAllMocks();
});

describe('useTasksDir index report', () => {
  it('completed_with_errors: warning toast and per-task reasons in report state', async () => {
    vi.mocked(updateProjectTasksDir).mockResolvedValue({
      benchTasksDir: '/srv/tasks',
      indexReport: {
        status: 'completed_with_errors',
        scanned: 2,
        indexed: 1,
        skipped: 1,
        errors: [{ taskKey: 'broken-yaml', code: 'invalid_format', message: 'task.yaml is not valid' }],
      },
    });
    const result = await renderWithDir('/srv/tasks');

    await act(async () => {
      await result.current.save();
    });

    expect(message.success).not.toHaveBeenCalled();
    expect(message.warning).toHaveBeenCalledWith('Indexed 1 task(s), skipped 1 due to errors');
    expect(result.current.report?.errors?.[0]).toMatchObject({
      taskKey: 'broken-yaml',
      message: 'task.yaml is not valid',
    });
  });

  it('failed report: error toast, never a success claim', async () => {
    vi.mocked(updateProjectTasksDir).mockResolvedValue({
      benchTasksDir: '/srv/tasks',
      indexReport: {
        status: 'failed',
        scanned: 1,
        indexed: 0,
        skipped: 1,
        errors: [{ taskKey: 'only-task', code: 'required', message: 'reference/ must contain at least one file' }],
      },
    });
    const result = await renderWithDir('/srv/tasks');

    await act(async () => {
      await result.current.save();
    });

    expect(message.success).not.toHaveBeenCalled();
    expect(message.error).toHaveBeenCalledWith('No tasks were indexed (1 invalid task)');
  });

  it('completed report and legacy 204 both report success', async () => {
    vi.mocked(updateProjectTasksDir).mockResolvedValue({
      benchTasksDir: '/srv/tasks',
      indexReport: { status: 'completed', scanned: 3, indexed: 3, skipped: 0, errors: [] },
    });
    const result = await renderWithDir('/srv/tasks');
    await act(async () => {
      await result.current.save();
    });
    expect(message.success).toHaveBeenCalledWith('Tasks directory saved — tasks are being re-indexed');
    expect(result.current.report?.status).toBe('completed');

    vi.mocked(updateProjectTasksDir).mockResolvedValue(null);
    await act(async () => {
      await result.current.save();
    });
    expect(message.success).toHaveBeenCalledTimes(2);
    expect(message.error).not.toHaveBeenCalled();
  });

  it('top-level failure keeps the typed directory in the field', async () => {
    vi.mocked(updateProjectTasksDir).mockRejectedValue(new Error('bench tasks directory not found'));
    const result = await renderWithDir('/srv/typo');

    await act(async () => {
      await result.current.save();
    });

    expect(message.errorFrom).toHaveBeenCalled();
    expect(result.current.value).toBe('/srv/typo');
    expect(result.current.report).toBeNull();
  });
});
