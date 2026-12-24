import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { beforeEach, expect, it, vi } from 'vitest';
import { apiRequest, ApiRequestError } from '@shared/api/request';
import { message } from '@shared/index';
import { reviewFixture } from '@domains/runtime/gate/testing/reviewFixtures';
import { useProductPipelineDerived, type ProductPipelineDerivedInput } from '../hooks/useProductPipelineDerived';
import { RunStage } from './RunStage';

vi.mock('@shared/api/request', async () => ({
  ...await vi.importActual<typeof import('@shared/api/request')>('@shared/api/request'), apiRequest: vi.fn(),
}));
beforeEach(() => {
  vi.mocked(apiRequest).mockReset();
  vi.spyOn(message, 'errorFrom').mockImplementation(() => {});
  vi.spyOn(message, 'success').mockImplementation(() => {});
});

function input(kind = 'human_input'): ProductPipelineDerivedInput {
  return {
    activeRun: { run_id: 'run', status: 'waiting_gate', current_gate: {
      gate_id: 'gate', gate_kind: kind, resource_version: 1,
      payload: { human_input_artifacts: [{ artifact_key: 'answer', path: 'answer.txt', content: 'original' }] },
    } }, user: { username: 'actor', roles: [] }, actorSession: 'session-a',
    runNodes: [], flowNodeTitlesById: {}, flowNodeOrder: [], projects: [], elapsedNowMs: 0,
  };
}
function permission(props: ProductPipelineDerivedInput, allowed = true) {
  const gate = props.activeRun!.current_gate!;
  if (gate.gate_kind === 'human_approval') return reviewFixture({
    gate_id: gate.gate_id!, run_id: props.activeRun!.run_id!, gate_version: gate.resource_version!,
    permissions: { ...reviewFixture().permissions, can_approve: allowed },
  });
  return { gate_id: gate.gate_id, run_id: props.activeRun!.run_id, gate_kind: 'human_input',
    phase: 'FAILED_VALIDATION', gate_version: gate.resource_version,
    permissions: { can_view_code: true, can_submit: allowed, can_rework: allowed } };
}
function View({ data, onDone = () => {} }: { data: ProductPipelineDerivedInput; onDone?: () => void }) {
  const derived = useProductPipelineDerived(data);
  return <MemoryRouter><RunStage {...derived} currentGate={derived.currentGate as React.ComponentProps<typeof RunStage>['currentGate']}
    activeRunId={data.activeRun!.run_id!} activeRun={data.activeRun} progressMessageIndex={0}
    onReloadGatePermissions={derived.reloadGatePermissions} onGateDone={onDone} /></MemoryRouter>;
}
function version(props: ProductPipelineDerivedInput, next: number): ProductPipelineDerivedInput {
  return { ...props, activeRun: { ...props.activeRun!, current_gate: { ...props.activeRun!.current_gate!, resource_version: next } } };
}

it.each(['human_input', 'human_approval'].flatMap(kind => ['false', 'missing'].map(flags => ({ kind, flags }))))(
  'retains the real $kind panel draft through $flags permission flags and restoration', async ({ kind, flags }) => {
    const data = input(kind);
    const restored = version(data, 3);
    const denied = version(data, 2);
    let loads = 0;
    const writes = vi.fn();
    vi.mocked(apiRequest).mockImplementation(async (_, options) => {
      if (options?.method === 'POST') { writes(options.body); return undefined; }
      loads += 1;
      if (loads === 1) return permission(data);
      if (loads === 2) return { ...permission(denied), permissions: flags === 'false'
        ? { can_view_code: false, can_submit: false, can_approve: false } : {} };
      return permission(restored);
    });
    const { rerender } = render(<View data={data} />);
    fireEvent.change(await screen.findByRole('textbox'), { target: { value: 'retained private draft' } });
    rerender(<View data={denied} />);
    await waitFor(() => expect(loads).toBe(2));
    await act(async () => { await Promise.resolve(); });
    const retained = screen.getByDisplayValue('retained private draft');
    expect(retained).toHaveAttribute('readonly');
    if (kind === 'human_input') expect(retained).not.toBeVisible();
    const submit = screen.getAllByRole('button', { hidden: true }).at(-1)!;
    expect(submit).toBeDisabled();
    fireEvent.click(submit);
    expect(writes).not.toHaveBeenCalled();
    rerender(<View data={restored} />);
    expect(await screen.findByRole('textbox')).toHaveValue('retained private draft');
    await waitFor(() => expect(screen.getByRole('button')).toBeEnabled());
    expect(screen.getByRole('textbox')).not.toHaveAttribute('readonly');
  },
);

