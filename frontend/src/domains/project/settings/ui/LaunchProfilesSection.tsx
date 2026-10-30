/**
 * LaunchProfilesSection — вкладка «Конфигурации запуска» в настройках проекта:
 * именованные конфигурации запуска (имя, флоу, артефакт-репозиторий, режимы
 * публикации/гейта, привязки внешних гейтов) с honest-health протухания.
 * Задача (описание + файлы) в конфигурации не хранится. Удалять может только
 * тот, у кого есть права запуска (run_console); бэкенд дублирует гард.
 */

import { useCallback, useEffect, useState } from 'react';
import { Button, Popconfirm, Space, Spin, Table, Tag, Typography, message } from 'antd';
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

  if (loading) {
    return <div style={{ minHeight: 200, display: 'grid', placeItems: 'center' }}><Spin /></div>;
  }

  return (
    <div data-testid="project-launch-profiles">
      {messageContext}
      <Typography.Paragraph type="secondary" style={{ marginBottom: 16 }}>
        {t('projectSettings.launchProfilesIntro')}
      </Typography.Paragraph>
      <Table<ProjectLaunchProfile>
        size="small"
        rowKey="id"
        dataSource={profiles}
        locale={{ emptyText: t('projectSettings.launchProfilesEmpty') }}
        pagination={false}
        columns={[
          {
            title: t('projectSettings.launchProfilesName'),
            dataIndex: 'name',
            width: 200,
            render: (name: string) => <Typography.Text strong>{name}</Typography.Text>,
          },
          {
            title: t('projectSettings.launchProfilesFlow'),
            dataIndex: 'flow_canonical_name',
            render: (flow: string, profile) => (
              <Space size={4}>
                <Typography.Text code>{flow}</Typography.Text>
                {profile.flow_status !== 'ok' && (
                  <Tag color={HEALTH_COLORS[profile.flow_status] ?? 'default'}>
                    {t(`projectSettings.launchProfilesFlowStatus.${profile.flow_status}`)}
                  </Tag>
                )}
              </Space>
            ),
          },
          {
            title: t('projectSettings.launchProfilesPublish'),
            dataIndex: 'publish_mode',
            width: 110,
            render: (mode: string) => <Tag>{mode}</Tag>,
          },
          {
            title: t('projectSettings.launchProfilesGate'),
            dataIndex: 'gate_mode',
            width: 160,
            render: (mode: string) => <Tag>{mode}</Tag>,
          },
          {
            title: t('projectSettings.launchProfilesRepo'),
            dataIndex: 'flow_repository_alias',
            width: 150,
            render: (alias: string | null, profile) => (
              <Space size={4}>
                {alias ? <Typography.Text code>{alias}</Typography.Text> : <Tag>{t('projectSettings.launchProfilesRepoUnset')}</Tag>}
                {alias && (
                  <Tag color={HEALTH_COLORS[profile.repository_alias_status] ?? 'default'}>
                    {t(`projectSettings.launchProfilesHealth.${profile.repository_alias_status}`)}
                  </Tag>
                )}
              </Space>
            ),
          },
          {
            title: t('projectSettings.launchProfilesBindings'),
            dataIndex: 'bindings_health',
            render: (health: ProjectLaunchProfile['bindings_health']) => (
              <Space size={4} wrap>
                {health.length === 0 && <Tag>{t('projectSettings.launchProfilesNoBindings')}</Tag>}
                {health.map((binding) => (
                  <Tag key={binding.node_id} color={HEALTH_COLORS[binding.status] ?? 'default'}>
                    {binding.node_id} → {binding.display_name || binding.adapter_id}
                    {binding.status !== 'ok'
                      ? ` · ${t(`projectSettings.launchProfilesHealth.${binding.status}`)}`
                      : ''}
                  </Tag>
                ))}
              </Space>
            ),
          },
          {
            title: t('common.actions'),
            width: 90,
            render: (_, profile) =>
              canDelete ? (
                <Popconfirm
                  title={t('projectSettings.launchProfilesDeleteConfirm')}
                  onConfirm={() => void remove(profile)}
                >
                  <Button size="small" danger data-testid={`launch-profile-delete-${profile.id}`}>
                    {t('common.delete')}
                  </Button>
                </Popconfirm>
              ) : null,
          },
        ]}
      />
    </div>
  );
}
