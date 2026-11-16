import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { Drawer } from 'antd';
import { TeamFormSection } from '@domains/project/users/ui/TeamFormSection';
import { UserFormSection, PasswordFormSection } from '@domains/project/users/ui/UserFormSection';
import { HeaderActionsPortal } from '@app/shell/HeaderActionsPortal';
import { HeaderBreadcrumbChipsPortal } from '@app/shell/HeaderBreadcrumbChipsPortal';
import { RequestReworkModal } from '@domains/runtime/gate/ui/GateReworkPanel';
import { MemoryRouter } from 'react-router-dom';
import { describe, expect, it, vi } from 'vitest';
import { RequirePermission } from './guards';
const auth = vi.hoisted(() => ({ token: 'session', user: { username: 'user', roles: ['ADMIN'], permissions: {} as Record<string, unknown> }, refreshUser: vi.fn(),
  roleCatalog: { roles: [{ id: 'TEAM_MEMBER', scope: 'team', label: 'Member', category: 'member' }], assignments: { global_roles: [], team_roles: ['TEAM_MEMBER'], approval_assignees: [], approval_reviewers: [], human_input_roles: [] }, defaults: { approval_assignee: 'TEAM_MEMBER', human_input_roles: [] }, constraints: { reviewers_exclude_assignee: true } },
  roleCatalogLoading: false, roleCatalogError: null, reloadRoleCatalog: vi.fn(),
}));
vi.mock('@shared/auth/AuthContext', () => ({ useAuth: () => auth }));
function View() {
  return <MemoryRouter><RequirePermission permission="catalog_edit"><input aria-label="Draft" defaultValue="initial" /></RequirePermission></MemoryRouter>;
}
describe('capability guard', () => {
  it('preserves a mounted draft while failed metadata denies access, and restores it after retry', () => {
    auth.user.permissions = { catalog_edit: true };
    const { rerender } = render(<View />);
    fireEvent.change(screen.getByLabelText('Draft'), { target: { value: 'unsaved' } });
    auth.user.permissions = {};
    rerender(<View />);
    expect(screen.getByLabelText('Draft')).not.toBeVisible();
    expect(screen.getByRole('button', { name: 'Retry' })).toBeInTheDocument();
    auth.user.permissions = { catalog_edit: true };
    rerender(<View />);
    expect(screen.getByLabelText('Draft')).toBeVisible();
    expect(screen.getByLabelText('Draft')).toHaveValue('unsaved');
  });
  it('never mounts protected content when permission is initially missing or malformed', () => {
    auth.user.permissions = { catalog_edit: 'true' };
    render(<View />);
    expect(screen.queryByLabelText('Draft')).not.toBeInTheDocument();
  });
});

it('does not retain a previous actor grant or draft for a new actor', () => {
  auth.user.username = 'alice';
  auth.token = 'alice-session';
  auth.user.permissions = { catalog_edit: true };
  const { rerender } = render(<View />);
  fireEvent.change(screen.getByLabelText('Draft'), { target: { value: 'alice draft' } });
  auth.user.username = 'bob';
  auth.token = 'bob-session';
  auth.user.permissions = {};
  rerender(<View />);
  expect(screen.queryByLabelText('Draft')).not.toBeInTheDocument();
  auth.user.permissions = { catalog_edit: true };
  rerender(<View />);
  expect(screen.getByLabelText('Draft')).toHaveValue('initial');
});

it('hides retained team dialog and blocks submission until permission is restored with the draft intact', async () => {
  const submit = vi.fn().mockResolvedValue(undefined);
  const team = { id: 'team-1', name: 'Existing Team', status: 'active', default_team: false };
  const TeamView = () => <MemoryRouter><RequirePermission permission="users_manage"><TeamFormSection
    open editingTeam={team} submitting={false} onSubmit={submit} onClose={() => {}} /></RequirePermission></MemoryRouter>;
  auth.user.permissions = { users_manage: true };
  const { rerender } = render(<TeamView />);
  await waitFor(() => expect(screen.getByRole('dialog')).toBeVisible());
  fireEvent.change(screen.getByLabelText('Name'), { target: { value: 'Unsaved team' } });
  const dialog = screen.getByRole('dialog');
  const save = screen.getByRole('button', { name: 'Save' });
  auth.user.permissions = {};
  rerender(<TeamView />);
  expect(dialog).not.toBeVisible();
  fireEvent.click(save);
  fireEvent.submit(dialog.querySelector('form')!);
  await new Promise((resolve) => setTimeout(resolve, 20));
  expect(submit).not.toHaveBeenCalled();
  auth.user.permissions = { users_manage: true };
  rerender(<TeamView />);
  expect(screen.getByLabelText('Name')).toHaveValue('Unsaved team');
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  await waitFor(() => expect(submit).toHaveBeenCalledWith(expect.objectContaining({ name: 'Unsaved team' })));
});

