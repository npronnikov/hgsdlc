/**
 * EditKeyProjectsModal — редактирование списка проектов API-ключа.
 * Привязки заменяются целиком (PUT /settings/api-keys/:id/projects);
 * текущие значения предвыбраны, включая проекты, которых больше нет
 * (отображаются их id).
 */

import { Modal } from 'antd';
import { Select } from 'antd';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';

import type { ApiKey } from '../model';

interface EditKeyProjectsModalProps {
  open: boolean;
  apiKey: ApiKey | null;
  loading?: boolean;
  onClose: () => void;
  onSave: (allowedProjectIds: string[]) => Promise<void>;
  loadProjects: () => Promise<{ id: string; name?: string }[]>;
}

export function EditKeyProjectsModal({
  open,
  apiKey,
  loading,
  onClose,
  onSave,
  loadProjects,
}: EditKeyProjectsModalProps): JSX.Element {
  const { t } = useTranslation();
  const [selected, setSelected] = useState<string[]>([]);
  const [projects, setProjects] = useState<{ id: string; name?: string }[]>([]);

  useEffect(() => {
    if (open && apiKey?.key_type && !apiKey.revoked_at) {
      setSelected(apiKey?.allowed_project_ids ?? []);
      void loadProjects().then(setProjects);
    }
  }, [open, apiKey, loadProjects]);

  const options = (() => {
    const known = new Map(projects.map((p) => [p.id, p.name || p.id]));
    for (const id of selected) {
      if (!known.has(id)) {
        known.set(id, id); // удалённый/недоступный проект — как id
      }
    }
    return Array.from(known.entries()).map(([value, label]) => ({ value, label }));
  })();

  return (
    <Modal
      title={t('settingsPage.editKeyProjectsTitle', { name: apiKey?.name ?? '' })}
      open={open && Boolean(apiKey?.key_type && !apiKey.revoked_at)}
      onCancel={onClose}
      onOk={() => void onSave(selected)}
      okText={t('common.save')}
      confirmLoading={loading}
      okButtonProps={{ disabled: selected.length === 0 }}
    >
      <Select
        mode="multiple"
        style={{ width: '100%' }}
        value={selected}
        onChange={setSelected}
        options={options}
        placeholder={t('settingsPage.selectAllowedProjects')}
      />
    </Modal>
  );
}
