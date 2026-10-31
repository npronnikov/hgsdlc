/**
 * LaunchProfilesSection — вкладка «Конфигурации запуска» в настройках проекта:
 * именованные конфигурации запуска (имя, флоу, режимы публикации/гейта)
 * со статусом доступности флоу.
 * Задача (описание + файлы) в конфигурации не хранится. Удалять может только
 * тот, у кого есть права запуска (run_console); бэкенд дублирует гард.
 */

import { useCallback, useEffect, useState } from 'react';
import { App, Button, Spin, Table, Tag, Typography, message } from 'antd';
import { useTranslation } from 'react-i18next';

import { hasPermission, useAuth } from '@shared/index';
import {
  deleteProjectLaunchProfile,
  fetchProjectLaunchProfiles,
  type ProjectLaunchProfile,
} from '@domains/runtime/run-launch';

const HEALTH_COLORS: Record<string, string> = {
  ok: 'success',
  disabled: 'warning',
  missing: 'error',
  unset: 'default',
  unpublished: 'warning',
  retired: 'warning',
};

export function LaunchProfilesSection({ projectId }: { projectId: string }): JSX.Element | null {
  const { t } = useTranslation();
  const { user } = useAuth();
  const [profiles, setProfiles] = useState<ProjectLaunchProfile[]>([]);
  const [loading, setLoading] = useState(true);
  const [messageApi, messageContext] = message.useMessage();
  const { modal } = App.useApp();
  const canDelete = hasPermission(user, 'run_console');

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
      <Typography.Paragraph type="secondary" style={{ marginBottom: 16 }}>
        {t('projectSettings.launchProfilesIntro')}
      </Typography.Paragraph>
      <Table<ProjectLaunchProfile>
        className="launch-profiles-table"
        size="small"
        tableLayout="fixed"
        scroll={{ x: 860 }}
        rowKey="id"
        dataSource={profiles}
        locale={{ emptyText: t('projectSettings.launchProfilesEmpty') }}
        pagination={false}
        columns={[
          {
            title: t('projectSettings.launchProfilesName'),
            dataIndex: 'name',
            width: 200,
            ellipsis: true,
            render: (name: string) => <Typography.Text strong title={name}>{name}</Typography.Text>,
          },
          {
            title: t('projectSettings.launchProfilesFlow'),
            dataIndex: 'flow_canonical_name',
            render: (flow: string, profile) => (
              <div className="launch-profile-flow">
                <Typography.Text className="launch-profile-flow-name" title={flow}>
                  {flow}
                </Typography.Text>
                {profile.flow_status !== 'ok' && (
                  <Tag color={HEALTH_COLORS[profile.flow_status] ?? 'default'}>
                    {t(`projectSettings.launchProfilesFlowStatus.${profile.flow_status}`)}
                  </Tag>
                )}
              </div>
            ),
          },
          {
            title: t('projectSettings.launchProfilesPublish'),
            dataIndex: 'publish_mode',
            width: 130,
            render: (mode: string) => <Tag>{mode}</Tag>,
          },
          {
            title: t('projectSettings.launchProfilesGate'),
            dataIndex: 'gate_mode',
            width: 190,
            render: (mode: string) => <Tag>{mode}</Tag>,
          },
          {
            title: t('common.actions'),
            width: 100,
            align: 'right',
            render: (_, profile) =>
              canDelete ? (
                <Button size="small" danger data-testid={`launch-profile-delete-${profile.id}`}
                  onClick={() => confirmRemove(profile)}>
                  {t('common.delete')}
                </Button>
              ) : null,
          },
        ]}
      />
    </div>
  );
}
