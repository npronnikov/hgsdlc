/**
 * TeamFormSection — state-less блок формы team (create/edit). Порт дословный render-блока
 * модалки team из pages/Users.jsx.
 */

import { Checkbox, Form, Input, Modal, Select } from 'antd';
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
      title={editingTeam ? 'Edit team' : 'New team'}
      open={open}
      onOk={() => teamForm.submit()}
      confirmLoading={submitting}
      onCancel={onClose}
      okText={editingTeam ? 'Save' : 'Create'}
      cancelText="Cancel"
      destroyOnHidden
    >
      <Form
        form={teamForm}
        layout="vertical"
        initialValues={initialValues}
        onFinish={(values) => {
          onSubmit(values as TeamFormValues);
        }}
      >
        <Form.Item
          label="Name"
          name="name"
          rules={[{ required: true, message: 'Enter team name' }]}
        >
          <Input autoComplete="off" />
        </Form.Item>
        {editingTeam && (
          <Form.Item label="Default team" name="default_team" valuePropName="checked">
            <Checkbox disabled>Default team</Checkbox>
          </Form.Item>
        )}
        {editingTeam && (
          <Form.Item label="Status" name="status">
            <Select
              options={[
                { value: 'active', label: 'Active' },
                { value: 'archived', label: 'Archived' },
              ]}
              disabled={Boolean(editingTeam.default_team)}
            />
          </Form.Item>
        )}
      </Form>
    </Modal>
  );
}
