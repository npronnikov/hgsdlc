import { act, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { useGateNotifications } from './useGateNotifications';
import { fetchGateRunCreator, fetchGatesInbox } from '../api';
import { useNotificationSettings } from '@shared/platform/notifications';

const notifications = vi.hoisted(() => ({
  permission: vi.fn(), show: vi.fn(), setBadge: vi.fn(),
}));
const environment = vi.hoisted(() => ({ enabled: false }));
vi.mock('@shared/platform/host', () => ({
  host: { get notifications() { return environment.enabled ? notifications : undefined; } },
}));
const navigate = vi.hoisted(() => vi.fn());
vi.mock('react-router-dom', () => ({ useNavigate: () => navigate }));
vi.mock('../api', () => ({ fetchGatesInbox: vi.fn(), fetchGateRunCreator: vi.fn() }));

const gate = { run_id: 'run1', gate_id: 'g1', gate_kind: 'human_input', node_id: 'plan',
  payload: { user_instructions: 'private text' } };
beforeEach(() => {
  vi.useFakeTimers();
  localStorage.clear();
  vi.mocked(fetchGatesInbox).mockResolvedValue([gate]);
  vi.mocked(fetchGateRunCreator).mockResolvedValue('alice');
});

afterEach(() => {
  environment.enabled = false;
  vi.useRealTimers();
  vi.unstubAllGlobals();
  vi.clearAllMocks();
});

async function tick(ms = 0) {
  await act(async () => { await vi.advanceTimersByTimeAsync(ms); });
}

it('never polls the desktop inbox on the website, even with a previous opt-in', async () => {
  const hook = renderHook(() => {
    useGateNotifications('alice', 'alice');
    return useNotificationSettings('alice');
  });
  localStorage.setItem('hg.muted:' + hook.result.current.scope, '0');
  window.dispatchEvent(new Event('focus'));
  await tick(15000);
  expect(fetchGatesInbox).not.toHaveBeenCalled();
  expect(notifications.permission).not.toHaveBeenCalled();
  expect(notifications.show).not.toHaveBeenCalled();
  expect(notifications.setBadge).not.toHaveBeenCalled();
  hook.unmount();
});

it('sends each unique gate once and opens the corresponding route without exposing instructions', async () => {
  vi.mocked(fetchGatesInbox).mockResolvedValue([gate, gate,
    { ...gate, gate_id: 'g2', gate_kind: 'human_approval' },
    { ...gate, gate_id: 'g3', gate_kind: 'ai_clarification' }, null]);
  const hook = startDesktop();
  await tick(15000);
  expect(fetchGatesInbox).not.toHaveBeenCalled();
  await act(async () => hook.result.current.toggle());
  await tick(15000);
  const alerts = notifications.show.mock.calls;
  expect(alerts).toHaveLength(3);
  for (const [i, route] of ['input', 'approval', 'clarification'].entries()) {
    const [, body, click] = alerts[i]!;
    expect(body).not.toContain('private text');
    click();
    expect(navigate).toHaveBeenLastCalledWith(expect.stringContaining('/gate-' + route + '?runId=run1&gateId=g' + (i + 1)));
  }
  hook.unmount();
});

it('cancels a pending request on logout and drops the late response', async () => {
  let finish!: (gates: unknown[]) => void;
  vi.mocked(fetchGatesInbox).mockReturnValueOnce(new Promise(resolve => { finish = resolve; }));
  const hook = startDesktop();
  await act(async () => hook.result.current.toggle());
  await tick();
  expect(fetchGatesInbox).toHaveBeenCalledOnce();
  hook.unmount();
  expect(vi.mocked(fetchGatesInbox).mock.calls[0]![0]?.aborted).toBe(true);
  finish([gate]);
  await tick(15000);
  expect(notifications.show).not.toHaveBeenCalled();
});

function startDesktop(username = 'alice') {
  environment.enabled = true;
  notifications.permission.mockResolvedValue('granted');
  notifications.show.mockResolvedValue({ close: vi.fn() });
  notifications.setBadge.mockResolvedValue(undefined);
  const hook = renderHook(() => {
    useGateNotifications('user-uuid', username);
    return useNotificationSettings('user-uuid');
  });
  return hook;
}

function badgeValues() {
  return notifications.setBadge.mock.calls.map(([count]) => count);
}

it('counts only my launches, leaves other users’ banners intact and reuses known owners', async () => {
  const foreign = { ...gate, run_id: 'foreign' };
  const second = { ...gate, gate_id: 'g2' };
  vi.mocked(fetchGateRunCreator).mockImplementation(async id => id === 'foreign' ? 'bob' : 'alice');
  vi.mocked(fetchGatesInbox).mockResolvedValueOnce([gate, second, gate])
    .mockResolvedValueOnce([gate, second, foreign]).mockResolvedValue([foreign]);
  const hook = startDesktop();
  await act(async () => hook.result.current.toggle());
  await tick(30000);
  expect(badgeValues()).toEqual([2, 2, 0]);
  expect(fetchGateRunCreator).toHaveBeenCalledTimes(2);
  expect(notifications.show.mock.calls).toHaveLength(3);
  hook.unmount();
});

it('excludes unverified creators and retries without treating an account id as a username', async () => {
  vi.mocked(fetchGateRunCreator).mockRejectedValueOnce(new Error('offline'))
    .mockResolvedValueOnce(undefined).mockResolvedValueOnce('user-uuid');
  const hook = startDesktop();
  await act(async () => hook.result.current.toggle());
  await tick(30000);
  expect(badgeValues()).toEqual([0, 0, 0]);
  hook.unmount();
});

it('cannot restore the old badge when ownership resolves after sign-out', async () => {
  let finish!: (value: string) => void;
  vi.mocked(fetchGateRunCreator).mockReturnValueOnce(new Promise(resolve => { finish = resolve; }));
  const hook = startDesktop();
  await act(async () => hook.result.current.toggle());
  await tick();
  hook.unmount();
  expect(vi.mocked(fetchGateRunCreator).mock.calls[0]![1].aborted).toBe(true);
  finish('alice');
  await tick();
  expect(badgeValues()).toEqual([0]);
});

it('counts unique pending gates, keeps the count on click and outage, and clears an empty inbox', async () => {
  const other = { ...gate, run_id: 'run2' };
  vi.mocked(fetchGatesInbox).mockResolvedValueOnce([gate, gate, other, null, { gate_kind: 'other' }])
    .mockRejectedValueOnce(new Error('offline')).mockResolvedValueOnce([other]).mockResolvedValueOnce([]);
  const hook = startDesktop();
  await act(async () => hook.result.current.toggle());
  await tick();
  expect(badgeValues()).toEqual([2]);
  expect(notifications.show).toHaveBeenCalledTimes(2);
  notifications.show.mock.calls[0]![2]();
  await tick(15000);
  expect(badgeValues()).toEqual([2]);
  await tick(15000);
  expect(badgeValues()).toEqual([2, 1]);
  await tick(15000);
  expect(badgeValues()).toEqual([2, 1, 0]);
  hook.unmount();
});

it('restores already announced gates on restart and clears on mute, page exit and sign-out', async () => {
  const hook = startDesktop();
  await act(async () => hook.result.current.toggle());
  await tick();
  expect(badgeValues()).toEqual([1]);
  window.dispatchEvent(new Event('pagehide'));
  expect(badgeValues().at(-1)).toBe(0);
  hook.unmount();
  const next = startDesktop();
  await tick();
  expect(badgeValues().at(-1)).toBe(1);
  expect(notifications.show.mock.calls).toHaveLength(1);
  await act(async () => next.result.current.toggle());
  expect(badgeValues().at(-1)).toBe(0);
  await act(async () => next.result.current.toggle());
  await tick();
  expect(badgeValues().at(-1)).toBe(1);
  next.unmount();
  expect(badgeValues().at(-1)).toBe(0);
});
