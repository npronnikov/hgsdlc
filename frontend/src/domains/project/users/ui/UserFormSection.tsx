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
import { Alert, Button, Form, Input, Modal, Select, Switch } from 'antd';
import { UserOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';
import { useAuth, hasPermission } from '@shared/index';
import { usePermissionVisibility } from '@shared/rbac/PermissionVisibility';
import type { AdminUser } from '../hooks';
import {
  type UserFormValues,
  type PasswordFormValues,
  roleOptions,
} from '../hooks';

const COMMIT_LOGIN_PATTERN = /^[A-Za-z0-9]+(?:[._][A-Za-z0-9]+)*$/;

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
  const { t } = useTranslation();
  const [form] = Form.useForm<UserFormValues>();
  const { user, roleCatalog, roleCatalogLoading, roleCatalogError, reloadRoleCatalog } = useAuth();
  const canInteract = usePermissionVisibility();
  const canSubmit = canInteract && !!roleCatalog && hasPermission(user, 'users_manage');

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
      reason: undefined,
      ...initialValues,
    });
  }, [form, initialValues, open]);

  return (
    <Modal
      title={editingUser ? t('users.editUser') : t('users.newUser')}
      open={open}
      onOk={() => { if (canSubmit) form.submit(); }}
      confirmLoading={submitting}
      okButtonProps={{ disabled: !canSubmit }}
      onCancel={onClose}
      okText={editingUser ? t('common.save') : t('common.create')}
      cancelText={t('common.cancel')}
      destroyOnHidden
    >
      {!roleCatalog && <Alert type={roleCatalogError ? 'error' : 'info'} showIcon
        message={roleCatalogError || t('auth.roleCatalogLoading')}
        action={<Button loading={roleCatalogLoading} onClick={() => void reloadRoleCatalog()}>{t('common.retry')}</Button>} />}
      <Form
        form={form}
        layout="vertical"
        initialValues={initialValues}
        onFinish={(values) => {
          if (canSubmit) onSubmit(values as UserFormValues);
        }}
      >
        {!editingUser && (
          <Form.Item
            label={t('users.usernameLabel')}
            name="username"
            extra={t('users.usernameFormat')}
            rules={[
              { required: true, message: t('users.enterUsername') },
              { max: 64, message: t('users.usernameFormat') },
              { pattern: COMMIT_LOGIN_PATTERN, message: t('users.usernameFormat') },
            ]}
          >
            <Input prefix={<UserOutlined />} autoComplete="off" />
          </Form.Item>
        )}
        <Form.Item
          label={t('users.displayNameLabel')}
          name="display_name"
          rules={[{ required: true, message: t('users.enterDisplayName') }]}
        >
          <Input autoComplete="off" />
        </Form.Item>
        {!editingUser && (
          <Form.Item
            label={t('users.passwordLabel')}
            name="password"
            rules={[
              { required: true, message: t('users.enterPassword') },
              { min: 6, message: t('users.passwordMinLength') },
            ]}
          >
            <Input.Password autoComplete="new-password" />
          </Form.Item>
        )}
        <Form.Item
          label={t('users.accountTypeLabel')}
          name="account_type"
          rules={[{ required: true, message: t('users.selectAccountType') }]}
        >
          <Select
            options={[
              { value: 'global', label: t('users.accountTypeGlobal') },
              { value: 'team', label: t('users.accountTypeTeam') },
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
                  label={t('users.teamRoleLabel')}
                  extra={t('users.teamRoleHelp')}
                  name="team_role"
                  rules={[{ required: true, message: t('users.selectTeamRole') }]}
                >
                  <Select
                    disabled={!roleCatalog}
                    options={roleOptions(roleCatalog?.assignments.team_roles || [], roleCatalog)}
                    placeholder={t('users.selectTeamRole')}
                    data-testid={TESTIDS.admin.teamRoleSelect}
                  />
                </Form.Item>
                <Form.Item
                  label={t('users.teamLabel')}
                  name="team_id"
                  rules={[{ required: true, message: t('users.selectTeam') }]}
                >
                  <Select
                    options={teamOptions}
                    placeholder={t('users.selectTeam')}
                    data-testid={TESTIDS.admin.teamSelect}
                  />
                </Form.Item>
              </>
            ) : (
              <Form.Item
                label={t('users.globalRoleLabel')}
                name="global_role"
                rules={[{ required: true, message: t('users.selectGlobalRole') }]}
              >
                <Select disabled={!roleCatalog} options={roleOptions(roleCatalog?.assignments.global_roles || [], roleCatalog)} placeholder={t('users.selectGlobalRole')} />
              </Form.Item>
            );
          }}
        </Form.Item>
        {editingUser && (
          <Form.Item
            label={t('users.enabledLabel')}
            name="enabled"
            valuePropName="checked"
            tooltip={isSelf(editingUser) ? t('users.cannotDisableSelf') : undefined}
          >
            <Switch disabled={isSelf(editingUser)} />
          </Form.Item>
        )}
        {editingUser && (
          // причина видна только когда учётную запись отключают
          <Form.Item noStyle dependencies={['enabled']}>
            {({ getFieldValue }) =>
              editingUser.enabled !== false && getFieldValue('enabled') === false ? (
                <Form.Item
                  label={t('users.blockReasonLabel')}
                  name="reason"
                  extra={t('users.blockReasonHelp')}
                  rules={[{ max: 500, message: t('users.blockReasonMaxLength') }]}
                >
                  <Input autoComplete="off" maxLength={500} data-testid={TESTIDS.admin.blockReasonInput} />
                </Form.Item>
              ) : null
            }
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
  const { t } = useTranslation();
  const [pwdForm] = Form.useForm<PasswordFormValues>();
  const canInteract = usePermissionVisibility();
  return (
    <Modal
      title={t('users.changePasswordTitle', { username: target?.username || '' })}
      open={open}
      onOk={() => { if (canInteract) pwdForm.submit(); }}
      confirmLoading={submitting}
      onCancel={onClose}
      okText={t('users.change')}
      cancelText={t('common.cancel')}
      destroyOnHidden
    >
      <Form
        form={pwdForm}
        layout="vertical"
        onFinish={(values) => {
          if (canInteract) onSubmit(values as PasswordFormValues);
        }}
      >
        <Form.Item
          label={t('users.newPasswordLabel')}
          name="password"
          rules={[
            { required: true, message: t('users.enterNewPassword') },
            { min: 6, message: t('users.passwordMinLength') },
          ]}
        >
          <Input.Password autoComplete="new-password" />
        </Form.Item>
      </Form>
    </Modal>
  );
}
