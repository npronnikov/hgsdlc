/**
 * UsersListSection — state-less блок таблицы пользователей (team или global).
 * Порт дословный render-блока таблицы из pages/Users.jsx (buildUserColumns + onRow testid).
 *
 * columns определяются здесь как чистая функция над isSelf + onAction callback.
 */

import { Button, Dropdown, Tag, Tooltip } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { DeleteOutlined, EditOutlined, KeyOutlined, MoreOutlined } from '@ant-design/icons';
import type { TFunction } from 'i18next';
import { i18n } from '@shared/i18n';
import type { RoleCatalog } from '@shared/auth/types';
import type { AdminUser } from '../hooks';


export type UserAction = 'edit' | 'password' | 'delete';

export function buildUserColumns(
  onAction: (record: AdminUser, action: UserAction) => void,
  isSelf: (record: AdminUser) => boolean,
  t: TFunction = i18n.t,
  catalog?: RoleCatalog | null,
): ColumnsType<AdminUser> {
  return [
    {
      title: t('users.colUsername'),
      dataIndex: 'username',
      key: 'username',
      render: (val: string) => <span className="mono">{val}</span>,
    },
    {
      title: t('users.colDisplayName'),
      dataIndex: 'display_name',
      key: 'display_name',
    },
    {
      title: t('users.colRole'),
      key: 'role',
      render: (_: unknown, record: AdminUser) => {
        const role = record.global_role || record.team_role;
        return role ? (
          catalog?.roles.some((item) => item.id === role)
            ? <Tag color={catalog.roles.find((item) => item.id === role)?.color}>{catalog.roles.find((item) => item.id === role)?.label}</Tag>
            : <span>{role}</span>
        ) : (
          '—'
        );
      },
    },
    {
      title: t('users.colStatus'),
      dataIndex: 'enabled',
      key: 'enabled',
      render: (enabled: boolean) =>
        enabled ? (
          <Tag color="success">{t('users.statusActive')}</Tag>
        ) : (
          <Tag color="default">{t('users.statusDisabled')}</Tag>
        ),
    },
    {
      title: t('users.colCreated'),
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
              { key: 'edit', label: t('common.edit'), icon: <EditOutlined /> },
              { key: 'password', label: t('users.changePassword'), icon: <KeyOutlined /> },
              {
                key: 'delete',
                label: (
                  <Tooltip title={isSelf(record) ? t('users.cannotDeleteSelf') : ''}>
                    {t('common.delete')}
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
          <Button type="text" size="small" icon={<MoreOutlined />} />
        </Dropdown>
      ),
    },
  ];
}
