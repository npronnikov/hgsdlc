import { render, screen, waitFor, fireEvent } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { UserFormSection } from './UserFormSection';

import type { RoleCatalog } from '@shared/auth/types';
const auth = vi.hoisted(() => ({
  user: { username: 'admin', roles: ['ADMIN'], permissions: { users_manage: true } },
  roleCatalog: null as RoleCatalog | null,
  roleCatalogLoading: false,
  roleCatalogError: null as string | null,
  reloadRoleCatalog: vi.fn(),
}));
vi.mock('@shared/index', async () => ({ ...await vi.importActual<typeof import('@shared/index')>('@shared/index'), useAuth: () => auth }));
const serverCatalog: RoleCatalog = {
  roles: ['TEAM_MEMBER', 'DEV', 'QA', 'SA', 'FUTURE_SERVER_ROLE'].map((id) => ({ id, scope: 'team', label: id === 'FUTURE_SERVER_ROLE' ? 'Future server role' : id, category: 'member' })),
  assignments: { global_roles: [], team_roles: ['TEAM_MEMBER', 'DEV', 'QA', 'SA', 'FUTURE_SERVER_ROLE'], approval_assignees: ['DEV'], approval_reviewers: ['QA'], human_input_roles: ['SA'] },
  defaults: { approval_assignee: 'DEV', human_input_roles: ['SA'] },
  constraints: { reviewers_exclude_assignee: true },
};
beforeEach(() => { auth.roleCatalog = serverCatalog; auth.roleCatalogError = null; auth.reloadRoleCatalog.mockReset(); });

const teamOptions = [{ value: 'team-1', label: 'Core team' }];

describe('UserFormSection', () => {
  const createProps = {
    editingUser: null,
    open: true,
    submitting: false,
    teamOptions,
    defaultAccountType: 'team' as const,
    defaultTeamId: 'team-1',
    isSelf: () => false,
    onSubmit: vi.fn(),
    onClose: vi.fn(),
  };

  it.each(['alice', 'alice.smith', 'alice_smith', 'AlIcE_SmItH'])('allows the new login %s', async (username) => {
    const onSubmit = vi.fn().mockResolvedValue(undefined);
    render(<UserFormSection {...createProps} onSubmit={onSubmit} />);
    expect(screen.getByText('Use 1–64 characters: A–Z, 0–9, and single dots or underscores between parts.')).toBeInTheDocument();
    fireEvent.change(screen.getByLabelText('Username'), { target: { value: username } });
    fireEvent.change(screen.getByLabelText('Display name'), { target: { value: 'Alice' } });
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'secret1' } });
    await userEvent.click(screen.getByLabelText('Team role'));
    await userEvent.click(await screen.findByText('TEAM_MEMBER', { selector: '.ant-select-item-option-content' }));
    await userEvent.click(screen.getByRole('button', { name: 'Create' }));
    await waitFor(() => expect(onSubmit).toHaveBeenCalledWith(expect.objectContaining({ username })));
  });

  it.each([' alice', 'alice ', 'ali ce', 'алиса', 'alice-smith',
    'alice@smith', '.alice', 'alice.', 'alice..smith', '_alice', 'alice_',
    'alice__smith', 'alice._smith', 'alice_.smith', 'a'.repeat(65)])(
    'rejects the new login %s', async (username) => {
      render(<UserFormSection {...createProps} />);
      fireEvent.change(screen.getByLabelText('Username'), { target: { value: username } });
      fireEvent.blur(screen.getByLabelText('Username'));
      expect(await screen.findByText('Use 1–64 characters: A–Z, 0–9, and single dots or underscores between parts.', { selector: '.ant-form-item-explain-error' })).toBeInTheDocument();
    },
  );

  it('clears previously entered create-user fields when opening a new create dialog', async () => {
    const user = userEvent.setup();
    const props = {
      editingUser: null,
      submitting: false,
      teamOptions,
      defaultAccountType: 'team' as const,
      defaultTeamId: 'team-1',
      isSelf: () => false,
      onSubmit: vi.fn(),
      onClose: vi.fn(),
    };

    const { rerender } = render(<UserFormSection {...props} open />);

    await user.type(screen.getByLabelText('Username'), 'alice');
    await user.type(screen.getByLabelText('Display name'), 'Alice');
    await user.type(screen.getByLabelText('Password'), 'secret1');

    rerender(<UserFormSection {...props} open={false} />);
    await waitFor(() => {
      expect(screen.queryByLabelText('Username')).not.toBeInTheDocument();
    });

    rerender(<UserFormSection {...props} open />);

    expect(screen.getByLabelText('Username')).toHaveValue('');
    expect(screen.getByLabelText('Display name')).toHaveValue('');
    expect(screen.getByLabelText('Password')).toHaveValue('');
  });
});

