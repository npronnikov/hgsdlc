/**
 * LaunchProfilesSection — вкладка «Конфигурации запуска» в настройках проекта:
 * именованные конфигурации запуска (имя, флоу, режимы публикации/гейта)
 * со статусом доступности флоу.
 * Задача (описание + файлы) в конфигурации не хранится. Удалять может только
 * тот, у кого есть права запуска (run_console); бэкенд дублирует гард.
 */

import { useCallback, useEffect, useState } from 'react';
import { App, Button, Space, Spin, Table, Tag, Typography, message } from 'antd';
import { useTranslation } from 'react-i18next';

import { hasPermission, useAuth } from '@shared/index';
import {
  deleteProjectLaunchProfile,
  fetchProjectLaunchProfiles,
  setProductOwnerProfileAccess,
  type ProjectLaunchProfile,
} from '@domains/runtime/run-launch';
import { LaunchProfileDetailsModal } from './LaunchProfileDetailsModal';

const HEALTH_COLORS: Record<string, string> = {
  ok: 'success',
  disabled: 'warning',
  missing: 'error',
  unset: 'default',
  unpublished: 'warning',
  retired: 'warning',
};

const PUBLISH_MODE_LABELS: Record<string, string> = {
  branch: 'projectSettings.launchProfilesPublishModes.branch',
  direct_push: 'projectSettings.launchProfilesPublishModes.direct_push',
  pr: 'projectSettings.launchProfilesPublishModes.pr',
  local: 'projectSettings.launchProfilesPublishModes.local',
};

const GATE_MODE_LABELS: Record<string, string> = {
  skip_all_gates: 'runLaunch.gateModeSkipAll',
  require_all_gates: 'runLaunch.gateModeRequireAll',
  require_po_gates_only: 'runLaunch.gateModeRequirePoOnly',
};