it.each(['human_input', 'human_approval'])('retains %s draft through new version loading and failed reload, while writes stay disabled', async kind => {
  const initial = input(kind);
  const updated = version(initial, 2);
  let reject!: (error: Error) => void;
  const pending = new Promise((_, rejectPromise) => { reject = rejectPromise; });
  const writes = vi.fn();
  let loads = 0;
  vi.mocked(apiRequest).mockImplementation(async (_, options) => {
    if (options?.method === 'POST') { writes(JSON.parse(String(options.body))); return undefined; }
    loads += 1;
    if (loads === 1) return permission(initial);
    if (loads === 2) return pending;
    return permission(updated);
  });
  const { rerender } = render(<View data={initial} />);
  fireEvent.change(await screen.findByRole('textbox'), { target: { value: 'unsaved correction' } });
  rerender(<View data={updated} />);
  expect(screen.getByRole('textbox')).toHaveValue('unsaved correction');
  expect(screen.getByRole('textbox')).toHaveAttribute('readonly');
  const submit = screen.getAllByRole('button').at(-1)!;
  expect(submit).toBeDisabled();
  fireEvent.click(submit);
  expect(writes).not.toHaveBeenCalled();
  await act(async () => { reject(new Error('offline')); await pending.catch(() => {}); });
  expect(screen.getByRole('textbox')).toHaveValue('unsaved correction');
  expect(screen.getAllByRole('button').at(-1)).toBeDisabled();
  fireEvent.click(screen.getAllByRole('button')[0]!);
  await waitFor(() => expect(screen.getAllByRole('button').at(-1)).toBeEnabled());
  expect(screen.getByRole('textbox')).toHaveValue('unsaved correction');
  fireEvent.click(screen.getAllByRole('button').at(-1)!);
  await waitFor(() => expect(writes).toHaveBeenCalledWith(expect.objectContaining({ expected_gate_version: 2 })));
});

it('retains the input correction after 422 FAILED_VALIDATION and polling the updated same gate', async () => {
  const initial = input();
  const updated = version(initial, 2);
  const onDone = vi.fn();
  let loads = 0;
  let writes = 0;
  vi.mocked(apiRequest).mockImplementation(async (_, options) => {
    if (options?.method === 'POST') { writes += 1; throw new ApiRequestError('Input validation failed', 'FAILED_VALIDATION', ['Invalid artifact'], 422); }
    return permission(loads++ === 0 ? initial : updated);
  });
  const { rerender } = render(<View data={initial} onDone={onDone} />);
  fireEvent.change(await screen.findByRole('textbox'), { target: { value: 'correction to keep' } });
  fireEvent.click(screen.getByRole('button'));
  await waitFor(() => expect(writes).toBe(1));
  expect(onDone).not.toHaveBeenCalled();
  rerender(<View data={updated} onDone={onDone} />);
  expect(await screen.findByRole('textbox')).toHaveValue('correction to keep');
  expect(screen.getByRole('button')).toBeEnabled();
});

it.each(['actor', 'session', 'run', 'gate', 'kind'])('isolates pipeline drafts after changing %s', async change => {
  const initial = input();
  const updated = input();
  if (change === 'actor') updated.user = { username: 'other-actor', roles: [] };
  if (change === 'session') updated.actorSession = 'session-b';
  if (change === 'run') updated.activeRun!.run_id = 'other-run';
  if (change === 'gate') updated.activeRun!.current_gate!.gate_id = 'other-gate';
  if (change === 'kind') updated.activeRun!.current_gate!.gate_kind = 'human_approval';
  let loads = 0;
  vi.mocked(apiRequest).mockImplementation(async () => permission(loads++ === 0 ? initial : updated));
  const { rerender } = render(<View data={initial} />);
  fireEvent.change(await screen.findByRole('textbox'), { target: { value: 'private actor draft' } });
  rerender(<View data={updated} />);
  expect(screen.queryByDisplayValue('private actor draft')).not.toBeInTheDocument();
  expect(await screen.findByRole('textbox')).toHaveValue(change === 'kind' ? '' : 'original');
});


it('retries approval with the same UUID and original body after polling changes the gate version', async () => {
  const initial = input('human_approval');
  const onDone = vi.fn();
  const posts: { body: string; key: string | undefined }[] = [];
  vi.mocked(apiRequest).mockImplementation(async (_, options) => {
    if (options?.method !== 'POST') return permission(version(initial, posts.length ? 2 : 1), posts.length === 0);
    posts.push({ body: String(options.body), key: (options.headers as Record<string, string> | undefined)?.['Idempotency-Key'] });
    if (posts.length === 1) throw new TypeError('response lost');
    return undefined;
  });
  const { rerender } = render(<View data={initial} onDone={onDone} />);
  fireEvent.change(await screen.findByRole('textbox'), { target: { value: 'original approval' } });
  fireEvent.click(screen.getByRole('button'));
  await waitFor(() => expect(message.errorFrom).toHaveBeenCalled());
  expect(posts[0]?.key).toMatch(/^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i);
  rerender(<View data={version(initial, 2)} onDone={onDone} />);
  await waitFor(() => expect(screen.getByRole('button')).toBeEnabled());
  expect(screen.getByRole('textbox')).toHaveAttribute('readonly');
  fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
  await waitFor(() => expect(onDone).toHaveBeenCalledTimes(1));
  expect(posts).toHaveLength(2);
  expect(posts[1]).toEqual(posts[0]);
  expect(JSON.parse(posts[1]!.body)).toEqual({ expected_gate_version: 1, comment: 'original approval', reviewed_artifact_version_ids: [] });
});

it('offers the full-screen stage approval and hides it when gate code access is lost', async () => {
  const initial = input('human_approval');
  const denied = version(initial, 2);
  vi.mocked(apiRequest).mockResolvedValueOnce(permission(initial)).mockResolvedValue({ ...permission(denied), permissions: {} });
  const { rerender } = render(<View data={initial} />);
  expect(await screen.findByRole('link', { name: /open review/i })).toHaveAttribute('href', '/gate-approval?runId=run&gateId=gate&gateKind=human_approval&returnTo=product-pipeline');
  rerender(<View data={denied} />);
  await waitFor(() => expect(screen.queryByRole('link', { name: /open review/i })).not.toBeInTheDocument());
});