it('hides protected header portals and prevents their retained action while preserving their state', () => {
  const action = vi.fn();
  const HeaderView = () => <MemoryRouter><div id="hg-header-actions-root" /><div id="hg-header-breadcrumb-chips-root" />
    <RequirePermission permission="catalog_edit"><HeaderActionsPortal><button onClick={action}>Publish draft</button><input aria-label="Header draft" defaultValue="initial" /></HeaderActionsPortal>
      <HeaderBreadcrumbChipsPortal><span>Protected breadcrumb</span></HeaderBreadcrumbChipsPortal></RequirePermission></MemoryRouter>;
  auth.user.permissions = { catalog_edit: true };
  const { rerender } = render(<HeaderView />);
  const actionButton = screen.getByRole('button', { name: 'Publish draft' });
  fireEvent.change(screen.getByLabelText('Header draft'), { target: { value: 'Retained header' } });
  auth.user.permissions = {};
  rerender(<HeaderView />);
  expect(actionButton).not.toBeVisible();
  expect(screen.getByText('Protected breadcrumb')).not.toBeVisible();
  fireEvent.click(actionButton);
  expect(action).not.toHaveBeenCalled();
  auth.user.permissions = { catalog_edit: true };
  rerender(<HeaderView />);
  expect(screen.getByLabelText('Header draft')).toHaveValue('Retained header');
  fireEvent.click(screen.getByRole('button', { name: 'Publish draft' }));
  expect(action).toHaveBeenCalledOnce();
});

it('hides other Antd popup surfaces below a revoked guard', async () => {
  const DrawerView = () => <MemoryRouter><RequirePermission permission="benchmark"><Drawer open title="Protected drawer"><input aria-label="Drawer draft" defaultValue="keep" /></Drawer></RequirePermission></MemoryRouter>;
  auth.user.permissions = { benchmark: true };
  const { rerender } = render(<DrawerView />);
  await waitFor(() => expect(screen.getByRole('dialog')).toBeVisible());
  const dialog = screen.getByRole('dialog');
  auth.user.permissions = {};
  rerender(<DrawerView />);
  expect(dialog).not.toBeVisible();
  auth.user.permissions = { benchmark: true };
  rerender(<DrawerView />);
  expect(screen.getByLabelText('Drawer draft')).toHaveValue('keep');
});

it('does not finish team validation after permission is revoked', async () => {
  const submit = vi.fn();
  const team = { id: 'team-1', name: 'Team', status: 'active', default_team: false };
  const TeamView = () => <MemoryRouter><RequirePermission permission="users_manage"><TeamFormSection open editingTeam={team} submitting={false} onSubmit={submit} onClose={() => {}} /></RequirePermission></MemoryRouter>;
  auth.user.permissions = { users_manage: true };
  const { rerender } = render(<TeamView />);
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  auth.user.permissions = {};
  rerender(<TeamView />);
  await waitFor(() => expect(screen.getByLabelText('Name')).toHaveValue('Team'));
  await new Promise((resolve) => setTimeout(resolve, 20));
  expect(submit).not.toHaveBeenCalled();
});

