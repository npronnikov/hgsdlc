/**
 * UserFormSection — state-less блок формы создания/редактирования пользователя + модалка
 * смены пароля. Порт дословный render-блоков модалок пользователя из pages/Users.jsx.
 *
 * TESTIDS (через @shared/index → TESTIDS):
 *   - TESTIDS.admin.accountTypeSelect → Select "Account type"
 *   - TESTIDS.admin.teamRoleSelect    → Select "Team role"
 *   - TESTIDS.admin.teamSelect        → Select "Team"
 */

import { useEffect, useMemo } from 'react';
import { Form, Input, Modal, Select, Switch } from 'antd';
import { UserOutlined } from '@ant-design/icons';
import { TESTIDS } from '@shared/index';
import { GLOBAL_ROLES, TEAM_ROLES } from '@shared/index';
import type { AdminUser } from '../hooks';
import {
  type UserFormValues,
  type PasswordFormValues,
  roleOptions,
} from '../hooks';

interface UserFormSectionProps {
  editingUser: AdminUser | null;
  open: boolean;
  submitting: boolean;
  teamOptions: { value: string; label: string }[];
  /** Context-aware defaults для создания (порт Users.jsx openCreate). */
  defaultAccountType?: 'team' | 'global';
  defaultTeamId?: string;
  isSelf: (target: AdminUser) => boolean;
  onSubmit: (values: UserFormValues) => Promise<void>;
  onClose: () => void;
}

export function UserFormSection({
  editingUser,
  open,
  submitting,
  teamOptions,
  defaultAccountType,
  defaultTeamId,
  isSelf,
  onSubmit,
  onClose,
}: UserFormSectionProps): JSX.Element {
  const [form] = Form.useForm<UserFormValues>();

  // Parent прокидывает editingUser; при каждом открытии синхронизируем form-store,
  // потому что экземпляр Form.useForm переживает destroyOnHidden у Modal.
  const initialValues: Partial<UserFormValues> = useMemo(
    () =>
      editingUser
        ? {
            display_name: editingUser.display_name || undefined,
            account_type: editingUser.global_role ? 'global' : 'team',
            global_role: editingUser.global_role || undefined,
            team_role: editingUser.team_role || undefined,
            team_id: editingUser.team_id || undefined,
            enabled: editingUser.enabled,
          }
        : {
            // Создание: pre-fill из текущего workspace-контекста (порт Users.jsx:336-347).
            account_type: defaultAccountType,
            team_id: defaultTeamId,
            enabled: true,
          },
    [defaultAccountType, defaultTeamId, editingUser],
  );

  useEffect(() => {
    if (!open) {
      return;
    }

    form.setFieldsValue({
      username: undefined,
      password: undefined,
      display_name: undefined,
      account_type: undefined,
      global_role: undefined,
      team_role: undefined,
      team_id: undefined,
      enabled: undefined,
      ...initialValues,
    });
  }, [form, initialValues, open]);

  return (
    <Modal
      title={editingUser ? 'Edit user' : 'New user'}
      open={open}
      onOk={() => form.submit()}
      confirmLoading={submitting}
      onCancel={onClose}
      okText={editingUser ? 'Save' : 'Create'}
      cancelText="Cancel"
      destroyOnHidden
    >
      <Form
        form={form}
        layout="vertical"
        initialValues={initialValues}
        onFinish={(values) => {
          onSubmit(values as UserFormValues);
        }}
      >
        {!editingUser && (
          <Form.Item
            label="Username"
            name="username"
            rules={[{ required: true, message: 'Enter username' }]}
          >
            <Input prefix={<UserOutlined />} autoComplete="off" />
          </Form.Item>
        )}
        <Form.Item
          label="Display name"
          name="display_name"
          rules={[{ required: true, message: 'Enter display name' }]}
        >
          <Input autoComplete="off" />
        </Form.Item>
        {!editingUser && (
          <Form.Item
            label="Password"
            name="password"
            rules={[
              { required: true, message: 'Enter password' },
              { min: 6, message: 'Password must be at least 6 characters' },
            ]}
          >
            <Input.Password autoComplete="new-password" />
          </Form.Item>
        )}
        <Form.Item
          label="Account type"
          name="account_type"
          rules={[{ required: true, message: 'Select account type' }]}
        >
          <Select
            options={[
              { value: 'global', label: 'Global' },
              { value: 'team', label: 'Team' },
            ]}
            data-testid={TESTIDS.admin.accountTypeSelect}
          />
        </Form.Item>
        <Form.Item noStyle dependencies={['account_type']}>
          {({ getFieldValue }) => {
            const accountType = getFieldValue('account_type') as 'global' | 'team' | undefined;
            return accountType === 'team' ? (
              <>
                <Form.Item
                  label="Team role"
                  name="team_role"
                  rules={[{ required: true, message: 'Select a team role' }]}
                >
                  <Select
                    options={roleOptions(TEAM_ROLES)}
                    placeholder="Select team role"
                    data-testid={TESTIDS.admin.teamRoleSelect}
                  />
                </Form.Item>
                <Form.Item
                  label="Team"
                  name="team_id"
                  rules={[{ required: true, message: 'Select a team' }]}
                >
                  <Select
                    options={teamOptions}
                    placeholder="Select team"
                    data-testid={TESTIDS.admin.teamSelect}
                  />
                </Form.Item>
              </>
            ) : (
              <Form.Item
                label="Global role"
                name="global_role"
                rules={[{ required: true, message: 'Select a global role' }]}
              >
                <Select options={roleOptions(GLOBAL_ROLES)} placeholder="Select global role" />
              </Form.Item>
            );
          }}
        </Form.Item>
        {editingUser && (
          <Form.Item
            label="Enabled"
            name="enabled"
            valuePropName="checked"
            tooltip={isSelf(editingUser) ? 'Cannot disable your own account' : undefined}
          >
            <Switch disabled={isSelf(editingUser)} />
          </Form.Item>
        )}
      </Form>
    </Modal>
  );
}

interface PasswordFormSectionProps {
  target: AdminUser | null;
  open: boolean;
  submitting: boolean;
  onSubmit: (values: PasswordFormValues) => Promise<void>;
  onClose: () => void;
}

export function PasswordFormSection({
  target,
  open,
  submitting,
  onSubmit,
  onClose,
}: PasswordFormSectionProps): JSX.Element {
  const [pwdForm] = Form.useForm<PasswordFormValues>();
  return (
    <Modal
      title={`Change password — ${target?.username || ''}`}
      open={open}
      onOk={() => pwdForm.submit()}
      confirmLoading={submitting}
      onCancel={onClose}
      okText="Change"
      cancelText="Cancel"
      destroyOnHidden
    >
      <Form
        form={pwdForm}
        layout="vertical"
        onFinish={(values) => {
          onSubmit(values as PasswordFormValues);
        }}
      >
        <Form.Item
          label="New password"
          name="password"
          rules={[
            { required: true, message: 'Enter new password' },
            { min: 6, message: 'Password must be at least 6 characters' },
          ]}
        >
          <Input.Password autoComplete="new-password" />
        </Form.Item>
      </Form>
    </Modal>
  );
}
