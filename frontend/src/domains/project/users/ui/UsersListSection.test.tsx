import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { Table } from 'antd';
import { describe, expect, it, vi } from 'vitest';
import type { AdminUser } from '../hooks';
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