describe('block reason', () => {
  const editing = {
    id: 'user-1', username: 'alice', display_name: 'Alice',
    team_role: 'TEAM_MEMBER', team_id: 'team-1', enabled: true,
  };
  const renderEditing = (onSubmit: ReturnType<typeof vi.fn>, user = editing) => render(
    <UserFormSection editingUser={user} open submitting={false} teamOptions={teamOptions} isSelf={() => false} onSubmit={onSubmit} onClose={vi.fn()} />,
  );

  it('offers an optional reason once the account is being disabled and submits it', async () => {
    const user = userEvent.setup();
    const onSubmit = vi.fn().mockResolvedValue(undefined);
    renderEditing(onSubmit);
    // пока учётную запись не отключают, поля причины нет
    expect(screen.queryByLabelText('Reason for blocking (optional)')).not.toBeInTheDocument();
    await user.click(screen.getByRole('switch'));
    const reason = screen.getByLabelText('Reason for blocking (optional)');
    expect(reason).not.toBeRequired();
    // e2e находит поле причины по data-testid из реестра
    expect(screen.getByTestId('user-block-reason')).toBe(reason);
    await user.type(reason, 'Left the project');
    await user.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(onSubmit).toHaveBeenCalledWith(expect.objectContaining({ enabled: false, reason: 'Left the project' })));
  });

  it('keeps the reason out of the submitted values when the account is not being disabled', async () => {
    const user = userEvent.setup();
    const onSubmit = vi.fn().mockResolvedValue(undefined);
    renderEditing(onSubmit);
    await user.click(screen.getByRole('switch'));
    await user.type(screen.getByLabelText('Reason for blocking (optional)'), 'Changed my mind');
    // переключатель вернули во включённое положение: поле причины скрыто, введённый текст не уходит
    await user.click(screen.getByRole('switch'));
    expect(screen.queryByLabelText('Reason for blocking (optional)')).not.toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(onSubmit).toHaveBeenCalledWith(expect.objectContaining({ enabled: true })));
    expect(onSubmit.mock.calls[0]?.[0]?.reason).toBeUndefined();
  });

  it('has no reason field for a disabled account', () => {
    renderEditing(vi.fn(), { ...editing, enabled: false });
    expect(screen.queryByLabelText('Reason for blocking (optional)')).not.toBeInTheDocument();
  });
});

