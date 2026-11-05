/**
 * ApiKeysSection — state-full блок API Keys Settings.
 * Дословный порт из pages/Settings.jsx (функция ApiKeysSection).
 */

import { usePermissionModal } from '@shared/rbac/PermissionModal';
import { useState } from 'react';
import { ErrorSummary, useServerFeedback } from '@shared/index';
import { EditOutlined } from '@ant-design/icons';
import { Button, Space, Switch, Table, Tag, Tooltip } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import type { ColumnsType } from 'antd/es/table';
import { useTranslation } from 'react-i18next';
import { useApiKeys } from '../hooks';
import type { ApiKey } from '../model';
import { GenerateKeyModal } from './GenerateKeyModal';
import { EditKeyProjectsModal } from './EditKeyProjectsModal';
import { NewKeyRevealModal } from './NewKeyRevealModal';
import { SettingSection } from './SettingSection';

interface ApiKeysSectionProps {
  readOnly: boolean;
}

export function ApiKeysSection({
  readOnly,
}: ApiKeysSectionProps): JSX.Element {
  const modal = usePermissionModal(!readOnly);
  const { t } = useTranslation();
  const { keys, keysLoading, projectsById, revoking, saveFeedback, load, revoke, updateProjects, loadActiveProjects } =
    useApiKeys();
  const projectsFeedback = useServerFeedback();
  const [createOpen, setCreateOpen] = useState(false);
  const [revealOpen, setRevealOpen] = useState(false);
  const [newPlaintext, setNewPlaintext] = useState('');
  const [showRevoked, setShowRevoked] = useState(false);
  const [editingKey, setEditingKey] = useState<ApiKey | null>(null);
  const [savingProjects, setSavingProjects] = useState(false);

  const handleCreated = (plaintext: string): void => {
    setCreateOpen(false);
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
      title: t('settingsPage.name'),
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
      title: t('settingsPage.allowedProjects'),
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
                <Tooltip title={id}>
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
                </Tooltip>
              )}
            </div>
          ))}
        </Space>
      ),
    },
    {
      title: t('settingsPage.expires'),
      dataIndex: 'expires_at',
      key: 'expires_at',
      width: 160,
      render: (v: string | null | undefined) => (v ? new Date(v).toLocaleString() : '—'),
    },
    {
      title: t('settingsPage.lastUsed'),
      dataIndex: 'last_used_at',
      key: 'last_used_at',
      width: 160,
      render: (v: string | null | undefined) => (v ? new Date(v).toLocaleString() : t('settingsPage.neverUsed')),
    },
    {
      title: t('common.actions'),
      key: 'actions',
      width: 90,
      render: (_value: unknown, record: ApiKey) =>
        record.revoked_at ? null : (
          <Space size={4}>
          <Tooltip title={t('settingsPage.editKeyProjects')}>
            <Button
              size="small"
              disabled={readOnly}
              icon={<EditOutlined />}
              onClick={() => setEditingKey(record)}
            />
          </Tooltip>
          <Tooltip title={t('settingsPage.revokeKey')}>
            <Button
              size="small"
              danger
              disabled={readOnly}
              loading={revoking === record.id}
              onClick={() => {
                modal.confirm({
                  title: t('settingsPage.revokeApiKeyTitle'),
                  content: t('settingsPage.revokeApiKeyContent', { name: record.name }),
                  okText: t('settingsPage.revoke'),
                  okButtonProps: { danger: true },
                  onOk: () => handleRevoke(record.id),
                });
              }}
            >
              {t('settingsPage.revoke')}
            </Button>
          </Tooltip>
          </Space>
        ),
    },
    {
      title: t('settingsPage.status'),
      key: 'status',
      width: 100,
      render: (_value: unknown, record: ApiKey) => {
        if (record.revoked_at) return <Tag color="red">{t('settingsPage.revoked')}</Tag>;
        if (record.expires_at && new Date(record.expires_at) < new Date()) {
          return <Tag color="orange">{t('settingsPage.expired')}</Tag>;
        }
        return <Tag color="green">{t('settingsPage.active')}</Tag>;
      },
    },
  ];

  const revokedCount = keys.filter((k) => k.revoked_at).length;

  return (
    <div>
      {saveFeedback.summaryError ? (
        <ErrorSummary error={saveFeedback.summaryError} fallback={t('settingsPage.failedRevokeKey')} />
      ) : null}
      <SettingSection
        title={t('settingsPage.apiKeysList')}
        extra={(
          <Button
            icon={<PlusOutlined />}
            aria-label={t('settingsPage.apiKeyCreateAction')}
            onClick={() => setCreateOpen(true)}
            disabled={readOnly}
          >
            {t('settingsPage.apiKeyCreateAction')}
          </Button>
        )}
        last
      >
        <div style={{ display: 'flex', alignItems: 'center', marginBottom: 16, gap: 8 }}>
          <Switch
            size="small"
            checked={showRevoked}
            onChange={setShowRevoked}
            disabled={readOnly}
          />
          <span style={{ fontSize: 12.5, color: 'var(--text-muted)' }}>
            {t('settingsPage.showRevoked')}{revokedCount > 0 ? ` (${revokedCount})` : ''}
          </span>
        </div>
        <Table<ApiKey>
          dataSource={visibleKeys}
          columns={columns}
          rowKey="id"
          loading={keysLoading}
          pagination={false}
          size="small"
          locale={{ emptyText: t('settingsPage.noApiKeys') }}
        />
      </SettingSection>
      <GenerateKeyModal
        open={createOpen}
        onClose={() => setCreateOpen(false)}
        onCreated={handleCreated}
        readOnly={readOnly}
      />
      <EditKeyProjectsModal
        loadProjects={loadActiveProjects}
        open={editingKey !== null}
        apiKey={editingKey}
        loading={savingProjects}
        error={projectsFeedback.summaryError ?? undefined}
        onClose={() => {
          setEditingKey(null);
          projectsFeedback.clear();
        }}
        onSave={async (allowedProjectIds) => {
          if (!editingKey) return;
          setSavingProjects(true);
          try {
            await updateProjects(editingKey.id, allowedProjectIds);
            projectsFeedback.clear();
            setEditingKey(null);
          } catch (err) {
            projectsFeedback.record(err);
          } finally {
            setSavingProjects(false);
          }
        }}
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
