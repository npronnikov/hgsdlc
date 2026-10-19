import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { Table } from 'antd';
import { describe, expect, it, vi } from 'vitest';
import type { AdminUser } from '../hooks';
import type { RoleCatalog } from '@shared/auth/types';
import { buildUserColumns } from './UsersListSection';

const USER: AdminUser = {
  id: 'user-1',
  username: 'alice',
  display_name: 'Alice',
  global_role: 'ADMIN',
  enabled: true,
};

describe('UsersListSection actions', () => {
  it('opens the actions menu and dispatches edit for the selected user', async () => {
    const onAction = vi.fn();
    const user = userEvent.setup();

    render(
      <Table
        rowKey="id"
        dataSource={[USER]}
        columns={buildUserColumns(onAction, () => false)}
        pagination={false}
      />,
    );

    await user.click(screen.getByRole('button'));
    await user.click(await screen.findByText('Edit'));

    expect(onAction).toHaveBeenCalledWith(USER, 'edit');
  });
});

it('renders current role metadata and leaves unknown history as plain text', () => {
  const catalog = { roles: [{ id: 'NEW_ROLE', scope: 'team', label: 'New server role', category: 'member', color: 'green' }] } as RoleCatalog;
  render(<Table rowKey="id" dataSource={[{ ...USER, id: 'current', global_role: 'NEW_ROLE' }, { ...USER, id: 'old', global_role: 'OLD_ROLE' }]}
    columns={buildUserColumns(vi.fn(), () => false, undefined, catalog)} pagination={false} />);
  expect(screen.getByText('New server role')).toHaveClass('ant-tag');
  expect(screen.getByText('OLD_ROLE')).not.toHaveClass('ant-tag');
});
