/**
 * UsersListSection — state-less блок таблицы пользователей (team или global).
 * Порт дословный render-блока таблицы из pages/Users.jsx (buildUserColumns + onRow testid).
 *
 * columns определяются здесь как чистая функция над isSelf + onAction callback.
 */

import { Button, Dropdown, Tag, Tooltip } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { DeleteOutlined, EditOutlined, KeyOutlined, MoreOutlined } from '@ant-design/icons';
import { ROLE_COLORS } from '../hooks/useUsersPage';
import type { AdminUser } from '../hooks';

const ROLE_COLORS_LOCAL = ROLE_COLORS;

export type UserAction = 'edit' | 'password' | 'delete';

export function buildUserColumns(
  onAction: (record: AdminUser, action: UserAction) => void,
  isSelf: (record: AdminUser) => boolean,
): ColumnsType<AdminUser> {
  return [
    {
      title: 'Username',
      dataIndex: 'username',
      key: 'username',
      render: (val: string) => <span className="mono">{val}</span>,
    },
    {
      title: 'Display name',
      dataIndex: 'display_name',
      key: 'display_name',
    },
    {
      title: 'Role',
      key: 'role',
      render: (_: unknown, record: AdminUser) => {
        const role = record.global_role || record.team_role;
        return role ? (
          <Tag color={ROLE_COLORS_LOCAL[role] || 'default'}>{role}</Tag>
        ) : (
          '—'
        );
      },
    },
    {
      title: 'Status',
      dataIndex: 'enabled',
      key: 'enabled',
      render: (enabled: boolean) =>
        enabled ? (
          <Tag color="success">Active</Tag>
        ) : (
          <Tag color="default">Disabled</Tag>
        ),
    },
    {
      title: 'Created',
      dataIndex: 'created_at',
      key: 'created_at',
      render: (val: string) => (val ? new Date(val).toLocaleDateString() : '—'),
    },
    {
      title: '',
      key: 'actions',
      width: 48,
      render: (_: unknown, record: AdminUser) => (
        <Dropdown
          trigger={['click']}
          menu={{
            items: [
              { key: 'edit', label: 'Edit', icon: <EditOutlined /> },
              { key: 'password', label: 'Change password', icon: <KeyOutlined /> },
              {
                key: 'delete',
                label: (
                  <Tooltip title={isSelf(record) ? 'Cannot delete your own account' : ''}>
                    Delete
                  </Tooltip>
                ),
                icon: <DeleteOutlined />,
                danger: true,
                disabled: isSelf(record),
              },
            ],
            onClick: ({ key }) => onAction(record, key as UserAction),
          }}
        >
          <ButtonGhost />
        </Dropdown>
      ),
    },
  ];
}

/** Импортируем Button внутри render'а, чтобы не тащить его в buildUserColumns signature. */
function ButtonGhost(): JSX.Element {
  return (
    <Button type="text" size="small" icon={<MoreOutlined />} />
  );
}
