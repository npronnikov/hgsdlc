import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import i18n from 'i18next';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import en from '@shared/i18n/locales/en.json';
import ru from '@shared/i18n/locales/ru.json';
import {
  getProjectWebhookSettings,
  listProjectOutboundWebhooks,
  resumeProjectOutboundWebhook,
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
  resumeProjectOutboundWebhook: vi.fn(),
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
  paused_deliveries_count: 0,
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

it('shows paused deliveries and refreshes the list after explicit resume', async () => {
  vi.mocked(listProjectOutboundWebhooks).mockResolvedValueOnce([{ ...webhook, paused_deliveries_count: 2 }])
    .mockResolvedValueOnce([webhook]);
  vi.mocked(resumeProjectOutboundWebhook).mockResolvedValue({ resumed_count: 2 });
  render(<ProjectWebhooksSection projectId="project-a" readOnly={false} />);
  expect(await screen.findByText(`2 · ${en.projectSettings.webhooks.secretUnavailable}`)).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: en.projectSettings.webhooks.resumeDeliveries }));
  await waitFor(() => expect(resumeProjectOutboundWebhook).toHaveBeenCalledWith('project-a', webhook.id));
  await waitFor(() => expect(screen.queryByRole('button', { name: en.projectSettings.webhooks.resumeDeliveries })).not.toBeInTheDocument());
});

it('allows viewing and refreshing paused deliveries without edit permission', async () => {
  vi.mocked(listProjectOutboundWebhooks).mockResolvedValue([{ ...webhook, paused_deliveries_count: 3 }]);
  render(<ProjectWebhooksSection projectId="project-a" readOnly />);
  expect(await screen.findByText(`3 · ${en.projectSettings.webhooks.secretUnavailable}`)).toBeInTheDocument();
  expect(screen.getByRole('button', { name: en.projectSettings.webhooks.resumeDeliveries })).toBeDisabled();
  fireEvent.click(screen.getByRole('button', { name: en.common.refresh }));
  await waitFor(() => expect(listProjectOutboundWebhooks).toHaveBeenCalledTimes(2));
  expect(resumeProjectOutboundWebhook).not.toHaveBeenCalled();
});

it('allows explicitly clearing a token while retaining the configured header name', async () => {
  vi.mocked(listProjectOutboundWebhooks).mockResolvedValue([webhook]);
  vi.mocked(saveProjectOutboundWebhook).mockResolvedValue({ ...webhook, token_masked: false });
  render(<ProjectWebhooksSection projectId="project-a" readOnly={false} />);
  await screen.findByText(webhook.name);
  fireEvent.click(screen.getByRole('button', { name: en.common.edit }));
  const dialog = await screen.findByRole('dialog');
  expect(within(dialog).getByPlaceholderText(en.projectSettings.webhooks.leaveEmptyToClear)).toHaveValue('');
  fireEvent.click(within(dialog).getByRole('button', { name: en.common.save }));
  await waitFor(() => expect(saveProjectOutboundWebhook).toHaveBeenCalledWith('project-a', expect.objectContaining({
    header_name: webhook.header_name,
    token: '',
  }), webhook.id));
});
