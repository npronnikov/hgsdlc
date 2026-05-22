/**
 * useSuite: перезагрузка, инвалидированная параллельным silent-тиком (или
 * cancel), всё равно гасит loading (находка #18 — seq-гард защищает только
 * данные); reload сообщает результат boolean для тоста «Обновлено» (#20).
 */

import { act, renderHook, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { message } from '@shared/index';
import { getSuite } from '../api/suitesApi';
import type { SuiteDetails } from '../model/types';
import { useSuite } from './useSuite';

vi.mock('react-i18next', async () => {
  const { resolveRu } = await import('../ui/wizard/wizardTestI18n');
  return { useTranslation: () => ({ t: resolveRu }) };
});

vi.mock('@shared/index', () => ({
  message: { success: vi.fn(), errorFrom: vi.fn(), info: vi.fn() },
}));

vi.mock('../api/suitesApi', () => ({
  getSuite: vi.fn(),
  cancelSuite: vi.fn(),
  exportSuite: vi.fn(),
  overrideCellMetric: vi.fn(),
  rerunCell: vi.fn(),
  rerunCellJudge: vi.fn(),
}));

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((res) => {
    resolve = res;
  });
  return { promise, resolve };
}

function suite(): SuiteDetails {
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
    variants: [],
    tasks: [],
    cells: [],
  };
}

describe('useSuite', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('перезагрузка, проигравшая инвалидацией silent-тика, гасит loading', async () => {
    const initial = deferred<SuiteDetails>();
    const manual = deferred<SuiteDetails>();
    const poll = deferred<SuiteDetails>();
    vi.mocked(getSuite)
      .mockImplementationOnce(() => initial.promise)
      .mockImplementationOnce(() => manual.promise)
      .mockImplementationOnce(() => poll.promise);

    const { result } = renderHook(() => useSuite('s1'));
    await act(async () => {
      initial.resolve(suite());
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
      manual.resolve(suite());
    });
    expect(result.current.loading).toBe(false);

    await act(async () => {
      poll.resolve(suite());
      await Promise.all([manualCall, pollCall]);
    });
    expect(result.current.suite?.id).toBe('s1');
  });

  it('reload сообщает результат: true при успехе, false при ошибке', async () => {
    vi.mocked(getSuite).mockResolvedValue(suite());
    const { result } = renderHook(() => useSuite('s1'));
    await waitFor(() => expect(result.current.suite).not.toBeNull());

    vi.mocked(getSuite).mockRejectedValueOnce(Object.assign(new Error('boom'), { status: 500 }));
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
