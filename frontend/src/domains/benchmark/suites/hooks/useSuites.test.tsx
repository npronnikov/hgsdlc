/**
 * useSuites (реестр): ручная перезагрузка, инвалидированная 10-секундным
 * poll-тиком, всё равно гасит loading (находка #19 — иначе ant-spin-blur
 * навсегда блокирует клики по строкам); reload сообщает boolean для тоста (#20).
 */

import { act, renderHook, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { message } from '@shared/index';
import { listBenchProjects, listSuites } from '../api/suitesApi';
import type { BenchProject, SuiteRow } from '../model/types';
import { useSuites } from './useSuites';

vi.mock('react-i18next', async () => {
  const { resolveRu } = await import('../ui/wizard/wizardTestI18n');
  return { useTranslation: () => ({ t: resolveRu }) };
});

vi.mock('@shared/index', () => ({
  message: { success: vi.fn(), errorFrom: vi.fn(), info: vi.fn() },
}));

vi.mock('../api/suitesApi', () => ({
  listSuites: vi.fn(),
  listBenchProjects: vi.fn(),
}));

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((res) => {
    resolve = res;
  });
  return { promise, resolve };
}

function row(): SuiteRow {
  return {
    id: 's1',
    name: 'n',
    status: 'completed',
    shape: { variants: 1, tasks: 1 },
    doneCount: 1,
    byCand: [1],
    avgByCand: [null],
    nReady: [0],
    verdict: null,
    project: null,
    gates: 'auto_approve',
    judgeFlow: 'j',
    author: 'a',
    createdAt: '2026-09-11T00:00:00Z',
  };
}

const PROJECTS: BenchProject[] = [];

describe('useSuites', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('перезагрузка, проигравшая инвалидацией poll-тика, гасит loading', async () => {
    const initialRows = deferred<SuiteRow[]>();
    const manualRows = deferred<SuiteRow[]>();
    const pollRows = deferred<SuiteRow[]>();
    const initialProjects = deferred<BenchProject[]>();
    const manualProjects = deferred<BenchProject[]>();
    vi.mocked(listSuites)
      .mockImplementationOnce(() => initialRows.promise)
      .mockImplementationOnce(() => manualRows.promise)
      .mockImplementationOnce(() => pollRows.promise);
    vi.mocked(listBenchProjects)
      .mockImplementationOnce(() => initialProjects.promise)
      .mockImplementationOnce(() => manualProjects.promise);

    const { result } = renderHook(() => useSuites());
    await act(async () => {
      initialRows.resolve([row()]);
      initialProjects.resolve(PROJECTS);
    });
    expect(result.current.loading).toBe(false);

    let manualCall!: Promise<boolean>;
    let pollCall!: Promise<boolean>;
    act(() => {
      manualCall = result.current.reload();
      pollCall = result.current.reload({ silent: true });
    });
    expect(result.current.loading).toBe(true);

    await act(async () => {
      manualRows.resolve([row()]);
      manualProjects.resolve(PROJECTS);
    });
    expect(result.current.loading).toBe(false);

    await act(async () => {
      pollRows.resolve([row()]);
      await Promise.all([manualCall, pollCall]);
    });
    expect(result.current.suites).toHaveLength(1);
  });

  it('reload сообщает результат: true при успехе, false при ошибке', async () => {
    vi.mocked(listSuites).mockResolvedValue([row()]);
    vi.mocked(listBenchProjects).mockResolvedValue(PROJECTS);
    const { result } = renderHook(() => useSuites());
    await waitFor(() => expect(result.current.suites).toHaveLength(1));

    vi.mocked(listSuites).mockRejectedValueOnce(new Error('boom'));
    await act(async () => {
      await expect(result.current.reload()).resolves.toBe(false);
    });
    expect(result.current.loadFailed).toBe(true);
    expect(vi.mocked(message.errorFrom)).toHaveBeenCalled();

    await act(async () => {
      await expect(result.current.reload()).resolves.toBe(true);
    });
  });
});
