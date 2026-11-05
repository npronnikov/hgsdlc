import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import i18n from 'i18next';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import en from '@shared/i18n/locales/en.json';
import ru from '@shared/i18n/locales/ru.json';
import { ApiRequestError } from '@shared/index';
import {
  getProjectWebhookSettings,
  listProjectOutboundWebhooks,
  saveProjectOutboundWebhook,
  updateProjectWebhookSettings,
} from '../api/projectWebhooksApi';
import { ProjectWebhooksSection } from './ProjectWebhooksSection';

vi.mock('@app/shell', () => ({ HeaderActionsPortal: ({ children }: { children: React.ReactNode }) => <>{children}</> }));
vi.mock('../api/projectWebhooksApi', () => ({
  getProjectWebhookSettings: vi.fn(),
  listProjectOutboundWebhooks: vi.fn(),
  updateProjectWebhookSettings: vi.fn(),
  saveProjectOutboundWebhook: vi.fn(),
  deleteProjectOutboundWebhook: vi.fn(),
}));
vi.mock('@shared/index', async () => ({
  ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  message: { success: vi.fn(), errorFrom: vi.fn() },
}));

beforeEach(async () => {
  vi.clearAllMocks();
  await i18n.changeLanguage('en');
  vi.mocked(getProjectWebhookSettings).mockResolvedValue({ outbound_enabled: false });
  vi.mocked(listProjectOutboundWebhooks).mockResolvedValue([]);
  vi.mocked(updateProjectWebhookSettings).mockResolvedValue({ outbound_enabled: true });
});

afterEach(async () => {
  await i18n.changeLanguage('en');
});

const webhook = {
  id: 'hook-a',
  name: 'build-finished',
  display_name: 'Build finished',
  event: 'RUN_COMPLETED',
  method: 'POST',
  url: 'https://example.test/webhook',
  header_name: 'Authorization',
  token_masked: true,
  created_at: '2026-10-20T10:00:00Z',
};

it('saves the switch for the selected project', async () => {
  render(<ProjectWebhooksSection projectId="project-a" readOnly={false} />);
  const toggle = await screen.findByRole('switch', { name: en.projectSettings.webhooks.outboundHook });
  await waitFor(() => expect(toggle).not.toBeChecked());
  fireEvent.click(toggle);
  fireEvent.click(screen.getByRole('button', { name: en.common.save }));
  await waitFor(() => expect(updateProjectWebhookSettings)
    .toHaveBeenCalledWith('project-a', { outbound_enabled: true }));
});

it('does not allow edits without project settings permission', async () => {
  render(<ProjectWebhooksSection projectId="project-a" readOnly />);
  expect(await screen.findByRole('switch', { name: en.projectSettings.webhooks.outboundHook })).toBeDisabled();
  expect(screen.getByRole('button', { name: en.projectSettings.webhooks.addOutgoingHook })).toBeDisabled();
});

it('shows a plus icon on the add button and removes the duplicate table title', async () => {
  await i18n.changeLanguage('ru');
  vi.mocked(listProjectOutboundWebhooks).mockResolvedValue([webhook]);
  render(<ProjectWebhooksSection projectId="project-a" readOnly={false} />);

  const addButton = screen.getByRole('button', { name: ru.projectSettings.webhooks.addOutgoingHook });
  expect(addButton.querySelector('.anticon-plus')).toBeInTheDocument();
  await screen.findByText(webhook.name);
  expect(screen.queryByText(ru.projectSettings.webhooks.outgoingHooks, { selector: '.ant-table-title' })).not.toBeInTheDocument();
  expect(screen.queryByRole('columnheader', { name: ru.projectSettings.webhooks.header })).not.toBeInTheDocument();
  expect(screen.queryByRole('columnheader', { name: ru.projectSettings.webhooks.headerValue })).not.toBeInTheDocument();
});

