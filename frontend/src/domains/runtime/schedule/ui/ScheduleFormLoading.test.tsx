import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { apiRequest } from '@shared/index';
import * as api from '../api';
import { useSchedule, type UseScheduleResult } from '../hooks/useSchedule';
import { ScheduleFormSection } from './ScheduleFormSection';
import type { ScheduleRecord } from '../model';

vi.mock('@shared/index', async () => ({ ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  apiRequest: vi.fn().mockResolvedValue({}), usePublishModes: () => [{ value: 'local', enabled: true, label: 'Local' }],
}));
vi.mock('../api', async () => ({ ...await vi.importActual<typeof import('../api')>('../api'),
  fetchProjects: vi.fn(), fetchFlows: vi.fn(), fetchFlowDetails: vi.fn(), fetchRuntimeSettings: vi.fn(),
  listSchedules: vi.fn(), fetchScheduleGatePreflight: vi.fn(),
}));

const project = { id: 'p1', name: 'Project', status: 'active', repositories: [
  { alias: 'backend', default_branch: 'main' }, { alias: 'frontend', default_branch: 'main' },
] };
const flow = { flow_id: 'flow-a', canonical_name: 'flow-a@1', status: 'published', coding_agent: 'codex',
  flow_yaml: 'nodes:\n  - id: step\n    type: ai\n    instruction: ${env.TOKEN}\n' };
const row: ScheduleRecord = { id: 's1', project_id: 'p1', flow_canonical_name: 'flow-a@1',
  target_branch: 'main', feature_request: 'Request', publish_mode: 'local', gate_mode: 'require_all_gates',
  cron_expr: '0 */30 * * * *', timezone: 'UTC', overlap_strategy: 'skip',
  repository_aliases: ['backend'], flow_repository_alias: 'backend', repository_alias_mapping: {},
  env_json: '{"TOKEN":"value-a","EXTRA":"value-b"}' };
let vm: UseScheduleResult;
function Harness() { vm = useSchedule(); return <ScheduleFormSection vm={vm} />; }
function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (reason: Error) => void;
  const promise = new Promise<T>((yes, no) => { resolve = yes; reject = no; });
  return { promise, resolve, reject };
}
async function open() {
  render(<Harness />);
  await waitFor(() => expect(vm.dataReady).toBe(true));
  await waitFor(() => expect(vm.flowOptions).toHaveLength(1));
  act(() => vm.openEditDialog(row));
}

beforeEach(() => {
  vi.clearAllMocks();
  vi.mocked(api.fetchProjects).mockResolvedValue([project] as never);
  vi.mocked(api.fetchFlows).mockResolvedValue([flow] as never);
  vi.mocked(api.fetchRuntimeSettings).mockResolvedValue({ coding_agent: 'codex' } as never);
  vi.mocked(api.listSchedules).mockResolvedValue([row]);
  vi.mocked(api.fetchScheduleGatePreflight).mockResolvedValue([]);
  vi.mocked(api.fetchFlowDetails).mockResolvedValue(flow as never);
});

describe('schedule form loading', () => {
  it('blocks pending and failed loads, retries and PATCHes the entire preserved environment', async () => {
    const details = deferred<typeof flow>();
    vi.mocked(api.fetchFlowDetails).mockReturnValueOnce(details.promise as never);
    await open();
    expect(screen.getByRole('button', { name: 'Save' })).toBeDisabled();
    await act(async () => { await vm.submitSchedule(); });
    expect(apiRequest).not.toHaveBeenCalled();
    act(() => vm.form.setFieldsValue({ cron_expr: '0 0 * * * *', env: { TOKEN: 'edited' } }));
    await act(async () => details.reject(new Error('Flow unavailable')));
    await waitFor(() => expect(screen.getByText('Required data could not be loaded. Saving is unavailable.')).toBeVisible());
    expect(vm.form.getFieldValue('env')).toEqual({ TOKEN: 'edited', EXTRA: 'value-b' });
    expect(vm.form.getFieldValue('repository_aliases')).toEqual(['backend']);
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    await waitFor(() => expect(screen.getByRole('button', { name: 'Save' })).toBeEnabled());
    await act(async () => { await vm.submitSchedule(); });
    const patch = vi.mocked(apiRequest).mock.calls.find(([, init]) => init?.method === 'PATCH');
    expect(patch).toBeDefined();
    expect(JSON.parse(String(patch?.[1]?.body))).toMatchObject({
      cron_expr: '0 0 * * * *', env: { TOKEN: 'edited', EXTRA: 'value-b' }, repository_aliases: ['backend'],
    });
  });

  it('requires successful preflight and does not unlock from an obsolete flow response', async () => {
    const old = deferred<typeof flow>();
    const gate = deferred<[]>();
    vi.mocked(api.fetchFlowDetails).mockReturnValueOnce(old.promise as never);
    vi.mocked(api.fetchScheduleGatePreflight).mockReturnValueOnce(gate.promise);
    await open();
    act(() => { vm.form.setFieldValue('flow_id', 'missing'); vm.setSelectedFlowId('missing'); });
    vi.mocked(api.fetchFlowDetails).mockRejectedValue(new Error('Not available'));
    await act(async () => old.resolve(flow));
    expect(vm.canSubmitSchedule).toBe(false);
    await act(async () => gate.resolve([]));
    expect(vm.canSubmitSchedule).toBe(false);
    await act(async () => { await vm.submitSchedule(); });
    expect(apiRequest).not.toHaveBeenCalled();
  });

  it('keeps values when catalogs refresh and blocks a failed preflight until retry', async () => {
    vi.mocked(api.fetchScheduleGatePreflight).mockRejectedValueOnce(new Error('preflight failed'));
    await open();
    await waitFor(() => expect(screen.getByText('preflight failed')).toBeVisible());
    expect(screen.getByRole('button', { name: 'Save' })).toBeDisabled();
    act(() => vm.form.setFieldValue('cron_expr', '0 0 * * * *'));
    await act(async () => { await vm.loadData(); });
    expect(vm.form.getFieldValue('cron_expr')).toBe('0 0 * * * *');
    expect(vm.form.getFieldValue('repository_aliases')).toEqual(['backend']);
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    await waitFor(() => expect(screen.getByRole('button', { name: 'Save' })).toBeEnabled());
    expect(vm.form.getFieldValue('env')).toEqual({ TOKEN: 'value-a', EXTRA: 'value-b' });
  });
});
