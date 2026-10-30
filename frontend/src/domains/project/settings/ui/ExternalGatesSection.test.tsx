import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { App } from 'antd';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import i18n from 'i18next';
import { ExternalGatesSection } from './ExternalGatesSection';
import { ApiRequestError } from '@shared/index';

const create = vi.fn();
const update = vi.fn();
const rotate = vi.fn();
const remove = vi.fn();
const reload = vi.fn();
const adapter = { id: 'jenkins@abcdef', project_id: 'project-a', provider_type: 'jenkins',
  display_name: 'CI', config_yaml: 'connection: {}', status: 'active', completion_mode: 'callback',
  completion_timeout_seconds: 300, poll_interval_seconds: 5,
  callback_token_configured: true, callback_token_issued_at: '2026-10-30T00:00:00Z' };

vi.mock('../hooks/useExternalGates', () => ({ useExternalGates: () => ({
  adapters: [adapter], publicBaseUrl: 'https://gate.example', loading: false,
  create, update, rotate, reload, remove, testConnection: vi.fn(),
}) }));
vi.mock('@shared/index', async () => ({ ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  useThemeMode: () => ({ isDark: false }), getMonacoThemeName: () => 'vs', configureMonacoThemes: vi.fn(),
}));
vi.mock('@shared/ui/MonacoEditor', async () => ({
  ...await vi.importActual<typeof import('@shared/ui/MonacoEditor')>('@shared/ui/MonacoEditor'),
  MonacoEditor: ({ value, onChange }: {
  value?: string; onChange?: (value: string) => void;
}) => <textarea aria-label="Provider YAML" value={value} onChange={e => onChange?.(e.target.value)} /> }));
vi.mock('../lib/adapterYamlSchemas', () => ({
  ADAPTER_YAML_MODEL_PATH: { jenkins: 'jenkins.yaml' }, configureAdapterYamlSchemas: vi.fn(),
}));

function page(projectId = 'project-a') {
  return render(<App><ExternalGatesSection projectId={projectId} /></App>);
}

beforeEach(async () => {
  await i18n.changeLanguage('en');
  vi.clearAllMocks();
  reload.mockResolvedValue(undefined);
  create.mockResolvedValue({ ...adapter, callback_token: 'hgdcb_created' });
  update.mockResolvedValue(adapter);
  rotate.mockResolvedValue({ ...adapter, callback_token: 'hgdcb_rotated' });
  remove.mockResolvedValue(undefined);
});

describe('ExternalGatesSection', () => {
  it('warns while editing only when the completion mode changes', async () => {
    page();
    fireEvent.click(screen.getByRole('button', { name: 'Edit' }));
    expect(screen.queryByText(/Changing completion mode/)).not.toBeInTheDocument();
    fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Completion' }));
    fireEvent.click(await screen.findByText('Polling', { selector: '.ant-select-item-option-content' }));
    expect(await screen.findByText(/Changing completion mode/)).toBeInTheDocument();
  });

  it('blocks a second rotation until the first completes', async () => {
    let finish!: (value: typeof adapter & { callback_token: string }) => void;
    rotate.mockReturnValue(new Promise(resolve => { finish = resolve; }));
    page();
    const button = screen.getByRole('button', { name: 'Rotate token' });
    fireEvent.click(button);
    fireEvent.click(button);
    expect(rotate).toHaveBeenCalledTimes(1);
    expect(button).toBeDisabled();
    finish({ ...adapter, callback_token: 'hgdcb_latest' });
    await waitFor(() => expect(button).not.toBeDisabled());
  });

  it('shows a newly issued token once after rotating and clears it on project switch', async () => {
    const view = page();
    fireEvent.click(screen.getByRole('button', { name: 'Rotate token' }));
    expect(await screen.findByText('Callback token')).toBeInTheDocument();
    expect(screen.getByDisplayValue('hgdcb_rotated')).toBeInTheDocument();
    view.rerender(<App><ExternalGatesSection projectId="project-b" /></App>);
    await waitFor(() => expect(screen.queryByDisplayValue('hgdcb_rotated')).not.toBeInTheDocument());
  });

  it('offers deletion instead of a disable switch', async () => {
    page();
    expect(screen.queryByRole('button', { name: 'Disable' })).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Delete' })).toBeInTheDocument();
  });

  it('explains why an adapter bound to an active run cannot be deleted', async () => {
    remove.mockRejectedValueOnce(new ApiRequestError('conflict', 'conflict', [], 409));
    page();
    fireEvent.click(screen.getByRole('button', { name: 'Delete' }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.click(within(dialog).getByRole('button', { name: 'OK' }));
    expect(await screen.findByText(/used by an active run/)).toBeInTheDocument();
    expect(reload).not.toHaveBeenCalled();
  });
});