it('opens read-only webhook details from the table, including masked header value', async () => {
  vi.mocked(listProjectOutboundWebhooks).mockResolvedValue([webhook]);
  render(<ProjectWebhooksSection projectId="project-a" readOnly />);
  await screen.findByText(webhook.name);

  fireEvent.click(screen.getByRole('button', { name: `View webhook ${webhook.name}` }));
  const dialog = await screen.findByRole('dialog');
  expect(dialog).toHaveAccessibleName(`Webhook: ${webhook.name}`);
  expect(within(dialog).getByText(webhook.display_name)).toBeInTheDocument();
  expect(within(dialog).getByText(webhook.url)).toBeInTheDocument();
  expect(within(dialog).getByText(webhook.header_name)).toBeInTheDocument();
  expect(within(dialog).getByText(en.projectSettings.webhooks.masked)).toBeInTheDocument();
  expect(within(dialog).queryByRole('textbox')).not.toBeInTheDocument();
  fireEvent.click(within(dialog).getByText(en.common.close));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
});

// Фикстуры readable-validation-errors 9.4: персистентная обратная связь
// модалки вебхука (structured + legacy), черновик цел, секрет не отображается.

async function openEditDialogWithToken(token: string) {
  vi.mocked(listProjectOutboundWebhooks).mockResolvedValue([webhook]);
  render(<ProjectWebhooksSection projectId="project-a" readOnly={false} />);
  await screen.findByText(webhook.name);
  fireEvent.click(screen.getByRole('button', { name: en.common.edit }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.change(within(dialog).getByLabelText(en.projectSettings.webhooks.headerValue), {
    target: { value: token },
  });
  return dialog;
}

it('marks fields and keeps the draft when save fails with structured violations', async () => {
  vi.mocked(saveProjectOutboundWebhook).mockRejectedValue(
    new ApiRequestError('validation_error: Check the submitted values', 'validation_error', [], 400, [
      { code: 'invalid_format', location: 'body', path: '/url', message: 'bad url' },
      { code: 'max_length', location: 'body', path: '/name', message: 'bad name', params: { max: 50, unit: 'characters' } },
    ]),
  );
  const dialog = await openEditDialogWithToken('sup3r-secret-token');
  fireEvent.change(within(dialog).getByLabelText('URL'), { target: { value: 'ht tp://bad url' } });
  fireEvent.click(within(dialog).getByRole('button', { name: en.common.save }));

  const alert = await within(dialog).findByRole('alert');
  expect(alert).toHaveTextContent('has an invalid format');
  expect(alert).toHaveTextContent('maximum 50 characters');
  // нарушения размечены на полях, черновик цел, модалка открыта
  expect(within(dialog).getByLabelText('URL')).toHaveValue('ht tp://bad url');
  expect(within(dialog).getByLabelText(en.projectSettings.webhooks.name)).toHaveValue(webhook.name);
  await waitFor(() =>
    expect(screen.getAllByText(/has an invalid format/).length).toBeGreaterThanOrEqual(2),
  );
  // секрет не попадает в диагностику
  expect(alert).not.toHaveTextContent('sup3r-secret-token');
  for (const explain of document.querySelectorAll('.ant-form-item-explain')) {
    expect(explain.textContent).not.toContain('sup3r-secret-token');
  }
});

it('shows an unknown legacy message verbatim and keeps the dialog open', async () => {
  vi.mocked(saveProjectOutboundWebhook).mockRejectedValue(
    new ApiRequestError('conflict: Webhook endpoint is not reachable', 'conflict', [
      'Webhook endpoint is not reachable',
    ], 409),
  );
  const dialog = await openEditDialogWithToken('sup3r-secret-token');
  fireEvent.click(within(dialog).getByRole('button', { name: en.common.save }));

  const alert = await within(dialog).findByRole('alert');
  expect(alert).toHaveTextContent('Webhook endpoint is not reachable');
  expect(within(dialog).getByLabelText('URL')).toHaveValue(webhook.url);
  expect(alert).not.toHaveTextContent('sup3r-secret-token');
});
