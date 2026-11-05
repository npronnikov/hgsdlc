/**
 * Фикстуры readable-validation-errors 9.3: персистентная обратная связь
 * user/team/password модалок (structured + legacy), открытый dialog и
 * неизменный draft после отказа, секрет пароля не отображается.
 */

import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import i18n from 'i18next';

import { ApiRequestError, useServerFeedback } from '@shared/index';
import en from '@shared/i18n/locales/en.json';
import { UserFormSection, PasswordFormSection } from './UserFormSection';
import { TeamFormSection } from './TeamFormSection';

const auth = vi.hoisted(() => ({
  user: { username: 'admin', roles: ['ADMIN'], permissions: { users_manage: true } },
  roleCatalog: null as unknown,
  roleCatalogLoading: false,
  roleCatalogError: null as string | null,
  reloadRoleCatalog: vi.fn(),
}));
vi.mock('@shared/index', async () => ({
  ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  useAuth: () => auth,
}));

const serverCatalog = {
  roles: ['TEAM_MEMBER'].map((id) => ({ id, scope: 'team', label: id, category: 'member' })),
  assignments: {
    global_roles: [], team_roles: ['TEAM_MEMBER'], approval_assignees: ['TEAM_MEMBER'],
    approval_reviewers: ['TEAM_MEMBER'], human_input_roles: ['TEAM_MEMBER'],
  },
  defaults: { approval_assignee: 'TEAM_MEMBER', human_input_roles: ['TEAM_MEMBER'] },
  constraints: { reviewers_exclude_assignee: true },
};

const teamOptions = [{ value: 'team-1', label: 'Core team' }];
const userProps = {
  editingUser: null,
  open: true,
  submitting: false,
  teamOptions,
  defaultAccountType: 'team' as const,
  defaultTeamId: 'team-1',
  isSelf: () => false,
  onClose: vi.fn(),
};

beforeEach(async () => {
  await i18n.changeLanguage('en');
  auth.roleCatalog = serverCatalog;
  auth.roleCatalogError = null;
});

describe('user/team feedback', () => {
  it('marks fields and keeps the draft when user create fails with violations', async () => {
    const user = userEvent.setup();
    function Harness() {
      const fb = useServerFeedback();
      return (
        <UserFormSection
          {...userProps}
          saveFeedback={fb}
          onSubmit={async () => {
            fb.record(new ApiRequestError('validation_error: Check the submitted values', 'validation_error', [], 400, [
              { code: 'duplicate', location: 'body', path: '/username', message: 'x' },
              { code: 'max_length', location: 'body', path: '/display_name', message: 'y', params: { max: 128, unit: 'characters' } },
            ]));
          }}
        />
      );
    }
    render(<Harness />);
    await user.type(screen.getByLabelText('Username'), 'alice');
    await user.type(screen.getByLabelText('Display name'), 'Alice');
    await user.type(screen.getByLabelText('Password'), 'secret1');
    await user.click(screen.getByLabelText('Team role'));
    await user.click(await screen.findByText('TEAM_MEMBER', { selector: '.ant-select-item-option-content' }));
    await user.click(screen.getByRole('button', { name: 'Create' }));

    const dialog = await screen.findByRole('dialog');
    const alert = await within(dialog).findByRole('alert');
    expect(alert).toHaveTextContent('already exists');
    expect(alert).toHaveTextContent('maximum 128 characters');
    await waitFor(() =>
      expect(screen.getAllByText(/already exists/).length).toBeGreaterThanOrEqual(2),
    );
    // диалог открыт, черновик цел
    expect(screen.getByLabelText('Username')).toHaveValue('alice');
    expect(screen.getByLabelText('Display name')).toHaveValue('Alice');
  });

  it('shows a legacy password policy message verbatim without echoing the secret', async () => {
    const user = userEvent.setup();
    function Harness() {
      const fb = useServerFeedback();
      return (
        <PasswordFormSection
          target={{ id: 'u-1', username: 'alice' } as never}
          open
          submitting={false}
          saveFeedback={fb}
          onClose={vi.fn()}
          onSubmit={async () => {
            fb.record(new ApiRequestError('bad_request: Password must contain a digit', 'bad_request', [
              'Password must contain a digit',
            ], 400));
          }}
        />
      );
    }
    render(<Harness />);
    await user.type(screen.getByLabelText(en.users.newPasswordLabel), 'sup3r-s3cr3t');
    await user.click(screen.getByRole('button', { name: en.users.change }));

    const dialog = await screen.findByRole('dialog');
    const alert = await within(dialog).findByRole('alert');
    expect(alert).toHaveTextContent('Password must contain a digit');
    expect(alert).not.toHaveTextContent('sup3r-s3cr3t');
    for (const explain of document.querySelectorAll('.ant-form-item-explain')) {
      expect(explain.textContent).not.toContain('sup3r-s3cr3t');
    }
    // диалог открыт
    expect(within(dialog).getByRole('button', { name: en.users.change })).toBeInTheDocument();
  });

  it('marks the team name on a duplicate conflict and keeps the draft', async () => {
    const user = userEvent.setup();
    function Harness() {
      const fb = useServerFeedback();
      return (
        <TeamFormSection
          editingTeam={null}
          open
          submitting={false}
          saveFeedback={fb}
          onClose={vi.fn()}
          onSubmit={async () => {
            fb.record(new ApiRequestError('validation_error: Check the submitted values', 'validation_error', [], 400, [
              { code: 'duplicate', location: 'body', path: '/name', message: 'x' },
            ]));
          }}
        />
      );
    }
    render(<Harness />);
    await user.type(screen.getByLabelText(en.users.nameLabel), 'Core team');
    await user.click(screen.getByRole('button', { name: en.common.create }));

    const dialog = await screen.findByRole('dialog');
    const alert = await within(dialog).findByRole('alert');
    expect(alert).toHaveTextContent('already exists');
    await waitFor(() =>
      expect(screen.getAllByText(/already exists/).length).toBeGreaterThanOrEqual(2),
    );
    expect(screen.getByLabelText(en.users.nameLabel)).toHaveValue('Core team');
  });
});
