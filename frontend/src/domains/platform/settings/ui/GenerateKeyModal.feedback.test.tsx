/**
 * Фикстуры readable-validation-errors 9.4: персистентная обратная связь
 * модалки генерации API-ключа (structured + legacy), черновик цел,
 * секрет не показывается при отказе.
 */

import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import i18n from 'i18next';

import { ApiRequestError } from '@shared/index';
import en from '@shared/i18n/locales/en.json';
import { createApiKey, listActiveProjects } from '../hooks';
import { GenerateKeyModal } from './GenerateKeyModal';

vi.mock('../hooks', () => ({
  createApiKey: vi.fn(),
  listActiveProjects: vi.fn(),
}));
vi.mock('@shared/index', async () => ({
  ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  message: { success: vi.fn(), error: vi.fn(), errorFrom: vi.fn() },
}));

async function openFilledModal(user: ReturnType<typeof userEvent.setup>): Promise<void> {
  render(
    <GenerateKeyModal open onClose={vi.fn()} onCreated={vi.fn()} readOnly={false} />,
  );
  await user.type(screen.getByPlaceholderText(en.settingsPage.ciPipelineKeyPlaceholder), 'ci-pipeline');
  await user.click(screen.getByRole('combobox'));
  await user.click(await screen.findByText('Project A (project-a)'));
  await user.type(
    screen.getByLabelText(en.settingsPage.expiresAt),
    '2026-12-31 10:00:00{Enter}',
  );
}

beforeEach(async () => {
  vi.clearAllMocks();
  await i18n.changeLanguage('en');
  vi.mocked(listActiveProjects).mockResolvedValue([{ id: 'project-a', name: 'Project A' }]);
});

describe('GenerateKeyModal feedback', () => {
  it('marks the name field and keeps the draft on structured violations', async () => {
    const user = userEvent.setup();
    vi.mocked(createApiKey).mockRejectedValue(
      new ApiRequestError('validation_error: Check the submitted values', 'validation_error', [], 400, [
        { code: 'max_length', location: 'body', path: '/name', message: 'x', params: { max: 64, unit: 'characters' } },
      ]),
    );
    await openFilledModal(user);
    await user.click(screen.getByRole('button', { name: en.settingsPage.generate }));

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('maximum 64 characters');
    await waitFor(() =>
      expect(screen.getAllByText(/maximum 64 characters/).length).toBeGreaterThanOrEqual(2),
    );
    // черновик цел, модалка открыта, «успеха» нет
    expect(screen.getByPlaceholderText(en.settingsPage.ciPipelineKeyPlaceholder)).toHaveValue('ci-pipeline');
    expect(screen.getByRole('button', { name: en.settingsPage.generate })).toBeInTheDocument();
  });

  it('shows an unknown legacy message verbatim in the persistent summary', async () => {
    const user = userEvent.setup();
    vi.mocked(createApiKey).mockRejectedValue(
      new ApiRequestError('conflict: API key name is reserved', 'conflict', [
        'API key name is reserved',
      ], 409),
    );
    await openFilledModal(user);
    await user.click(screen.getByRole('button', { name: en.settingsPage.generate }));

    const dialog = await screen.findByRole('dialog');
    const alert = await within(dialog).findByRole('alert');
    expect(alert).toHaveTextContent('API key name is reserved');
    expect(screen.getByPlaceholderText(en.settingsPage.ciPipelineKeyPlaceholder)).toHaveValue('ci-pipeline');
  });
});
