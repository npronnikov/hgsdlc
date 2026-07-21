/**
 * RepairCatalogModal — state-less modal для запуска catalog repair.
 * Дословный порт из pages/Settings.jsx (функция RepairCatalogModal).
 */

import { useState } from 'react';
import { Button, Modal, Select, Space } from 'antd';

type RepairMode = 'pull_remote' | 'full_repair';

interface RepairCatalogModalProps {
  open: boolean;
  onClose: () => void;
  onRepair: (mode: RepairMode) => void;
  loading: boolean;
  readOnly: boolean;
}

const DESCRIPTIONS: Record<RepairMode, string> = {
  pull_remote:
    'Pulls latest versions from the remote git repository and merges them into the local catalog index.',
  full_repair:
    'Deletes all local catalog items, then rebuilds the index from the remote git mirror. All catalog items with scope = team will be deleted permanently. This is a destructive operation.',
};

export function RepairCatalogModal({
  open,
  onClose,
  onRepair,
  loading,
  readOnly,
}: RepairCatalogModalProps): JSX.Element {
  const [mode, setMode] = useState<RepairMode>('pull_remote');

  return (
    <Modal
      title="Repair Catalog"
      open={open}
      onCancel={onClose}
      footer={[
        <Button key="cancel" onClick={onClose}>
          Cancel
        </Button>,
        <Button
          key="run"
          type={mode === 'full_repair' ? 'default' : 'primary'}
          danger={mode === 'full_repair'}
          loading={loading}
          disabled={readOnly}
          onClick={() => onRepair(mode)}
        >
          {mode === 'full_repair' ? 'Run Full Repair' : 'Pull Remote'}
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
            { value: 'pull_remote', label: 'Pull Remote' },
            { value: 'full_repair', label: 'Full Repair (destructive)' },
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
          {DESCRIPTIONS[mode]}
        </div>
      </Space>
    </Modal>
  );
}
