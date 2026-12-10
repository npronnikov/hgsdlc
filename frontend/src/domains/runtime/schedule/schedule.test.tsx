// Слитный сьют: 2 исходных файлов (рецепт merge-suites v2 + канонический мок-харнесс).

import { describe, expect, it, vi, beforeEach } from 'vitest';
import { apiRequest, message } from '@shared/index';
import { buildRepositoryLaunchPayload } from '@domains/project/pipeline';
import { createSchedule, updateSchedule, type CreateScheduleArgs, deleteSchedule, fetchScheduleGatePreflight } from './api/schedulesApi';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { ConfigProvider, Form } from 'antd';
import { PermissionModalProvider } from '@shared/rbac/PermissionModal';
import { PermissionVisibilityContext } from '@shared/rbac/PermissionVisibility';
import type { ScheduleRecord } from './model';
import { useScheduleList } from './hooks/useScheduleList';

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    apiRequest: vi.fn(),
    withIdempotencyKey: vi.fn(() => ({ 'Idempotency-Key': 'test-key' })),
  };
});
vi.mock('@domains/project/pipeline', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@domains/project/pipeline')>();
  return { ...actual, buildRepositoryLaunchPayload: vi.fn() };
});
vi.mock('@domains/runtime/run-launch', () => ({
  fetchProjects: vi.fn(),
  fetchFlows: vi.fn(),
  fetchFlowDetails: vi.fn(),
  fetchRuntimeSettings: vi.fn(),
}));
vi.mock('./api/schedulesApi', async () => ({
  ...await vi.importActual<typeof import('./api/schedulesApi')>('./api/schedulesApi'),
  deleteSchedule: vi.fn().mockResolvedValue(undefined), fetchProjects: vi.fn().mockResolvedValue([]),
  fetchFlows: vi.fn().mockResolvedValue([]), fetchRuntimeSettings: vi.fn().mockResolvedValue({}), listSchedules: vi.fn().mockResolvedValue([]),
  fetchScheduleGatePreflight: vi.fn(),
}));

describe('schedulesApi.test', () => {
/**
 * Пины body-контракта POST/PATCH /run-schedules (buildScheduleBody):
 *   - ai_session_mode зашит 'isolated_attempt_sessions';
 *   - work_branch тримится (пустой — не попадает), debug_mode приводится к boolean;
 *   - env фильтруется buildEnvObject (пустые ключи/значения выбрасываются);
 *   - repository-payload из project-домена мержится, branch-оверрайды фильтруются
 *     по выбранным alias'ам.
 */









const requestMock = vi.mocked(apiRequest);
const repositoryPayloadMock = vi.mocked(buildRepositoryLaunchPayload);

function args(overrides: Record<string, unknown> = {}): CreateScheduleArgs {
  return {
    values: {
      project_id: 'p1',
      target_branch: 'main',
      flow_canonical_name: 'flow@0.1',
      feature_request: 'do it',
      publish_mode: 'pr',
      gate_mode: 'require_all_gates',
      work_branch: '  feat/x  ',
      env: { A: ' 1 ', B: '' },
      debug_mode: true,
      cron_expr: '*/5 * * * *',
      timezone: 'UTC',
      overlap_strategy: 'skip',
      repository_aliases: ['backend'],
      flow_repository_alias: 'backend',
      repository_alias_mapping: {},
      repository_branch_overrides: { backend: 'feat/b', legacy: 'feat/l' },
      ...overrides,
    },
    flowDetails: null,
    project: null,
    repositoryAliasMapping: {},
  };
}

function lastBody(): Record<string, unknown> {
  const init = requestMock.mock.calls[requestMock.mock.calls.length - 1]?.[1];
  return JSON.parse(String(init?.body)) as Record<string, unknown>;
}

describe('buildScheduleBody (via createSchedule)', () => {
  beforeEach(() => {
    requestMock.mockResolvedValue({} as never);
    repositoryPayloadMock.mockReturnValue({ repository_aliases: ['backend'] });
  });

  it('assembles the launch body contract', async () => {
    await createSchedule(args({ external_gate_bindings: { gate: 'jenkins@pinned' } }));

    expect(requestMock).toHaveBeenCalledWith('/run-schedules', {
      method: 'POST',
      headers: { 'Idempotency-Key': 'test-key' },
      body: expect.any(String),
    });
    const body = lastBody();
    expect(body.ai_session_mode).toBe('isolated_attempt_sessions');
    expect(body).not.toHaveProperty('pr_commit_strategy');
    expect(body.work_branch).toBe('feat/x');
    expect(body.debug_mode).toBe(true);
    expect(body.env).toEqual({ A: ' 1 ', B: '' });
    expect(body.repository_aliases).toEqual(['backend']);
    expect(body.flow_repository_alias).toBeUndefined();
    expect(body.repository_branch_overrides).toEqual({ backend: 'feat/b' });
    expect(body.external_gate_bindings).toEqual({ gate: 'jenkins@pinned' });
  });

  it('drops empty work_branch when publish_mode is not pr', async () => {
    await createSchedule(args({ publish_mode: 'none', work_branch: '   ' }));

    const body = lastBody();
    expect(body.work_branch).toBeUndefined();
  });
});

describe('updateSchedule', () => {
  beforeEach(() => {
    requestMock.mockResolvedValue({} as never);
    repositoryPayloadMock.mockReturnValue({});
  });

  it('PATCHes /run-schedules/:id and keeps id out of the body', async () => {
    await updateSchedule({ ...args(), id: 'sch-1' });

    expect(requestMock).toHaveBeenCalledWith('/run-schedules/sch-1', {
      method: 'PATCH',
      headers: { 'Idempotency-Key': 'test-key' },
      body: expect.any(String),
    });
    expect(lastBody().id).toBeUndefined();
    expect(lastBody().cron_expr).toBe('*/5 * * * *');
  });
});
});

