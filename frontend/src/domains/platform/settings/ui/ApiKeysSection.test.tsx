import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import i18n, { initI18n } from '../../../../shared/i18n';
import { ApiKeysSection } from './ApiKeysSection';

initI18n();

const api = vi.hoisted(() => ({
  listApiKeys: vi.fn(),
  listApiKeyUsers: vi.fn(),
  listActiveProjects: vi.fn(),
  createApiKey: vi.fn(),
  revokeApiKey: vi.fn(),
  updateApiKeyProjects: vi.fn(),
}));
const session = vi.hoisted(() => ({ user: { permissions: { users_manage: true } } }));
const errorFrom = vi.hoisted(() => vi.fn());

vi.mock('../api', () => api);
vi.mock('../api/settingsApi', () => api);
vi.mock('@shared/index', async (importOriginal) => ({
  ...await importOriginal<typeof import('@shared/index')>(),
  useAuth: () => session,
  message: { errorFrom, success: vi.fn(), error: vi.fn() },
}));

const actor = '40000000-0000-4000-8000-000000000001';
const project = '10000000-0000-4000-8000-000000000001';

async function openForm() {
  render(<ApiKeysSection readOnly={false} />);
  fireEvent.click(await screen.findByRole('button', { name: 'New API key' }));
  const dialog = within(await screen.findByRole('dialog'));
  fireEvent.change(dialog.getByLabelText('Name'), { target: { value: 'test-key' } });
  const expiry = dialog.getByLabelText('Expires at');
  fireEvent.focus(expiry);
  fireEvent.change(expiry, { target: { value: '2037-01-01 10:00:00' } });
  fireEvent.keyDown(expiry, { key: 'Enter', code: 'Enter', keyCode: 13 });
  const submit = dialog.getByRole('button', { name: 'Generate' });
  expect(submit).toBeDisabled();
  fireEvent.mouseDown(dialog.getByRole('combobox', { name: 'Allowed projects' }));
  fireEvent.click(await screen.findByText(`App (${project})`, { selector: '.ant-select-item-option-content' }));
  return { dialog, submit };
}

