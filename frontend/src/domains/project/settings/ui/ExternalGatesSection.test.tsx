import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App } from 'antd';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import i18n from 'i18next';
import { ExternalGatesSection } from './ExternalGatesSection';

const create = vi.fn();
const update = vi.fn();
const rotate = vi.fn();
const reload = vi.fn();
const adapter = { id: 'jenkins@abcdef', project_id: 'project-a', provider_type: 'jenkins',
  display_name: 'CI', config_yaml: 'connection: {}', status: 'active', completion_mode: 'callback',
  completion_timeout_seconds: 300, poll_interval_seconds: 5,
  callback_token_configured: true, callback_token_issued_at: '2026-10-30T00:00:00Z' };

vi.mock('../hooks/useExternalGates', () => ({ useExternalGates: () => ({
  adapters: [adapter], publicBaseUrl: 'https://gate.example', loading: false,
  create, update, rotate, reload, remove: vi.fn(), testConnection: vi.fn(),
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

  it('does not reveal a token after status change', async () => {
    page();
    fireEvent.click(screen.getByRole('button', { name: 'Disable' }));
    await waitFor(() => expect(update).toHaveBeenCalledWith(adapter.id, { status: 'DISABLED' }));
    expect(screen.queryByText('Callback token')).not.toBeInTheDocument();
  });
});
