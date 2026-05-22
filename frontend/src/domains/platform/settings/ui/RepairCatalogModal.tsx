/**
 * RepairCatalogModal — state-less modal для запуска catalog repair.
 * Дословный порт из pages/Settings.jsx (функция RepairCatalogModal).
 */

import { useState } from 'react';
import { Button, Modal, Select, Space } from 'antd';
import { useTranslation } from 'react-i18next';

type RepairMode = 'pull_remote' | 'full_repair';

interface RepairCatalogModalProps {
  open: boolean;
  onClose: () => void;
  onRepair: (mode: RepairMode) => void;
  loading: boolean;
  readOnly: boolean;
}

export function RepairCatalogModal({
  open,
  onClose,
  onRepair,
  loading,
  readOnly,
}: RepairCatalogModalProps): JSX.Element {
  const { t } = useTranslation();
  const [mode, setMode] = useState<RepairMode>('pull_remote');
  const descriptionKey = mode === 'full_repair' ? 'settingsPage.repairDescFullRepair' : 'settingsPage.repairDescPullRemote';

  return (
    <Modal
      title={t('settingsPage.repairCatalog')}
      open={open}
      onCancel={onClose}
      footer={[
        <Button key="cancel" onClick={onClose}>
          {t('common.cancel')}
        </Button>,
        <Button
          key="run"
          type={mode === 'full_repair' ? 'default' : 'primary'}
          danger={mode === 'full_repair'}
          loading={loading}
          disabled={readOnly}
          onClick={() => onRepair(mode)}
        >
          {mode === 'full_repair' ? t('settingsPage.runFullRepair') : t('settingsPage.pullRemote')}
        </Button>,
      ]}
    >
      <Space direction="vertical" style={{ width: '100%' }} size={12}>
        <Select
          value={mode}
          onChange={(value) => setMode(value as RepairMode)}
          disabled={readOnly}
          style={{ width: '100%' }}
          options={[
            { value: 'pull_remote', label: t('settingsPage.pullRemote') },
            { value: 'full_repair', label: t('settingsPage.fullRepairDestructive') },
          ]}
        />
        <div
          style={{
            padding: '10px 12px',
            background: mode === 'full_repair' ? 'var(--status-err-bg)' : 'var(--surface-2)',
            borderRadius: 6,
            border: `1px solid ${mode === 'full_repair' ? 'color-mix(in oklab, var(--status-err) 30%, transparent)' : 'var(--border)'}`,
            fontSize: 13,
            color: 'var(--text-secondary)',
            lineHeight: 1.5,
          }}
        >
          {t(descriptionKey)}
        </div>
      </Space>
    </Modal>
  );
}
