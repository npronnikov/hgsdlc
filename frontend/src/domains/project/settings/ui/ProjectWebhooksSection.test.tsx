import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import i18n from 'i18next';
import { beforeEach, expect, it, vi } from 'vitest';
import en from '@shared/i18n/locales/en.json';
import {
  getProjectWebhookSettings,
  listProjectOutboundWebhooks,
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
