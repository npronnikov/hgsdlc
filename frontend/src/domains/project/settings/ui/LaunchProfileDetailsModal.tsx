import { Button, Descriptions, Modal, Select, Space, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';

import type { ProjectLaunchProfile } from '@domains/runtime/run-launch';

const HEALTH_COLORS: Record<string, string> = {
  ok: 'success',
  disabled: 'warning',
  missing: 'error',
  unset: 'default',
  unpublished: 'warning',
  retired: 'warning',
};

export function LaunchProfileDetailsModal({
  profile,
  onClose,
  onOpenAccess,
  repositoryAliases = [],
  selectedRepositoryAlias,
  onRepositoryAliasChange,
  accessSaving = false,
}: {
  profile: ProjectLaunchProfile | null;
  onClose: () => void;
  onOpenAccess?: (repositoryAlias: string) => void;
  repositoryAliases?: string[];
  selectedRepositoryAlias?: string | null;
  onRepositoryAliasChange?: (repositoryAlias: string) => void;
  accessSaving?: boolean;
}): JSX.Element {
  const { t, i18n } = useTranslation();
  if (!profile) return <></>;

  const formatDate = (value: string): string => new Date(value).toLocaleString(i18n.language);
  const bindings = Object.entries(profile.external_gate_bindings);

  return (
    <Modal
      open
      title={t('projectSettings.launchProfilesDetailsTitle', { name: profile.name })}
      onCancel={onClose}
      width={640}
      footer={<Space>
        <Button onClick={onClose}>{t('common.close')}</Button>
        {onOpenAccess && <Button type="primary" loading={accessSaving}
          disabled={!selectedRepositoryAlias}
          onClick={() => selectedRepositoryAlias && onOpenAccess(selectedRepositoryAlias)}>
          {t('projectSettings.launchProfilesOpenAccessConfirm')}
        </Button>}
      </Space>}
    >
      <Descriptions bordered size="small" column={1} className="launch-profile-details">
        <Descriptions.Item label={t('projectSettings.launchProfilesName')}>
          {profile.name}
        </Descriptions.Item>
        <Descriptions.Item label={t('projectSettings.launchProfilesFlow')}>
          <Space size={8} wrap>
            <Typography.Text code>{profile.flow_canonical_name}</Typography.Text>
            {profile.flow_status !== 'ok' && (
              <Tag color={HEALTH_COLORS[profile.flow_status] ?? 'default'}>
                {t(`projectSettings.launchProfilesFlowStatus.${profile.flow_status}`)}
              </Tag>
            )}
          </Space>
        </Descriptions.Item>
        <Descriptions.Item label={t('projectSettings.launchProfilesRepo')}>
          <Space size={8} wrap>
            <span>{profile.flow_repository_alias || t('projectSettings.launchProfilesRepoUnset')}</span>
            {profile.flow_repository_alias && profile.repository_alias_status !== 'ok' && (
              <Tag color={HEALTH_COLORS[profile.repository_alias_status] ?? 'default'}>
                {t(`projectSettings.launchProfilesHealth.${profile.repository_alias_status}`)}
              </Tag>
            )}
          </Space>
        </Descriptions.Item>
        {onOpenAccess && <Descriptions.Item label={t('projectSettings.launchProfilesLaunchRepo')}>
          <Select value={selectedRepositoryAlias || undefined}
            onChange={onRepositoryAliasChange} style={{ width: '100%' }}
            options={repositoryAliases.map((alias) => ({ value: alias, label: alias }))}
            disabled={repositoryAliases.length <= 1}
            placeholder={t('projectSettings.launchProfilesChooseRepo')} />
        </Descriptions.Item>}
        <Descriptions.Item label={t('projectSettings.launchProfilesPublish')}>
          {profile.publish_mode}
        </Descriptions.Item>
        <Descriptions.Item label={t('projectSettings.launchProfilesGate')}>
          {profile.gate_mode}
        </Descriptions.Item>
        <Descriptions.Item label={t('projectSettings.launchProfilesBindings')}>
          {bindings.length === 0 ? t('projectSettings.launchProfilesNoBindings') : (
            <div className="launch-profile-bindings">
              {bindings.map(([nodeId, adapterId]) => {
                const health = profile.bindings_health.find((item) => item.node_id === nodeId);
                return (
                  <div key={nodeId} className="launch-profile-binding">
                    <Typography.Text code>{nodeId} → {adapterId}</Typography.Text>
                    {health && health.status !== 'ok' && (
                      <Tag color={HEALTH_COLORS[health.status] ?? 'default'}>
                        {t(`projectSettings.launchProfilesHealth.${health.status}`)}
                      </Tag>
                    )}
                  </div>
                );
              })}
            </div>
          )}
        </Descriptions.Item>
        <Descriptions.Item label={t('projectSettings.launchProfilesCreatedBy')}>
          {profile.created_by}
        </Descriptions.Item>
        <Descriptions.Item label={t('projectSettings.launchProfilesCreatedAt')}>
          {formatDate(profile.created_at)}
        </Descriptions.Item>
        <Descriptions.Item label={t('projectSettings.launchProfilesUpdatedAt')}>
          {formatDate(profile.updated_at)}
        </Descriptions.Item>
      </Descriptions>
    </Modal>
  );
}