describe('useScheduleList.permissions.test', () => {
it('shows the launch failure reason instead of a successful trigger notification', async () => {
  vi.mocked(apiRequest).mockResolvedValue({ last_run_status: 'completed',
    last_launch_error_code: 'SCHEDULE_RUN_PARALLELISM_BLOCKED',
    last_launch_error_message: 'Blocking run run-123 is waiting for publication' });
  const success = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
  const error = vi.spyOn(message, 'error').mockImplementation(() => undefined as never);
  let current!: ReturnType<typeof useScheduleList>;
  function Consumer() {
    const [form] = Form.useForm();
    current = useScheduleList({ formReady: true, form, flowById: new Map(), flowIdByCanonicalName: new Map(), projectById: new Map(),
      selectedProjectId: null, editingSchedule: null, selectedFlowId: null, flowDetails: null,
      repositoryAliasMapping: {}, selectedFlowIsMultirepository: false,
      closeDialog: () => {}, openEditDialog: () => {}, applyInitialProjectFields: () => {} });
    return <Form form={form} />;
  }
  try {
    render(<PermissionVisibilityContext.Provider value><PermissionModalProvider><Consumer />
      </PermissionModalProvider></PermissionVisibilityContext.Provider>);
    await act(async () => { await current.runAction('trigger', { id: 'schedule-1' } as ScheduleRecord); });
    expect(error).toHaveBeenCalledWith('Blocking run run-123 is waiting for publication');
    expect(success).not.toHaveBeenCalled();
  } finally {
    success.mockRestore();
    error.mockRestore();
  }
});

it('reuses the manual trigger key after a lost response and renews it after success', async () => {
  const request = vi.mocked(apiRequest);
  request.mockClear();
  request.mockRejectedValueOnce(new TypeError('Connection closed')).mockResolvedValue({});
  const showError = vi.spyOn(message, 'errorFrom').mockImplementation(() => undefined as never);
  const showSuccess = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
  let current!: ReturnType<typeof useScheduleList>;
  function Consumer() {
    const [form] = Form.useForm();
    current = useScheduleList({ formReady: true, form, flowById: new Map(), flowIdByCanonicalName: new Map(), projectById: new Map(),
      selectedProjectId: null, editingSchedule: null, selectedFlowId: null, flowDetails: null,
      repositoryAliasMapping: {}, selectedFlowIsMultirepository: false,
      closeDialog: () => {}, openEditDialog: () => {}, applyInitialProjectFields: () => {} });
    return <Form form={form} />;
  }
  try {
    render(<PermissionVisibilityContext.Provider value><PermissionModalProvider><Consumer />
      </PermissionModalProvider></PermissionVisibilityContext.Provider>);
    const schedule = { id: 'retry-schedule' } as ScheduleRecord;
    await act(async () => {
      await Promise.all([current.runAction('trigger', schedule), current.runAction('trigger', schedule)]);
    });
    expect(request).toHaveBeenCalledTimes(1);
    await act(async () => { await current.runAction('trigger', schedule); });
    await act(async () => { await current.runAction('trigger', schedule); });

    const headers = request.mock.calls.map(([, options]) => new Headers(options?.headers).get('Idempotency-Key'));
    expect(headers).toHaveLength(3);
    expect(headers[0]).toBeTruthy();
    expect(headers[1]).toBe(headers[0]);
    expect(headers[2]).not.toBe(headers[0]);
  } finally {
    showError.mockRestore();
    showSuccess.mockRestore();
  }
});

it('hides an opened schedule deletion confirmation on denial and prevents its delayed delete', async () => {
  let current!: ReturnType<typeof useScheduleList>;
  function Consumer() {
    const [form] = Form.useForm();
    current = useScheduleList({ formReady: true, form, flowById: new Map(), flowIdByCanonicalName: new Map(), projectById: new Map(),
      selectedProjectId: null, editingSchedule: null, selectedFlowId: null, flowDetails: null, repositoryAliasMapping: {}, selectedFlowIsMultirepository: false,
      closeDialog: () => {}, openEditDialog: () => {}, applyInitialProjectFields: () => {} });
    return null;
  }
  const View = ({ visible }: { visible: boolean }) => <div id="schedule-popup-host" style={{ display: visible ? 'block' : 'none' }}><ConfigProvider
    getPopupContainer={() => document.getElementById('schedule-popup-host')!}><PermissionVisibilityContext.Provider value={visible}><PermissionModalProvider><Consumer /></PermissionModalProvider></PermissionVisibilityContext.Provider></ConfigProvider></div>;
  const { rerender } = render(<View visible />);
  let action!: Promise<void>;
  act(() => { action = current.runAction('delete', { id: 'schedule-1' } as ScheduleRecord); });
  const dialog = await screen.findByRole('dialog');
  await waitFor(() => expect(dialog).toBeVisible());
  const confirm = screen.getByRole('button', { name: 'Delete' });
  rerender(<View visible={false} />);
  expect(dialog).not.toBeVisible();
  fireEvent.click(confirm);
  await act(async () => {});
  expect(deleteSchedule).not.toHaveBeenCalled();
  rerender(<View visible />);
  fireEvent.click(screen.getByRole('button', { name: 'Delete' }));
  await act(async () => { await action; });
  expect(deleteSchedule).toHaveBeenCalledWith('schedule-1');
});
});