it('retains an actual user form store while denied and resets it on actor replacement', async () => {
  const submit = vi.fn().mockResolvedValue(undefined);
  const target = { id: 'user-1', username: 'target', display_name: 'Target', team_role: 'TEAM_MEMBER', team_id: 'team-1', enabled: true };
  const UserView = () => <MemoryRouter><RequirePermission permission="users_manage"><UserFormSection open editingUser={target} submitting={false}
    teamOptions={[{ value: 'team-1', label: 'Team' }]} isSelf={() => false} onSubmit={submit} onClose={() => {}} /></RequirePermission></MemoryRouter>;
  auth.user.permissions = { users_manage: true };
  const { rerender } = render(<UserView />);
  fireEvent.change(screen.getByLabelText('Display name'), { target: { value: 'Unsaved user' } });
  const save = screen.getByRole('button', { name: 'Save' });
  const dialog = screen.getByRole('dialog');
  auth.user.permissions = {};
  rerender(<UserView />);
  expect(dialog).not.toBeVisible();
  fireEvent.click(save);
  fireEvent.submit(dialog.querySelector('form')!);
  await new Promise((resolve) => setTimeout(resolve, 20));
  expect(submit).not.toHaveBeenCalled();
  auth.user.permissions = { users_manage: true };
  rerender(<UserView />);
  expect(screen.getByLabelText('Display name')).toHaveValue('Unsaved user');
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  await waitFor(() => expect(submit).toHaveBeenCalledWith(expect.objectContaining({ display_name: 'Unsaved user' })));
  auth.user.username = 'replacement';
  auth.token = 'replacement-session';
  rerender(<UserView />);
  expect(screen.getByLabelText('Display name')).toHaveValue('Target');
});

it('blocks late password validation on denied access and preserves the same actor draft', async () => {
  const submit = vi.fn();
  const PasswordView = () => <MemoryRouter><RequirePermission permission="users_manage"><PasswordFormSection open target={null} submitting={false} onSubmit={submit} onClose={() => {}} /></RequirePermission></MemoryRouter>;
  auth.user.permissions = { users_manage: true };
  const { rerender } = render(<PasswordView />);
  fireEvent.change(screen.getByLabelText('New password'), { target: { value: 'secret1' } });
  fireEvent.click(screen.getByRole('button', { name: 'Change' }));
  auth.user.permissions = {};
  rerender(<PasswordView />);
  expect(screen.getByLabelText('New password')).not.toBeVisible();
  await new Promise((resolve) => setTimeout(resolve, 20));
  expect(submit).not.toHaveBeenCalled();
  auth.user.permissions = { users_manage: true };
  rerender(<PasswordView />);
  expect(screen.getByLabelText('New password')).toHaveValue('secret1');
});

it('hides explicit gate portal containers on denial without losing the owned request draft', async () => {
  const submit = vi.fn();
  const draft = { scope: 'file' as const, path: 'file.ts', selectedText: '', instruction: 'Saved request draft', range: null };
  const GateView = () => <MemoryRouter><RequirePermission permission="run_list"><RequestReworkModal open draft={draft}
    onDraftChange={() => {}} onOk={submit} onCancel={() => {}} getContainer={document.body} /></RequirePermission></MemoryRouter>;
  auth.user.permissions = { run_list: true };
  const { rerender } = render(<GateView />);
  await waitFor(() => expect(screen.getByRole('dialog')).toBeVisible());
  const dialog = screen.getByRole('dialog');
  const add = screen.getByRole('button', { name: 'Add request' });
  auth.user.permissions = {};
  rerender(<GateView />);
  expect(dialog).not.toBeVisible();
  fireEvent.click(add);
  expect(submit).not.toHaveBeenCalled();
  auth.user.permissions = { run_list: true };
  rerender(<GateView />);
  expect(screen.getByRole('textbox')).toHaveValue('Saved request draft');
  fireEvent.click(screen.getByRole('button', { name: 'Add request' }));
  expect(submit).toHaveBeenCalledOnce();
});

it('keeps a mounted draft when only the access token rotates (SSO refresh)', () => {
  // Ротация access-токена каждые ~4 минуты — не смена актёра: поддерево
  // не должно перемонтироваться и терять несохранённые правки.
  auth.user.username = 'alice';
  auth.user.permissions = { catalog_edit: true };
  auth.token = 'alice-token-1';
  const { rerender } = render(<View />);
  fireEvent.change(screen.getByLabelText('Draft'), { target: { value: 'rotating draft' } });

  auth.token = 'alice-token-2';
  rerender(<View />);

  expect(screen.getByLabelText('Draft')).toBeVisible();
  expect(screen.getByLabelText('Draft')).toHaveValue('rotating draft');
});