export function LaunchProfilesSection({ projectId, repositoryAliases = [] }: {
  projectId: string; repositoryAliases?: string[];
}): JSX.Element | null {
  const { t } = useTranslation();
  const { user } = useAuth();
  const [profiles, setProfiles] = useState<ProjectLaunchProfile[]>([]);
  const [viewedProfile, setViewedProfile] = useState<ProjectLaunchProfile | null>(null);
  const [openingAccess, setOpeningAccess] = useState(false);
  const [selectedRepositoryAlias, setSelectedRepositoryAlias] = useState<string | null>(null);
  const [accessSaving, setAccessSaving] = useState(false);
  const [loading, setLoading] = useState(true);
  const [messageApi, messageContext] = message.useMessage();
  const { modal } = App.useApp();
  const canDelete = hasPermission(user, 'run_console');

  const openAccessDialog = (profile: ProjectLaunchProfile): void => {
    const available = profile.flow_repository_alias
      ? repositoryAliases.filter((alias) => alias === profile.flow_repository_alias)
      : repositoryAliases;
    setSelectedRepositoryAlias(available.length === 1 ? available[0] ?? null : null);
    setViewedProfile(profile);
    setOpeningAccess(true);
  };

  const changeAccess = async (profile: ProjectLaunchProfile, shared: boolean,
    repositoryAlias: string | null): Promise<void> => {
    setAccessSaving(true);
    try {
      await setProductOwnerProfileAccess(projectId, profile.id, {
        shared_with_product_owner: shared,
        product_owner_repository_alias: repositoryAlias,
        expected_resource_version: profile.resource_version,
      });
      messageApi.success(t(shared ? 'projectSettings.launchProfilesOpened' : 'projectSettings.launchProfilesRevoked'));
      setViewedProfile(null);
      setOpeningAccess(false);
      await reload();
    } catch (error) {
      messageApi.error(error instanceof Error ? error.message : String(error));
      setViewedProfile(null);
      setOpeningAccess(false);
      await reload();
    } finally {
      setAccessSaving(false);
    }
  };

  const reload = useCallback(async (): Promise<void> => {
    try {
      setProfiles(await fetchProjectLaunchProfiles(projectId));
    } catch (error) {
      messageApi.error(error instanceof Error ? error.message : String(error));
    } finally {
      setLoading(false);
    }
  }, [projectId, messageApi]);

  useEffect(() => {
    void reload();
  }, [reload]);

  const remove = async (profile: ProjectLaunchProfile): Promise<void> => {
    try {
      await deleteProjectLaunchProfile(projectId, profile.id);
      messageApi.success(t('projectSettings.launchProfilesDeleted'));
      await reload();
    } catch (error) {
      messageApi.error(error instanceof Error ? error.message : String(error));
    }
  };

  const confirmRemove = (profile: ProjectLaunchProfile): void => {
    modal.confirm({
      title: t('projectSettings.launchProfilesDeleteConfirm'),
      content: t('projectSettings.launchProfilesDeleteContent', { name: profile.name }),
      okText: t('common.delete'),
      cancelText: t('common.cancel'),
      okButtonProps: { danger: true },
      onOk: () => remove(profile),
    });
  };

  if (loading) {
    return <div style={{ minHeight: 200, display: 'grid', placeItems: 'center' }}><Spin /></div>;
  }

  return (
    <div className="project-launch-profiles" data-testid="project-launch-profiles">
      {messageContext}
      <Table<ProjectLaunchProfile>
        className="launch-profiles-table"
        size="small"
        tableLayout="fixed"
        scroll={{ x: 800 }}
        rowKey="id"
        dataSource={profiles}
        locale={{ emptyText: t('projectSettings.launchProfilesEmpty') }}
        pagination={false}
        columns={[
          {
            title: t('projectSettings.launchProfilesNameFlow'),
            dataIndex: 'name',
            width: 280,
            render: (name: string, profile) => (
              <div className="launch-profile-identification">
                <Typography.Text strong className="launch-profile-name" title={name}>
                  {name}
                </Typography.Text>
                <div className="launch-profile-flow">
                  <Typography.Text className="launch-profile-flow-name" title={profile.flow_canonical_name}>
                    {profile.flow_canonical_name}
                  </Typography.Text>
                  {profile.flow_status !== 'ok' && (
                    <Tag color={HEALTH_COLORS[profile.flow_status] ?? 'default'}>
                      {t(`projectSettings.launchProfilesFlowStatus.${profile.flow_status}`)}
                    </Tag>
                  )}
                </div>
              </div>
            ),
          },
          {
            title: t('projectSettings.launchProfilesPublish'),
            dataIndex: 'publish_mode',
            width: 110,
            className: 'launch-profile-mode-cell',
            render: (mode: string) => (
              <Tag className="launch-profile-mode-tag">
                {PUBLISH_MODE_LABELS[mode] ? t(PUBLISH_MODE_LABELS[mode]) : mode}
              </Tag>
            ),
          },
          {
            title: t('projectSettings.launchProfilesGate'),
            dataIndex: 'gate_mode',
            width: 145,
            className: 'launch-profile-mode-cell',
            render: (mode: string) => (
              <Tag className="launch-profile-mode-tag">
                {GATE_MODE_LABELS[mode] ? t(GATE_MODE_LABELS[mode]) : mode}
              </Tag>
            ),
          },
          {
            title: t('projectSettings.launchProfilesPoAccess'),
            dataIndex: 'shared_with_product_owner',
            width: 135,
            render: (shared: boolean) => <Tag color={shared ? 'success' : 'default'}>
              {t(shared ? 'projectSettings.launchProfilesOpen' : 'projectSettings.launchProfilesClosed')}
            </Tag>,
          },
          {
            title: t('common.actions'),
            width: 320,
            align: 'left',
            className: 'launch-profile-actions-cell',
            render: (_, profile) => (
              <Space size={4} className="launch-profile-actions">
                <Button size="small"
                  aria-label={t('projectSettings.launchProfilesViewNamed', { name: profile.name })}
                  onClick={() => setViewedProfile(profile)}>
                  {t('projectSettings.launchProfilesView')}
                </Button>
                {canDelete && (profile.shared_with_product_owner ? (
                  <Button size="small" onClick={() => void changeAccess(profile, false, null)}>
                    {t('projectSettings.launchProfilesRevokeAccess')}
                  </Button>
                ) : (
                  <Button size="small" onClick={() => openAccessDialog(profile)}>
                    {t('projectSettings.launchProfilesOpenAccess')}
                  </Button>
                ))}
                {canDelete && (
                  <Button size="small" danger
                    data-testid={`launch-profile-delete-${profile.id}`}
                    onClick={() => confirmRemove(profile)}>
                    {t('common.delete')}
                  </Button>
                )}
              </Space>
            ),
          },
        ]}
      />
      <LaunchProfileDetailsModal profile={viewedProfile} onClose={() => {
        setViewedProfile(null);
        setOpeningAccess(false);
      }} onOpenAccess={openingAccess && viewedProfile
        ? (alias) => { void changeAccess(viewedProfile, true, alias); } : undefined}
        repositoryAliases={viewedProfile?.flow_repository_alias
          ? repositoryAliases.filter((alias) => alias === viewedProfile.flow_repository_alias)
          : repositoryAliases}
        selectedRepositoryAlias={selectedRepositoryAlias}
        onRepositoryAliasChange={setSelectedRepositoryAlias}
        accessSaving={accessSaving} />
    </div>
  );
}