describe('useScheduleList external gate replacement', () => {
it('does not silently replace a pinned adapter during an unrelated edit', async () => {
  vi.clearAllMocks();
  const requestMock = vi.mocked(apiRequest);
  const repositoryPayloadMock = vi.mocked(buildRepositoryLaunchPayload);
  requestMock.mockResolvedValue({} as never);
  repositoryPayloadMock.mockReturnValue({});
  vi.mocked(fetchScheduleGatePreflight).mockResolvedValue([{ node_id: 'gate-a', adapter_type: 'jenkins',
    status: 'ok', active_adapters: [{ id: 'jenkins@new', display_name: 'New' }] }]);
  let values = { project_id: 'p1', flow_canonical_name: 'flow@0.1', target_branch: 'main',
    feature_request: 'Edited schedule', publish_mode: 'local', gate_mode: 'require_all_gates',
    cron_expr: '0 */30 * * * *', timezone: 'UTC', overlap_strategy: 'skip', external_gate_bindings: {} };
  const form = { validateFields: vi.fn(async () => values), getFieldValue: (key: string) => (values as Record<string, unknown>)[key] } as unknown as ReturnType<typeof Form.useForm>[0];
  let current!: ReturnType<typeof useScheduleList>;
  function Consumer() {
    current = useScheduleList({ formReady: true, form, flowById: new Map(), flowIdByCanonicalName: new Map(), projectById: new Map(),
      selectedProjectId: 'p1', editingSchedule: { id: 'schedule-1', project_id: 'p1',
        flow_canonical_name: 'flow@0.1', cron_expr: '0 */30 * * * *',
        external_gate_bindings: { 'gate-a': 'jenkins@old' } } as ScheduleRecord,
      selectedFlowId: null, flowDetails: null, repositoryAliasMapping: {}, selectedFlowIsMultirepository: false,
      closeDialog: () => {}, openEditDialog: () => {}, applyInitialProjectFields: () => {} });
    return null;
  }
  render(<PermissionVisibilityContext.Provider value><PermissionModalProvider><Consumer />
  </PermissionModalProvider></PermissionVisibilityContext.Provider>);
  await act(async () => { await current.loadData(); });
  await act(async () => { await current.submitSchedule(); });
  expect(requestMock).not.toHaveBeenCalled();
  values = { ...values, external_gate_bindings: { 'gate-a': 'jenkins@new' } };
  await act(async () => { await current.submitSchedule(); });
  expect(requestMock).toHaveBeenCalledWith('/run-schedules/schedule-1', expect.objectContaining({ method: 'PATCH' }));
  const init = requestMock.mock.calls[requestMock.mock.calls.length - 1]?.[1];
  expect(JSON.parse(String(init?.body)).external_gate_bindings).toEqual({ 'gate-a': 'jenkins@new' });
});
});
