/**
 * ApiKeysSection — state-full блок API Keys Settings.
 * Дословный порт из pages/Settings.jsx (функция ApiKeysSection).
 */

import { useState } from 'react';
import { Button, Modal, Space, Switch, Table, Tag, Tooltip } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { useApiKeys } from '../hooks';
import type { ApiKey } from '../model';
import { GenerateKeyModal } from './GenerateKeyModal';
import { NewKeyRevealModal } from './NewKeyRevealModal';

interface ApiKeysSectionProps {
  createOpen: boolean;
  onCloseCreate: () => void;
  readOnly: boolean;
}

export function ApiKeysSection({
  createOpen,
  onCloseCreate,
  readOnly,
}: ApiKeysSectionProps): JSX.Element {
  const { keys, keysLoading, projectsById, revoking, load, revoke } = useApiKeys();
  const [revealOpen, setRevealOpen] = useState(false);
  const [newPlaintext, setNewPlaintext] = useState('');
  const [showRevoked, setShowRevoked] = useState(false);

  const handleCreated = (plaintext: string): void => {
    onCloseCreate();
    setNewPlaintext(plaintext);
    setRevealOpen(true);
    void load();
  };

  const handleRevoke = (id: string): void => {
    void revoke(id);
  };

  const visibleKeys = showRevoked ? keys : keys.filter((k) => !k.revoked_at);

  const columns: ColumnsType<ApiKey> = [
    {
      title: 'Name',
      dataIndex: 'name',
      key: 'name',
      width: 120,
      render: (name: string, record: ApiKey) => (
        <Space direction="vertical" size={2}>
          <span style={{ fontWeight: 500 }}>{name}</span>
          <span style={{ fontFamily: 'monospace', fontSize: 11.5, color: 'var(--text-muted)' }}>
            {record.key_prefix}…
          </span>
        </Space>
      ),
    },
    {
      title: 'Allowed projects',
      dataIndex: 'allowed_project_ids',
      key: 'allowed_project_ids',
      width: 320,
      render: (ids: string[] | undefined) => (
        <Space wrap size={4}>
          {(ids || []).map((id) => (
            <div
              key={id}
              style={{ display: 'inline-flex', flexDirection: 'column', alignItems: 'flex-start', gap: 2 }}
            >
              <Tag style={{ margin: 0 }}>{projectsById[id] || id}</Tag>
              {projectsById[id] && (
                <span
                  style={{
                    fontFamily: 'monospace',
                    fontSize: 10.5,
                    color: 'var(--text-muted)',
                    paddingLeft: 2,
                  }}
                >
                  {id.length > 15 ? `${id.slice(0, 15)}…` : id}
                </span>
              )}
            </div>
          ))}
        </Space>
      ),
    },
    {
      title: 'Expires',
      dataIndex: 'expires_at',
      key: 'expires_at',
      width: 160,
      render: (v: string | null | undefined) => (v ? new Date(v).toLocaleString() : '—'),
    },
    {
      title: 'Last used',
      dataIndex: 'last_used_at',
      key: 'last_used_at',
      width: 160,
      render: (v: string | null | undefined) => (v ? new Date(v).toLocaleString() : 'Never'),
    },
    {
      title: '',
      key: 'actions',
      width: 90,
      render: (_value: unknown, record: ApiKey) =>
        record.revoked_at ? null : (
          <Tooltip title="Revoke key">
            <Button
              size="small"
              danger
              disabled={readOnly}
              loading={revoking === record.id}
              onClick={() => {
                Modal.confirm({
                  title: 'Revoke API key?',
                  content: `Key "${record.name}" will be permanently deactivated.`,
                  okText: 'Revoke',
                  okButtonProps: { danger: true },
                  onOk: () => handleRevoke(record.id),
                });
              }}
            >
              Revoke
            </Button>
          </Tooltip>
        ),
    },
    {
      title: 'Status',
      key: 'status',
      width: 100,
      render: (_value: unknown, record: ApiKey) => {
        if (record.revoked_at) return <Tag color="red">Revoked</Tag>;
        if (record.expires_at && new Date(record.expires_at) < new Date()) {
          return <Tag color="orange">Expired</Tag>;
        }
        return <Tag color="green">Active</Tag>;
      },
    },
  ];

  const revokedCount = keys.filter((k) => k.revoked_at).length;

  return (
    <div>
      <div style={{ display: 'flex', alignItems: 'center', marginBottom: 16, gap: 8 }}>
        <Switch
          size="small"
          checked={showRevoked}
          onChange={setShowRevoked}
          disabled={readOnly}
        />
        <span style={{ fontSize: 12.5, color: 'var(--text-muted)' }}>
          Show revoked{revokedCount > 0 ? ` (${revokedCount})` : ''}
        </span>
      </div>
      <Table<ApiKey>
        dataSource={visibleKeys}
        columns={columns}
        rowKey="id"
        loading={keysLoading}
        pagination={false}
        size="small"
        locale={{ emptyText: 'No API keys yet' }}
      />
      <GenerateKeyModal
        open={createOpen}
        onClose={onCloseCreate}
        onCreated={handleCreated}
        readOnly={readOnly}
      />
      <NewKeyRevealModal
        open={revealOpen}
        plaintext={newPlaintext}
        onClose={() => {
          setRevealOpen(false);
          setNewPlaintext('');
        }}
      />
    </div>
  );
}
