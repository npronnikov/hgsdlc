import { host } from '@shared/platform/host';

const { invoke, transport } = vi.hoisted(() => ({ invoke: vi.fn(), transport: vi.fn() }));
vi.mock('@tauri-apps/api/core', () => ({
  invoke,
  Channel: class {
    constructor(public onmessage: () => void) {}
  },
}));
vi.mock('@tauri-apps/plugin-http', () => ({ fetch: transport }));

afterEach(() => { vi.resetAllMocks(); });

it('selects the native adapter and disables redirects for requests', async () => {
  expect(host.defaultServer).toBe('http://127.0.0.1:8080');
  const url = 'https://cloud.example/api/auth/config';
  transport.mockResolvedValue(Response.json({ enabled: false }));
  await host.fetch(url, { credentials: 'omit' });
  expect(transport).toHaveBeenCalledWith(url, {
    credentials: 'omit', maxRedirections: 0, connectTimeout: 10000,
  });
});

it('preserves abort semantics when native requests fail', async () => {
  transport.mockRejectedValue('cancelled');
  await expect(host.fetch('https://cloud.example/api', { signal: AbortSignal.abort() }))
    .rejects.toMatchObject({ name: 'AbortError' });
});

it('forwards consent checks, requests and badge updates', async () => {
  invoke.mockResolvedValue('granted');
  await host.notifications!.permission(false);
  await host.notifications!.permission(true);
  await host.notifications!.setBadge(2);
  expect(invoke.mock.calls).toEqual([
    ['permission', { request: false }], ['permission', { request: true }], ['set_gate_badge', { count: 2 }],
  ]);
});

it('restores the native window on click and ignores a dismissed gate callback', async () => {
  invoke.mockResolvedValue('opaque-id');
  const navigate = vi.fn();
  const alert = await host.notifications!.show('Approval', 'RUN 123', navigate);
  const [command, args] = invoke.mock.calls[0]!;
  expect(command).toBe('notify_gate');
  expect(Object.keys(args).sort()).toEqual(['body', 'clicked', 'title']);
  args.clicked.onmessage();
  expect(invoke).toHaveBeenCalledWith('show_main');
  alert.close();
  expect(invoke).toHaveBeenCalledWith('dismiss_gate', { id: 'opaque-id' });
  args.clicked.onmessage();
  expect(navigate).toHaveBeenCalledTimes(1);
});