describe('exact team role assignments', () => {
  it.each(['DEV', 'QA', 'SA'])('creates a user with one %s role and one team', async (role) => {
    const user = userEvent.setup();
    const onSubmit = vi.fn().mockResolvedValue(undefined);
    render(
      <UserFormSection
        editingUser={null}
        open
        submitting={false}
        teamOptions={teamOptions}
        defaultAccountType="team"
        defaultTeamId="team-1"
        isSelf={() => false}
        onSubmit={onSubmit}
        onClose={vi.fn()}
      />,
    );
    fireEvent.change(screen.getByLabelText('Username'), { target: { value: 'alice' } });
    fireEvent.change(screen.getByLabelText('Display name'), { target: { value: 'Alice' } });
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'secret1' } });
    await user.click(screen.getByLabelText('Team role'));
    await user.click(await screen.findByText(role, { selector: '.ant-select-item-option-content' }));
    await user.click(screen.getByRole('button', { name: 'Create' }));
    await waitFor(() => {
      expect(onSubmit).toHaveBeenCalledWith(expect.objectContaining({ team_role: role, team_id: 'team-1' }));
    });
    expect(onSubmit.mock.calls[0]?.[0]?.global_role).toBeUndefined();
  });

  it.each(['DEV', 'QA', 'SA'])('changes an existing team user to %s', async (role) => {
    const user = userEvent.setup();
    const onSubmit = vi.fn().mockResolvedValue(undefined);
    render(
      <UserFormSection
        editingUser={{
          id: 'user-1', username: 'alice', display_name: 'Alice',
          team_role: 'TEAM_MEMBER', team_id: 'team-1', enabled: true,
        }}
        open
        submitting={false}
        teamOptions={teamOptions}
        isSelf={() => false}
        onSubmit={onSubmit}
        onClose={vi.fn()}
      />,
    );
    await user.click(screen.getByLabelText('Team role'));
    await user.click(await screen.findByText(role, { selector: '.ant-select-item-option-content' }));
    await user.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => {
      expect(onSubmit).toHaveBeenCalledWith(expect.objectContaining({ team_role: role, team_id: 'team-1' }));
    });
  });
});

it('uses server-defined labels for client-unknown role choices', async () => {
  const user = userEvent.setup();
  render(<UserFormSection editingUser={null} open submitting={false} teamOptions={teamOptions} defaultAccountType="team" defaultTeamId="team-1" isSelf={() => false} onSubmit={vi.fn()} onClose={vi.fn()} />);
  await user.click(screen.getByLabelText('Team role'));
  expect(await screen.findByText('Future server role', { selector: '.ant-select-item-option-content' })).toBeInTheDocument();
});
it('preserves draft fields during catalog failure and offers retry', async () => {
  const props = { editingUser: null, open: true, submitting: false, teamOptions, defaultAccountType: 'team' as const, isSelf: () => false, onSubmit: vi.fn(), onClose: vi.fn() };
  const { rerender } = render(<UserFormSection {...props} />);
  fireEvent.change(screen.getByLabelText('Display name'), { target: { value: 'Unsaved name' } });
  auth.roleCatalog = null;
  auth.roleCatalogError = 'Role service unavailable';
  rerender(<UserFormSection {...props} />);
  expect(screen.getByLabelText('Display name')).toHaveValue('Unsaved name');
  expect(screen.getByRole('button', { name: 'Create' })).toBeDisabled();
  await userEvent.click(screen.getByRole('button', { name: 'Retry' }));
  expect(auth.reloadRoleCatalog).toHaveBeenCalled();
});
it('retains a historical role absent from catalog while editing other fields', async () => {
  const onSubmit = vi.fn().mockResolvedValue(undefined);
  render(<UserFormSection editingUser={{ id: 'old-user', username: 'historical', display_name: 'Historical', team_role: 'HISTORICAL_ROLE', team_id: 'team-1', enabled: true }} open submitting={false} teamOptions={teamOptions} isSelf={() => false} onSubmit={onSubmit} onClose={vi.fn()} />);
  expect(screen.getByText('HISTORICAL_ROLE', { selector: '.ant-select-selection-item' })).toBeInTheDocument();
  fireEvent.change(screen.getByLabelText('Display name'), { target: { value: 'Updated' } });
  await userEvent.click(screen.getByRole('button', { name: 'Save' }));
  await waitFor(() => expect(onSubmit).toHaveBeenCalledWith(expect.objectContaining({ team_role: 'HISTORICAL_ROLE', display_name: 'Updated' })));
});
