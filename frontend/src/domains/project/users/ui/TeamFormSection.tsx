/**
 * TeamFormSection — state-less блок формы team (create/edit). Порт дословный render-блока
 * модалки team из pages/Users.jsx.
 */

import { Checkbox, Form, Input, Modal, Select } from 'antd';
import { useTranslation } from 'react-i18next';
import { usePermissionVisibility } from '@shared/rbac/PermissionVisibility';
import type { AdminTeam } from '../hooks';
import type { TeamFormValues } from '../hooks';

interface TeamFormSectionProps {
  editingTeam: AdminTeam | null;
  open: boolean;
  submitting: boolean;
  onSubmit: (values: TeamFormValues) => Promise<void>;
  onClose: () => void;
}

export function TeamFormSection({
  editingTeam,
  open,
  submitting,
  onSubmit,
  onClose,
}: TeamFormSectionProps): JSX.Element {
  const { t } = useTranslation();
  const canInteract = usePermissionVisibility();
  const [teamForm] = Form.useForm<TeamFormValues>();
  const initialValues: Partial<TeamFormValues> | undefined = editingTeam
    ? {
        name: editingTeam.name,
        default_team: Boolean(editingTeam.default_team),
        status: editingTeam.status || 'active',
      }
    : { name: '', default_team: false, status: 'active' };

  return (
    <Modal
      title={editingTeam ? t('users.editTeam') : t('users.newTeam')}
      open={open}
      onOk={() => { if (canInteract) teamForm.submit(); }}
      confirmLoading={submitting}
      onCancel={onClose}
      okText={editingTeam ? t('common.save') : t('common.create')}
      cancelText={t('common.cancel')}
      destroyOnHidden
    >
      <Form
        form={teamForm}
        layout="vertical"
        initialValues={initialValues}
        onFinish={(values) => {
          if (canInteract) onSubmit(values as TeamFormValues);
        }}
      >
        <Form.Item
          label={t('users.nameLabel')}
          name="name"
          rules={[{ required: true, message: t('users.enterTeamName') }]}
        >
          <Input autoComplete="off" />
        </Form.Item>
        {editingTeam && (
          <Form.Item label={t('users.defaultTeam')} name="default_team" valuePropName="checked">
            <Checkbox disabled>{t('users.defaultTeam')}</Checkbox>
          </Form.Item>
        )}
        {editingTeam && (
          <Form.Item label={t('users.status')} name="status">
            <Select
              options={[
                { value: 'active', label: t('users.teamStatusActive') },
                { value: 'archived', label: t('users.teamStatusArchived') },
              ]}
              disabled={Boolean(editingTeam.default_team)}
            />
          </Form.Item>
        )}
      </Form>
    </Modal>
  );
}
