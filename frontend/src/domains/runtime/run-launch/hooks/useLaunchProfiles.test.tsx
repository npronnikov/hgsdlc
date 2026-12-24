/**
 * Состояния кросс-проектного поиска конфигураций: регрессия на «тихую» ошибку
 * (сбой запроса прятался под пустым списком) и на устаревший ответ, который
 * успевает прийти в окне дебаунса нового ввода.
 */

import { act, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { fetchProjectLaunchProfiles, fetchAccessibleLaunchProfiles, searchLaunchProfiles } from '../api/launchProfilesApi';
import { useLaunchProfileSearch } from './useLaunchProfiles';
import type { ProjectLaunchProfile } from '../model/launchProfileTypes';

vi.mock('../api/launchProfilesApi', async () => {
  const actual = await vi.importActual<typeof import('../api/launchProfilesApi')>('../api/launchProfilesApi');
  return { ...actual, fetchProjectLaunchProfiles: vi.fn(), searchLaunchProfiles: vi.fn(), fetchAccessibleLaunchProfiles: vi.fn() };
});

const searchMock = vi.mocked(searchLaunchProfiles);
const listMock = vi.mocked(fetchAccessibleLaunchProfiles);

function renderOpenSearch() {
  const hook = renderHook(() => useLaunchProfileSearch());
  act(() => hook.result.current.setOpen(true));
  return hook;
}

const DEBOUNCE_MS = 250;

function profile(overrides: Partial<ProjectLaunchProfile> = {}): ProjectLaunchProfile {
  return {
    id: 'p1',
    project_id: 'proj-1',
    project_name: 'Trio Project',
    name: 'Ночная сборка',
    flow_canonical_name: 'payments@1.0',
    flow_repository_alias: null,
    publish_mode: 'pr',
    gate_mode: 'require_all_gates',
    external_gate_bindings: {},
    flow_status: 'ok',
    repository_alias_status: 'unset',
    bindings_health: [],
    created_by: 'tester',
    created_at: '2026-10-20T10:00:00Z',
    updated_at: '2026-10-20T10:00:00Z',
    resource_version: 0,
    shared_with_product_owner: false,
    product_owner_repository_alias: null,
    ...overrides,
  };
}

interface Deferred<T> {
  promise: Promise<T>;
  resolve: (value: T) => void;
  reject: (reason: unknown) => void;
}

function deferred<T>(): Deferred<T> {
  let resolve!: (value: T) => void;
  let reject!: (reason: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

/** Промисы живут вне фейковых таймеров — их прокручиваем отдельным микрозадачем. */
async function flushMicrotasks(): Promise<void> {
  await act(async () => {
    await Promise.resolve();
  });
}

async function advanceDebounce(): Promise<void> {
  await act(async () => {
    vi.advanceTimersByTime(DEBOUNCE_MS);
    await Promise.resolve();
  });
}

describe('useLaunchProfileSearch', () => {
  beforeEach(() => {
    // только таймеры: подмена nextTick/queueMicrotask ломает прокрутку промисов в act
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'Date'] });
    searchMock.mockReset();
    listMock.mockReset().mockResolvedValue([]);
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('retries a failed project list on new input and then filters locally', async () => {
    const fetch = vi.mocked(fetchProjectLaunchProfiles).mockReset()
      .mockRejectedValueOnce(new Error('offline')).mockResolvedValueOnce([profile()]);
    const { result } = renderHook(() => useLaunchProfileSearch('proj-1'));
    act(() => result.current.setOpen(true));
    await flushMicrotasks();
    expect(result.current.status).toBe('error');
    act(() => result.current.setSearchText('ночн'));
    await flushMicrotasks();
    expect(result.current.results).toEqual([profile()]);
    act(() => result.current.setSearchText('other'));
    expect(result.current.results).toEqual([]);
    expect(fetch).toHaveBeenCalledTimes(2);
    expect(fetch).toHaveBeenLastCalledWith('proj-1');
  });

  it('starts idle without any request', () => {
    const { result } = renderHook(() => useLaunchProfileSearch());

    expect(result.current.status).toBe('idle');
    expect(result.current.searching).toBe(false);
    expect(result.current.results).toEqual([]);
    expect(searchMock).not.toHaveBeenCalled();
  });

  it('requests once the debounce expires and settles on success', async () => {
    const request = deferred<ProjectLaunchProfile[]>();
    searchMock.mockReturnValue(request.promise);
    const { result } = renderOpenSearch();

    act(() => result.current.setSearchText('ночн'));
    expect(result.current.status).toBe('loading');
    expect(result.current.searching).toBe(true);
    expect(searchMock).not.toHaveBeenCalled();

    await advanceDebounce();
    expect(searchMock).toHaveBeenCalledTimes(1);
    expect(searchMock).toHaveBeenCalledWith('ночн');
    expect(result.current.status).toBe('loading');

    request.resolve([profile()]);
    await flushMicrotasks();
    expect(result.current.status).toBe('success');
    expect(result.current.searching).toBe(false);
    expect(result.current.results.map((item) => item.id)).toEqual(['p1']);
  });

  it('keeps a successful empty result distinct from a failure', async () => {
    const request = deferred<ProjectLaunchProfile[]>();
    searchMock.mockReturnValue(request.promise);
    const { result } = renderOpenSearch();

    act(() => result.current.setSearchText('нет-такого'));
    await advanceDebounce();
    request.resolve([]);
    await flushMicrotasks();

    expect(result.current.status).toBe('success');
    expect(result.current.results).toEqual([]);
    expect(result.current.searching).toBe(false);
  });

  it('exposes a failed request as an error, not as an empty result', async () => {
    const request = deferred<ProjectLaunchProfile[]>();
    searchMock.mockReturnValue(request.promise);
    const { result } = renderOpenSearch();

    act(() => result.current.setSearchText('ночн'));
    await advanceDebounce();
    request.reject(new Error('network down'));
    await flushMicrotasks();

    expect(result.current.status).toBe('error');
    expect(result.current.results).toEqual([]);
    expect(result.current.searching).toBe(false);
  });

  it('loads the unfiltered list for blank input while open', async () => {
    const { result } = renderOpenSearch();

    act(() => result.current.setSearchText('   '));
    await advanceDebounce();

    expect(searchMock).not.toHaveBeenCalled();
    expect(result.current.status).toBe('success');
    expect(result.current.searching).toBe(false);
    expect(result.current.results).toEqual([]);
  });

  it('reloads the unfiltered list when the filter is cleared', async () => {
    const request = deferred<ProjectLaunchProfile[]>();
    searchMock.mockReturnValue(request.promise);
    const { result } = renderOpenSearch();

    act(() => result.current.setSearchText('ночн'));
    await advanceDebounce();
    request.resolve([profile()]);
    await flushMicrotasks();
    expect(result.current.results).toHaveLength(1);

    act(() => result.current.setSearchText(''));
    await flushMicrotasks();
    expect(result.current.results).toEqual([]);
    expect(result.current.status).toBe('success');
    expect(result.current.searching).toBe(false);
    expect(searchMock).toHaveBeenCalledTimes(1);
  });

  it('drops a pending request when the field is cleared', async () => {
    const pending = deferred<ProjectLaunchProfile[]>();
    searchMock.mockReturnValue(pending.promise);
    const { result } = renderOpenSearch();

    act(() => result.current.setSearchText('ночн'));
    await advanceDebounce();
    act(() => result.current.setSearchText(''));
    await flushMicrotasks();
    expect(result.current.status).toBe('success');
    expect(result.current.searching).toBe(false);

    pending.resolve([profile()]);
    await flushMicrotasks();
    expect(result.current.results).toEqual([]);
    expect(result.current.status).toBe('success');
  });

  it('drops the previous error as soon as the text changes', async () => {
    const failed = deferred<ProjectLaunchProfile[]>();
    const retried = deferred<ProjectLaunchProfile[]>();
    searchMock.mockReturnValueOnce(failed.promise).mockReturnValueOnce(retried.promise);
    const { result } = renderOpenSearch();

    act(() => result.current.setSearchText('ночн'));
    await advanceDebounce();
    failed.reject(new Error('network down'));
    await flushMicrotasks();
    expect(result.current.status).toBe('error');

    act(() => result.current.setSearchText('ночная'));
    expect(result.current.status).toBe('loading');
    expect(result.current.searching).toBe(true);

    await advanceDebounce();
    retried.resolve([profile({ id: 'p2' })]);
    await flushMicrotasks();
    expect(result.current.status).toBe('success');
    expect(result.current.results.map((item) => item.id)).toEqual(['p2']);
  });

  it('ignores a stale success that lands inside the new debounce window', async () => {
    const stale = deferred<ProjectLaunchProfile[]>();
    const current = deferred<ProjectLaunchProfile[]>();
    searchMock.mockReturnValueOnce(stale.promise).mockReturnValueOnce(current.promise);
    const { result } = renderOpenSearch();

    act(() => result.current.setSearchText('а'));
    await advanceDebounce();
    act(() => result.current.setSearchText('аб'));
    expect(result.current.results).toEqual([]);

    stale.resolve([profile({ id: 'stale' })]);
    await flushMicrotasks();
    // устаревший ответ не подменяет пустой результат нового ввода
    expect(result.current.results).toEqual([]);
    expect(result.current.status).toBe('loading');
    expect(result.current.searching).toBe(true);

    await advanceDebounce();
    current.resolve([profile({ id: 'current' })]);
    await flushMicrotasks();
    expect(result.current.results.map((item) => item.id)).toEqual(['current']);
    expect(result.current.status).toBe('success');
  });

  it('ignores a stale failure that lands inside the new debounce window', async () => {
    const stale = deferred<ProjectLaunchProfile[]>();
    const current = deferred<ProjectLaunchProfile[]>();
    searchMock.mockReturnValueOnce(stale.promise).mockReturnValueOnce(current.promise);
    const { result } = renderOpenSearch();

    act(() => result.current.setSearchText('а'));
    await advanceDebounce();
    act(() => result.current.setSearchText('аб'));
    stale.reject(new Error('network down'));
    await flushMicrotasks();

    // новый ввод не должен унаследовать ни ошибку, ни снятый флаг загрузки
    expect(result.current.searching).toBe(true);
    expect(result.current.results).toEqual([]);
    expect(result.current.status).toBe('loading');

    await advanceDebounce();
    current.resolve([profile({ id: 'current' })]);
    await flushMicrotasks();
    expect(result.current.status).toBe('success');
    expect(result.current.results.map((item) => item.id)).toEqual(['current']);
  });

  it('ignores responses that arrive after unmount', async () => {
    const errorSpy = vi.spyOn(console, 'error').mockImplementation(() => {});
    const pending = deferred<ProjectLaunchProfile[]>();
    searchMock.mockReturnValue(pending.promise);
    const { result, unmount } = renderOpenSearch();

    act(() => result.current.setSearchText('ночн'));
    await advanceDebounce();
    unmount();

    pending.resolve([profile()]);
    await flushMicrotasks();
    expect(errorSpy).not.toHaveBeenCalled();
    errorSpy.mockRestore();
  });

  it('ignores failures that arrive after unmount', async () => {
    const errorSpy = vi.spyOn(console, 'error').mockImplementation(() => {});
    const pending = deferred<ProjectLaunchProfile[]>();
    searchMock.mockReturnValue(pending.promise);
    const { result, unmount } = renderOpenSearch();

    act(() => result.current.setSearchText('ночн'));
    await advanceDebounce();
    unmount();

    pending.reject(new Error('network down'));
    await flushMicrotasks();
    expect(errorSpy).not.toHaveBeenCalled();
    errorSpy.mockRestore();
  });
  it('refreshes the list on every opening without a search request', async () => {
    listMock.mockResolvedValueOnce([profile()]).mockResolvedValueOnce([profile({ id: 'p2' })]);
    const { result } = renderOpenSearch();
    expect(listMock).toHaveBeenCalledTimes(1);
    await flushMicrotasks();
    expect(result.current.results.map(item => item.id)).toEqual(['p1']);

    act(() => result.current.setOpen(false));
    expect(result.current.status).toBe('idle');
    act(() => result.current.setOpen(true));
    await flushMicrotasks();

    expect(listMock).toHaveBeenCalledTimes(2);
    expect(searchMock).not.toHaveBeenCalled();
    expect(result.current.results.map(item => item.id)).toEqual(['p2']);
  });

  it('ignores a dropdown response arriving after a filter request', async () => {
    const initial = deferred<ProjectLaunchProfile[]>();
    listMock.mockReturnValue(initial.promise);
    searchMock.mockResolvedValue([profile({ id: 'filtered' })]);
    const { result } = renderOpenSearch();
    act(() => result.current.setSearchText('ночная'));
    await advanceDebounce();
    initial.resolve([profile({ id: 'unfiltered' })]);
    await flushMicrotasks();
    expect(result.current.results.map(item => item.id)).toEqual(['filtered']);
  });

  it('ignores a response after closing the dropdown', async () => {
    const initial = deferred<ProjectLaunchProfile[]>();
    listMock.mockReturnValue(initial.promise);
    const { result } = renderOpenSearch();
    act(() => result.current.setOpen(false));
    initial.resolve([profile()]);
    await flushMicrotasks();
    expect(result.current.results).toEqual([]);
    expect(result.current.status).toBe('idle');
  });
});

it('filters all project configurations locally and rejects stale scopes', async () => {
  const projectList = vi.mocked(fetchProjectLaunchProfiles).mockReset();
  const profiles = Array.from({ length: 25 }, (_, i) => profile({ id: String(i), name: 'Profile ' + i }));
  projectList.mockResolvedValueOnce(profiles);
  const { result, rerender } = renderHook((project: string) => useLaunchProfileSearch(project), { initialProps: 'a' });
  expect(projectList).not.toHaveBeenCalled();
  await act(async () => result.current.setOpen(true));
  expect(projectList).toHaveBeenCalledWith('a');
  act(() => result.current.setSearchText('  PROFILE 24 '));
  expect(result.current.results).toEqual([profiles[24]]);
  act(() => result.current.setSearchText(''));
  expect(result.current.results).toHaveLength(25);
  expect(projectList).toHaveBeenCalledTimes(1);
  let resolve!: (value: ProjectLaunchProfile[]) => void;
  projectList.mockReturnValueOnce(new Promise(done => { resolve = done; }));
  rerender('b');
  expect(result.current.open).toBe(false);
  act(() => result.current.setOpen(true));
  rerender('c');
  projectList.mockResolvedValueOnce([]);
  await act(async () => result.current.setOpen(true));
  await act(async () => resolve(profiles));
  expect(result.current.results).toEqual([]);
  expect(result.current.emptyProject).toBe(true);
});