describe('ApiKeysSection', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    session.user.permissions.users_manage = true;
    api.listApiKeys.mockResolvedValue([]);
    api.listActiveProjects.mockResolvedValue([{ id: project, name: 'App' }]);
    api.listApiKeyUsers.mockResolvedValue([
      { id: actor, username: 'nick', enabled: true },
      { id: 'inactive', username: 'disabled', enabled: false },
    ]);
    api.createApiKey.mockResolvedValue({ api_key: 'fixture-secret' });
    const headerRoot = document.createElement('div');
    headerRoot.id = 'hg-header-actions-root';
    document.body.appendChild(headerRoot);
  });

  afterEach(async () => {
    cleanup();
    document.getElementById('hg-header-actions-root')?.remove();
    await i18n.changeLanguage('en');
  });

  it('opens key creation from the API keys list', async () => {
    const user = userEvent.setup();
    render(<ApiKeysSection readOnly={false} />);

    const createButton = screen.getByRole('button', { name: 'New API key' });
    expect(createButton.parentElement).toContainElement(screen.getByRole('heading', { name: 'API keys' }));
    expect(document.getElementById('hg-header-actions-root')).not.toContainElement(createButton);
    await user.click(createButton);

    expect(within(await screen.findByRole('dialog')).getByText('Generate API Key')).toBeInTheDocument();
  });

  it('disables creation when settings are read only', async () => {
    render(<ApiKeysSection readOnly />);
    expect(screen.getByRole('button', { name: 'New API key' })).toBeDisabled();
  });

  it.each(['USER', 'SYSTEM'])('issues %s with only the selected actor and projects', async (type) => {
    const { dialog, submit } = await openForm();
    expect(dialog.queryByText(/operations/i)).not.toBeInTheDocument();
    fireEvent.click(dialog.getByRole('radio', { name: 'User' }));
    expect(submit).toBeDisabled();
    fireEvent.mouseDown(dialog.getByRole('combobox', { name: 'Acting user' }));
    expect(screen.queryByText('disabled')).not.toBeInTheDocument();
    fireEvent.click(await screen.findByText('nick', { selector: '.ant-select-item-option-content' }));
    if (type === 'SYSTEM') {
      fireEvent.click(dialog.getByRole('radio', { name: 'System' }));
      expect(dialog.queryByText(/MCP/)).not.toBeInTheDocument();
      expect(dialog.queryByLabelText('Acting user')).not.toBeInTheDocument();
      fireEvent.click(dialog.getByRole('radio', { name: 'User' }));
      expect(submit).toBeDisabled();
      fireEvent.click(dialog.getByRole('radio', { name: 'System' }));
    }
    fireEvent.click(submit);
    await waitFor(() => expect(api.createApiKey).toHaveBeenCalledWith({
      key_type: type,
      ...(type === 'USER' ? { actor_user_id: actor } : {}),
      name: 'test-key',
      expires_at: expect.stringMatching(/^2037-/),
      allowed_project_ids: [project],
    }));
    expect(await screen.findByText('fixture-secret')).toBeInTheDocument();
    expect(api.createApiKey).toHaveBeenCalledTimes(1);
    if (type === 'USER') {
      expect(screen.getByText('HG_BASE_URL')).toBeInTheDocument();
      expect(screen.getByText('HG_API_KEY')).toBeInTheDocument();
      expect(screen.getByText(window.location.origin)).toBeInTheDocument();
    } else {
      expect(screen.queryByText(/MCP/)).not.toBeInTheDocument();
      expect(screen.getByText(/POST .*runs\/launch/)).toBeInTheDocument();
      expect(screen.getByText(/GET .*runs\/\{run_id\}/)).toBeInTheDocument();
    }
    fireEvent.click(screen.getByRole('button', { name: "I've copied it" }));
    await waitFor(() => expect(screen.queryByText('fixture-secret')).not.toBeInTheDocument());
  });

  it('shows the saved ID of a deleted user and the revocation date of a legacy key', async () => {
    const revoked = '2026-01-01T10:00:00Z';
    api.listApiKeys.mockResolvedValue([
      { id: 'k', name: 'Agent', key_type: 'USER', actor_user_id: 'deleted-id', created_by: 'issuer' },
      { id: 'old', name: 'Old', key_type: null, revoked_at: revoked },
    ]);
    render(<ApiKeysSection readOnly={false} />);
    expect(await screen.findByText('deleted-id')).toBeInTheDocument();
    expect(screen.getByText('issuer')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('switch'));
    const row = within(screen.getByText('Old').closest('tr')!);
    expect(row.getByText('Revoked')).toBeInTheDocument();
    expect(row.getByText(new Date(revoked).toLocaleString())).toBeInTheDocument();
    expect(row.queryByRole('button')).not.toBeInTheDocument();
  });

  it('keeps the form open without revealing a key when the account becomes unavailable', async () => {
    const error = new Error('Inactive actor');
    api.createApiKey.mockRejectedValueOnce(error);
    const { dialog, submit } = await openForm();
    fireEvent.click(dialog.getByRole('radio', { name: 'User' }));
    fireEvent.mouseDown(dialog.getByRole('combobox', { name: 'Acting user' }));
    fireEvent.click(await screen.findByText('nick', { selector: '.ant-select-item-option-content' }));
    fireEvent.click(submit);
    await waitFor(() => expect(errorFrom).toHaveBeenCalledWith(error, 'Failed to create API key'));
    expect(dialog.getByText('Generate API Key')).toBeInTheDocument();
    expect(screen.queryByText('fixture-secret')).not.toBeInTheDocument();
  });

  it('edits the project selection without resubmitting actor fields', async () => {
    api.listApiKeys.mockResolvedValue([
      { id: 'key', name: 'Agent', key_type: 'USER', actor_user_id: actor, allowed_project_ids: [project] },
    ]);
    render(<ApiKeysSection readOnly={false} />);
    const row = within((await screen.findByText('Agent')).closest('tr')!);
    fireEvent.click(row.getByRole('button', { name: 'Edit allowed projects' }));
    const dialog = within(await screen.findByRole('dialog'));
    expect(dialog.queryByRole('radio')).not.toBeInTheDocument();
    fireEvent.click(dialog.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(api.updateApiKeyProjects).toHaveBeenCalledWith('key', [project]));
  });

  it('requires users_manage to issue keys', async () => {
    session.user.permissions.users_manage = false;
    render(<ApiKeysSection readOnly={false} />);
    expect(screen.getByRole('button', { name: 'New API key' })).toBeDisabled();
    expect(api.listApiKeyUsers).not.toHaveBeenCalled();
  });
});
