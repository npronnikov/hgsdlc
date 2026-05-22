/**
 * FlowDebuggerPage — URL-синхронизация выборов панели: клик по рану пишет ?runId=,
 * клик по версии пишет ?flowId=canonical@version (replace, прочие params сохраняются).
 * Авто-выбор первого рана при загрузке URL не трогает.
 */
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { act, render, screen, waitFor } from '@testing-library/react';
import type { JSX } from 'react';
import { MemoryRouter, useLocation } from 'react-router-dom';

vi.mock('../api/flowDebugApi', () => ({
  loadDebugRuns: vi.fn(),
  startDebugRun: vi.fn(),
  publishDraft: vi.fn(),
  applyVersionToDraft: vi.fn(),
}));

vi.mock('@domains/runtime/run-console', () => ({
  cancelRun: vi.fn(),
  retryRun: vi.fn(),
  recoverRun: vi.fn(),
}));

vi.mock('@domains/runtime/run-launch', () => ({
  fetchProjects: vi.fn(),
}));

vi.mock('@domains/runtime/flow-editor/api/flowApi', () => ({
  loadFlow: vi.fn(),
  fetchVersions: vi.fn(),
  fetchFlowVersion: vi.fn(),
}));

vi.mock('@domains/runtime/run-detail', () => ({
  useRunPolling: vi.fn(() => ({
    run: null,
    nodeExecutions: [],
    isActive: false,
    loading: false,
    error: null,
    refresh: vi.fn(),
  })),
}));

vi.mock('@app/shell', () => ({
  HeaderActionsPortal: ({ children }: { children: JSX.Element | JSX.Element[] }) => <>{children}</>,
  HeaderBreadcrumbChipsPortal: ({ children }: { children: JSX.Element | JSX.Element[] }) => <>{children}</>,
}));

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    useThemeMode: () => ({ isDark: false }),
    getMonacoThemeName: () => 'vs',
    useFullscreen: () => [false, vi.fn()],
    message: { ...actual.message, error: vi.fn(), warning: vi.fn(), success: vi.fn(), errorFrom: vi.fn() },
  };
});

vi.mock('./GraphCenterPanel', () => ({ GraphCenterPanel: () => <div>graph-center</div> }));
vi.mock('./ExecutionInfoPanel', () => ({ ExecutionInfoPanel: () => <div>info-panel</div> }));
vi.mock('./TimelineSidePanel', () => ({ TimelineSidePanel: () => <div>timeline</div> }));
vi.mock('./RunDraftModal', () => ({ RunDraftModal: () => <div>run-draft-modal</div> }));

import * as debugApi from '../api/flowDebugApi';
import * as flowApi from '@domains/runtime/flow-editor/api/flowApi';
import * as runLaunchApi from '@domains/runtime/run-launch';
import { TESTIDS } from '@shared/index';
import { FlowDebuggerPage } from './FlowDebuggerPage';

function LocationProbe({ captured }: { captured: { current: string | null } }): null {
  const location = useLocation();
  captured.current = location.search;
  return null;
}

function renderPage(initialEntry: string, captured: { current: string | null }): void {
  render(
    <MemoryRouter initialEntries={[initialEntry]}>
      <FlowDebuggerPage />
      <LocationProbe captured={captured} />
    </MemoryRouter>,
  );
}

function searchParam(captured: { current: string | null }, key: string): string | null {
  return new URLSearchParams(captured.current || '').get(key);
}

describe('FlowDebuggerPage — URL sync of panel selections', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(flowApi.loadFlow).mockResolvedValue({ canonical_name: 'my-flow@1.0' } as never);
    vi.mocked(flowApi.fetchVersions).mockResolvedValue([
      { version: '1.0', status: 'published', canonical_name: 'my-flow@1.0' },
      { version: '1.1', status: 'DRAFT', canonical_name: 'my-flow@1.1', publication_status: 'none' },
    ] as never);
    vi.mocked(flowApi.fetchFlowVersion).mockResolvedValue({ flow_yaml: '' } as never);
    vi.mocked(runLaunchApi.fetchProjects).mockResolvedValue([] as never);
    vi.mocked(debugApi.loadDebugRuns).mockResolvedValue([
      { run_id: 'run-1', status: 'completed' },
      { run_id: 'run-2', status: 'completed' },
    ] as never);
  });

  it('auto-select on load does not write runId to URL; explicit run click does, keeping other params', async () => {
    const captured: { current: string | null } = { current: null };
    renderPage('/flow-debug?flowId=my-flow&keep=1', captured);
    const rows = await waitFor(() => screen.getAllByTestId(TESTIDS.flowDebug.runsRow));
    expect(rows).toHaveLength(2);
    // авто-выбор первого рана — URL без runId
    expect(searchParam(captured, 'runId')).toBeNull();
    expect(searchParam(captured, 'keep')).toBe('1');

    act(() => { rows[1]!.click(); });
    await waitFor(() => expect(searchParam(captured, 'runId')).toBe('run-2'));
    expect(searchParam(captured, 'keep')).toBe('1');
    expect(searchParam(captured, 'flowId')).toBe('my-flow');
  });

  it('version click writes flowId as canonical name@version without reloading flow data', async () => {
    const captured: { current: string | null } = { current: null };
    renderPage('/flow-debug?flowId=my-flow', captured);
    await waitFor(() => screen.getAllByTestId(TESTIDS.flowDebug.runsRow));

    const versionItems = document.querySelectorAll<HTMLElement>('.ant-list-item');
    // вторая строка — драфт 1.1 (клик без confirm-модалки)
    act(() => { versionItems[1]!.click(); });
    await waitFor(() => expect(searchParam(captured, 'flowId')).toBe('my-flow@1.1'));
    expect(flowApi.loadFlow).toHaveBeenCalledTimes(1);
    expect(flowApi.fetchVersions).toHaveBeenCalledTimes(1);
  });

  it('mounts with ?runId= preselected from URL', async () => {
    const captured: { current: string | null } = { current: null };
    renderPage('/flow-debug?flowId=my-flow&runId=run-2', captured);
    const rows = await waitFor(() => screen.getAllByTestId(TESTIDS.flowDebug.runsRow));
    expect(rows[1]!.className).toContain('debugger-run-item--selected');
    expect(searchParam(captured, 'runId')).toBe('run-2');
  });
});
