import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { App } from 'antd';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import i18n from 'i18next';
import { ExternalGatesSection } from './ExternalGatesSection';
import { ApiRequestError } from '@shared/index';
import { NotificationBootstrap } from '@shared/ui/notifications';

const create = vi.fn();
const update = vi.fn();
const rotate = vi.fn();
const remove = vi.fn();
const reload = vi.fn();
const testConnection = vi.fn();
const adapter = { id: 'jenkins@abcdef', project_id: 'project-a', provider_type: 'jenkins',
  display_name: 'CI', config_yaml: 'connection: {}', status: 'active', completion_mode: 'callback',
  completion_timeout_seconds: 300, poll_interval_seconds: 5,
  callback_token_configured: true, callback_token_issued_at: '2026-10-30T00:00:00Z' };
let adapters = [adapter];
let providerOptions = [
  { type: 'jenkins', display_name: 'Jenkins' },
  { type: 'gitlab', display_name: 'GitLab CI' },
];

vi.mock('../hooks/useExternalGates', () => ({ useExternalGates: () => ({
  adapters, publicBaseUrl: 'https://gate.example', loading: false,
  create, update, rotate, reload, remove, testConnection,
}) }));
vi.mock('@shared/index', async () => ({ ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  useThemeMode: () => ({ isDark: false }), getMonacoThemeName: () => 'vs', configureMonacoThemes: vi.fn(),
  useExternalGateProviders: () => ({ providers: providerOptions, loading: false, error: null }),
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
  return render(<App><NotificationBootstrap /><ExternalGatesSection projectId={projectId} /></App>);
}

beforeEach(async () => {
  await i18n.changeLanguage('en');
  vi.clearAllMocks();
  adapters = [adapter];
  providerOptions = [
    { type: 'jenkins', display_name: 'Jenkins' },
    { type: 'gitlab', display_name: 'GitLab CI' },
  ];
  reload.mockResolvedValue(undefined);
  create.mockResolvedValue({ ...adapter, callback_token: 'hgdcb_created' });
  update.mockResolvedValue(adapter);
  rotate.mockResolvedValue({ ...adapter, callback_token: 'hgdcb_rotated' });
  remove.mockResolvedValue(undefined);
});

describe('ExternalGatesSection', () => {
  it('defaults the polling interval to 300 seconds when adding an adapter', () => {
    page();
    fireEvent.click(screen.getByRole('button', { name: /Add adapter/ }));
    fireEvent.click(screen.getByRole('tab', { name: 'Result polling' }));

    expect(screen.getByRole('spinbutton', { name: 'Poll interval (seconds)' })).toHaveValue('300');
  });

  it('shows the standard notification after a successful connection test', async () => {
    testConnection.mockResolvedValueOnce({ ok: true, code: 'OK', message: 'Connected', jobInfo: null });
    page();

    fireEvent.click(screen.getByRole('button', { name: 'Test connection' }));

    const notice = await screen.findByText('Connection succeeded');
    expect(notice.closest('.ant-notification-notice')).toBeInTheDocument();
    expect(screen.getByText('Success')).toBeInTheDocument();
  });

  it('offers only provider types returned by the backend', async () => {
    providerOptions = [{ type: 'gitlab', display_name: 'GitLab CI' }];
    page();
    fireEvent.click(screen.getByRole('button', { name: /Add adapter/ }));
    fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Provider' }));
    expect(await screen.findByText('GitLab CI', { selector: '.ant-select-item-option-content' })).toBeInTheDocument();
    expect(screen.queryByText('Jenkins', { selector: '.ant-select-item-option-content' })).not.toBeInTheDocument();
  });

  it('enables Create only after required fields are filled, including fields on another tab', async () => {
    page();
    fireEvent.click(screen.getByRole('button', { name: /Add adapter/ }));
    const createButton = screen.getByRole('button', { name: 'Create' });
    expect(createButton).toBeDisabled();
    fireEvent.change(screen.getByRole('textbox', { name: 'Display name' }), { target: { value: 'CI new' } });
    expect(createButton).toBeDisabled();
    fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Result receipt mode' }));
    fireEvent.click(await screen.findByText('Inbound request', { selector: '.ant-select-item-option-content' }));
    expect(createButton).toBeDisabled();
    fireEvent.click(screen.getByRole('tab', { name: 'Outbound request' }));
    fireEvent.change(screen.getByLabelText('Outbound secret'), { target: { value: 'secret' } });
    expect(createButton).toBeEnabled();
  });

  it('shows the callback URL toast after submitting a complete new adapter', async () => {
    create.mockRejectedValueOnce(new ApiRequestError(
      'validation_error: To use CALLBACK completion, set the HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL environment variable',
      'validation_error', [], 400));
    page();
    fireEvent.click(screen.getByRole('button', { name: /Add adapter/ }));
    fireEvent.change(screen.getByRole('textbox', { name: 'Display name' }), { target: { value: 'CI new' } });
    fireEvent.change(screen.getByLabelText('Outbound secret'), { target: { value: 'secret' } });
    fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Result receipt mode' }));
    fireEvent.click(await screen.findByText('Inbound request', { selector: '.ant-select-item-option-content' }));
    fireEvent.click(screen.getByRole('button', { name: 'Create' }));
    expect(await screen.findByText(/Set the HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL environment variable/))
      .toBeInTheDocument();
    expect(create).toHaveBeenCalledTimes(1);
  });

  it.each([
    ['ru', 'polling', 'Опрос результата'],
    ['en', 'callback', 'Inbound request'],
  ])('shows the translated %s table mode for %s', async (language, mode, label) => {
    await i18n.changeLanguage(language);
    adapters = [{ ...adapter, completion_mode: mode }];
    page();
    const table = screen.getByTestId('external-gates-table');
    expect(within(table).getByText(label)).toBeInTheDocument();
    expect(within(table).queryByText(mode)).not.toBeInTheDocument();
  });

  it.each([
    ['ru', 'http://127.0.0.1:8089/job/e2e/api/json', /Не удалось связаться с внешним сервисом для адаптера «CI»/, /127\.0\.0\.1 указывает на этот контейнер/],
    ['en', 'https://gitlab.example.invalid/api', /Couldn’t reach the external service for adapter “CI”/, null],
  ])('explains an unreachable adapter in %s', async (language, url, expected, loopbackHint) => {
    await i18n.changeLanguage(language);
    testConnection.mockResolvedValueOnce({
      ok: false, code: 'UNREACHABLE', message: 'connection failed: ' + url, jobInfo: null,
    });
    page();
    fireEvent.click(screen.getByRole('button', { name: language === 'ru' ? 'Проверить подключение' : 'Test connection' }));
    expect((await screen.findByText(expected)).closest('.ant-notification-notice')).toBeInTheDocument();
    expect(screen.queryByText(/UNREACHABLE|connection failed/)).not.toBeInTheDocument();
    if (loopbackHint) expect(screen.getByText(loopbackHint)).toBeInTheDocument();
    else expect(screen.queryByText(/127\.0\.0\.1/)).not.toBeInTheDocument();
  });

  it.each([
    ['en', 'Set the HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL environment variable'],
    ['ru', 'Задайте переменную окружения HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL'],
  ])('explains missing callback URL in %s without an error code', async (language, expected) => {
    await i18n.changeLanguage(language);
    update.mockRejectedValueOnce(new ApiRequestError(
      'validation_error: CALLBACK completion requires a public-base-url reachable from the external system; use polling mode otherwise',
      'validation_error', [], 400));
    page();
    fireEvent.click(screen.getByRole('button', { name: language === 'ru' ? 'Изменить' : 'Edit' }));
    fireEvent.click(screen.getByRole('button', { name: language === 'ru' ? 'Сохранить' : 'Save' }));
    expect(await screen.findByText(new RegExp(expected))).toBeInTheDocument();
    expect(screen.queryByText(/validation_error:/)).not.toBeInTheDocument();
  });

  it('opens inbound instructions when callback mode is selected for a new adapter', async () => {
    page();
    fireEvent.click(screen.getByRole('button', { name: /Add adapter/ }));
    fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Result receipt mode' }));
    fireEvent.click(await screen.findByText('Inbound request', { selector: '.ant-select-item-option-content' }));
    expect(screen.getByRole('tab', { name: 'Inbound request' })).toHaveAttribute('aria-selected', 'true');
    expect(screen.getByText(/When you click Create, HGSDLC generates a callback token/)).toBeInTheDocument();
    expect(screen.getByText(/Authorization: Bearer hgdcb_AbC123/)).toBeInTheDocument();
  });

  it.each([
    ['ru', 'Недостаточно прав для управления внешними проверками в этом проекте.'],
    ['en', 'You do not have permission to manage external gates in this project.'],
  ])('localizes a forbidden adapter request in %s', async (language, expected) => {
    await i18n.changeLanguage(language);
    testConnection.mockRejectedValueOnce(new ApiRequestError(
      'forbidden: PRODUCT_OWNER cannot manage external gates', 'forbidden', [], 403));
    page();
    fireEvent.click(screen.getByRole('button', { name: language === 'ru' ? 'Проверить подключение' : 'Test connection' }));
    expect((await screen.findByText(expected)).closest('.ant-notification-notice')).toBeInTheDocument();
    expect(screen.queryByText(/PRODUCT_OWNER cannot manage external gates/)).not.toBeInTheDocument();
  });

  it('warns while editing only when the completion mode changes', async () => {
    page();
    fireEvent.click(screen.getByRole('button', { name: 'Edit' }));
    expect(screen.queryByText(/Changing the result receipt mode/)).not.toBeInTheDocument();
    fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Result receipt mode' }));
    fireEvent.click(await screen.findByText('Result polling', { selector: '.ant-select-item-option-content' }));
    expect(await screen.findByText(/Changing the result receipt mode/)).toBeInTheDocument();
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

  it('shows a localized deletion confirmation in Russian', async () => {
    await i18n.changeLanguage('ru');
    page();
    fireEvent.click(screen.getByRole('button', { name: 'Удалить' }));
    const dialog = await screen.findByRole('dialog');
    expect(dialog).toHaveAccessibleName('Удалить адаптер «CI»?');
    expect(within(dialog).getByText('Адаптер будет удалён из настроек проекта. Это действие нельзя отменить.')).toBeInTheDocument();
    expect(within(dialog).getByRole('button', { name: 'Удалить' })).toHaveClass('ant-btn-dangerous');
    fireEvent.click(within(dialog).getByRole('button', { name: 'Отмена' }));
    expect(remove).not.toHaveBeenCalled();
  });

  it('explains why an adapter bound to an active run cannot be deleted', async () => {
    remove.mockRejectedValueOnce(new ApiRequestError('conflict', 'conflict', [], 409));
    page();
    fireEvent.click(screen.getByRole('button', { name: 'Delete' }));
    const dialog = await screen.findByRole('dialog');
    expect(dialog).toHaveAccessibleName('Delete adapter “CI”?');
    expect(within(dialog).getByText('This adapter will be removed from the project settings. This action can’t be undone.')).toBeInTheDocument();
    fireEvent.click(within(dialog).getByRole('button', { name: 'Delete' }));
    expect(await screen.findByText(/used by an active run/)).toBeInTheDocument();
    expect(reload).not.toHaveBeenCalled();
  });

  // Фикстуры readable-validation-errors 9.4: персистентная обратная связь
  // модалки адаптера (structured + legacy), черновик цел, секрет не отображается.

  it('marks fields and keeps the draft when create fails with structured violations', async () => {
    create.mockRejectedValue(new ApiRequestError('validation_error: Check the submitted values', 'validation_error', [], 400, [
      { code: 'max_length', location: 'body', path: '/display_name', message: 'x', params: { max: 64, unit: 'characters' } },
      { code: 'invalid_text', location: 'body', path: '/config_yaml', message: 'y' },
    ]));
    page();
    fireEvent.click(screen.getByRole('button', { name: /Add adapter/ }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(within(dialog).getByLabelText('Display name'), { target: { value: 'CI cluster' } });
    fireEvent.change(within(dialog).getByLabelText('Outbound secret'), { target: { value: 'jenkins-s3cr3t' } });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Create' }));

    const alert = await within(dialog).findByRole('alert');
    expect(alert).toHaveTextContent('maximum 64 characters');
    expect(alert).toHaveTextContent('contains forbidden characters');
    await waitFor(() =>
      expect(screen.getAllByText(/maximum 64 characters/).length).toBeGreaterThanOrEqual(2),
    );
    expect(within(dialog).getByLabelText('Display name')).toHaveValue('CI cluster');
    expect(dialog).toBeInTheDocument();
    expect(alert).not.toHaveTextContent('jenkins-s3cr3t');
    for (const explain of document.querySelectorAll('.ant-form-item-explain')) {
      expect(explain.textContent).not.toContain('jenkins-s3cr3t');
    }
  });

  it('shows an unknown legacy message verbatim and keeps the adapter draft', async () => {
    update.mockRejectedValue(new ApiRequestError('bad_request: Jenkins job path must be folder/job-name', 'bad_request', [
      'Jenkins job path must be folder/job-name',
    ], 400));
    page();
    fireEvent.click(screen.getByRole('button', { name: 'Edit' }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(within(dialog).getByLabelText('Outbound secret'), { target: { value: 'jenkins-s3cr3t' } });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));

    const alert = await within(dialog).findByRole('alert');
    expect(alert).toHaveTextContent('Jenkins job path must be folder/job-name');
    expect(within(dialog).getByLabelText('Display name')).toHaveValue(adapter.display_name);
    expect(alert).not.toHaveTextContent('jenkins-s3cr3t');
  });
});
