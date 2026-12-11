import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { i18n, message } from '@shared/index';
import { listUserActivitySettings, updateUserActivityCategory } from '../api';
import type { ActivityCategorySettings } from '@domains/activity';
import { UserActivitySettingsSection } from './UserActivitySettingsSection';

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return { ...actual, apiRequest: vi.fn() };
});
vi.mock('../api', () => ({
  listUserActivitySettings: vi.fn(),
  updateUserActivityCategory: vi.fn(),
}));

const listMock = vi.mocked(listUserActivitySettings);
const updateMock = vi.mocked(updateUserActivityCategory);

function settings(key: string, enabled: boolean, retentionDays: number): ActivityCategorySettings {
  return {
    key: key as ActivityCategorySettings['key'], enabled, retention_days: retentionDays,
    enabled_overridden: false, retention_overridden: false, default_enabled: enabled, default_retention_days: retentionDays,
  };
}

describe('UserActivitySettingsSection', () => {
  beforeEach(async () => {
    await i18n.changeLanguage('en');
    listMock.mockReset();
    updateMock.mockReset();
    vi.spyOn(message, 'success').mockImplementation(() => undefined);
    vi.spyOn(message, 'errorFrom').mockImplementation(() => undefined);
    listMock.mockResolvedValue([
      settings('auth', true, 365), settings('user_mutation', true, 90), settings('scheduler_mutation', true, 90),
      settings('assistant', true, 90), settings('user_view', false, 90), settings('secret_view', true, 365),
      settings('admin', true, 365), settings('export', true, 365), settings('api_key_used', true, 365),
      settings('system', true, 365),
    ]);
    updateMock.mockImplementation(async (key, patch) => ({
      ...settings(key, true, 90), ...patch, enabled_overridden: patch.enabled !== undefined, retention_overridden: patch.retention_days !== undefined,
    }));
  });

  it('shows a row per switchable journal type with its default state', async () => {
    render(<UserActivitySettingsSection />);

    const rows = await screen.findAllByTestId('settings-user-activity-row');
    expect(rows).toHaveLength(10);
    const pageViews = rows.find((row) => within(row).queryByText('Page views'))!;
    expect(within(pageViews).getByText('user_view · default: off, 90 days')).toBeInTheDocument();
    expect(within(pageViews).getByRole('switch')).not.toBeChecked();
    expect(within(pageViews).getByRole('spinbutton')).toHaveValue('90');
  });

  it('lists the system events category last with its default state', async () => {
    render(<UserActivitySettingsSection />);

    const rows = await screen.findAllByTestId('settings-user-activity-row');
    const system = rows.find((row) => within(row).queryByText('System events'))!;
    expect(rows.at(-1)).toBe(system);
    expect(within(system).getByText('system · default: on, 365 days')).toBeInTheDocument();
    expect(within(system).getByRole('switch')).toBeChecked();
    expect(within(system).getByRole('switch')).toBeEnabled();
    expect(within(system).getByRole('spinbutton')).toBeEnabled();
  });

  it('locks the switch and the retention of a mandatory category and says why', async () => {
    listMock.mockResolvedValue([
      { ...settings('auth', true, 365), mandatory: true },
      { ...settings('admin', true, 365), mandatory: false },
    ]);
    render(<UserActivitySettingsSection />);

    const rows = await screen.findAllByTestId('settings-user-activity-row');
    const auth = rows.find((row) => within(row).queryByText('Sign-in and sign-out'))!;
    const admin = rows.find((row) => within(row).queryByText('Administrator actions'))!;
    const mandatoryHint = 'Mandatory type: it cannot be switched off, and its retention period is set in the configuration and cannot be changed here.';
    expect(within(auth).getByText(mandatoryHint)).toBeInTheDocument();
    expect(within(auth).getByRole('switch')).toBeChecked();
    expect(within(auth).getByRole('switch')).toBeDisabled();
    expect(within(auth).getByRole('spinbutton')).toBeDisabled();
    expect(within(auth).getByRole('spinbutton')).toHaveValue('365');
    // заблокированные поля не отправляют ничего
    fireEvent.click(within(auth).getByRole('switch'));
    fireEvent.change(within(auth).getByRole('spinbutton'), { target: { value: '30' } });
    fireEvent.blur(within(auth).getByRole('spinbutton'));
    expect(updateMock).not.toHaveBeenCalled();
    // соседний обычный тип остаётся редактируемым, с прежней подсказкой о дефолте
    expect(within(admin).queryByText(mandatoryHint)).toBeNull();
    expect(within(admin).getByText('admin · default: on, 365 days')).toBeInTheDocument();
    expect(within(admin).getByRole('switch')).toBeEnabled();
    expect(within(admin).getByRole('spinbutton')).toBeEnabled();
  });

  it('still lets a mandatory category that is off be switched on', async () => {
    listMock.mockResolvedValue([{ ...settings('user_view', false, 90), mandatory: true }]);
    render(<UserActivitySettingsSection />);

    const row = (await screen.findAllByTestId('settings-user-activity-row'))[0]!;
    // сервер отвергает только выключение обязательного типа: выключенный ещё можно включить
    expect(within(row).getByRole('switch')).not.toBeChecked();
    expect(within(row).getByRole('switch')).toBeEnabled();
    expect(within(row).getByText('Mandatory type: it cannot be switched off, and its retention period is set in the configuration and cannot be changed here.')).toBeInTheDocument();
    // срок заблокирован и у выключенного обязательного типа
    expect(within(row).getByRole('spinbutton')).toBeDisabled();

    fireEvent.click(within(row).getByRole('switch'));

    await waitFor(() => expect(updateMock).toHaveBeenCalledWith('user_view', { enabled: true }));
  });

  it('explains the lock of a mandatory type in Russian', async () => {
    await i18n.changeLanguage('ru');
    listMock.mockResolvedValue([{ ...settings('auth', true, 365), mandatory: true }, settings('system', true, 365)]);
    render(<UserActivitySettingsSection />);

    const rows = await screen.findAllByTestId('settings-user-activity-row');
    const auth = rows.find((row) => within(row).queryByText('Вход и выход'))!;
    expect(within(auth).getByText('Обязательный тип: его нельзя выключить, а срок хранения задан конфигурацией и не меняется здесь.')).toBeInTheDocument();
    expect(within(auth).getByRole('switch')).toBeDisabled();
    expect(within(auth).getByRole('spinbutton')).toBeDisabled();
    // тип, у которого перевод найден, назван по-русски, а не английским фолбэком
    expect(within(rows.find((row) => within(row).queryByText('Системные события'))!).getByText('system · по умолчанию: вкл, 365 дн')).toBeInTheDocument();
  });

  it('does not offer to switch on a type whose recording is not implemented', async () => {
    listMock.mockResolvedValue([{ ...settings('user_view', false, 90), capture_available: false }]);

    render(<UserActivitySettingsSection />);

    const row = (await screen.findAllByTestId('settings-user-activity-row'))[0]!;
    expect(within(row).getByText('Recording of this type is not implemented yet, so it cannot be switched on')).toBeInTheDocument();
    expect(within(row).getByRole('switch')).toBeDisabled();
    expect(within(row).getByRole('spinbutton')).toBeDisabled();
  });

  it('switches a type on immediately and marks it overridden', async () => {
    render(<UserActivitySettingsSection />);
    const rows = await screen.findAllByTestId('settings-user-activity-row');
    const pageViews = rows.find((row) => within(row).queryByText('Page views'))!;

    fireEvent.click(within(pageViews).getByRole('switch'));

    await waitFor(() => expect(updateMock).toHaveBeenCalledWith('user_view', { enabled: true }));
    expect(await within(pageViews).findByText('overridden')).toBeInTheDocument();
    expect(within(pageViews).getByRole('switch')).toBeChecked();
    expect(message.success).toHaveBeenCalled();
  });

  it('sends the retention period once the field loses focus', async () => {
    render(<UserActivitySettingsSection />);
    const rows = await screen.findAllByTestId('settings-user-activity-row');
    const secrets = rows.find((row) => within(row).queryByText('Secret views'))!;
    const input = within(secrets).getByRole('spinbutton');

    fireEvent.change(input, { target: { value: '30' } });
    expect(updateMock).not.toHaveBeenCalled();
    fireEvent.blur(input);

    await waitFor(() => expect(updateMock).toHaveBeenCalledWith('secret_view', { retention_days: 30 }));
  });

  it('ignores a retention period that leaves the allowed range', async () => {
    render(<UserActivitySettingsSection />);
    const rows = await screen.findAllByTestId('settings-user-activity-row');
    const input = within(rows.find((row) => within(row).queryByText('Secret views'))!).getByRole('spinbutton');

    fireEvent.change(input, { target: { value: '0' } });
    fireEvent.blur(input);

    expect(updateMock).not.toHaveBeenCalled();
  });

  it('reports a failed change instead of pretending it was saved', async () => {
    updateMock.mockRejectedValue(new Error('forbidden'));
    render(<UserActivitySettingsSection />);
    const rows = await screen.findAllByTestId('settings-user-activity-row');
    const row = rows.find((item) => within(item).queryByText('Page views'))!;

    fireEvent.click(within(row).getByRole('switch'));

    await waitFor(() => expect(message.errorFrom).toHaveBeenCalled());
    expect(within(row).getByRole('switch')).not.toBeChecked();
    expect(message.success).not.toHaveBeenCalled();
  });
});
