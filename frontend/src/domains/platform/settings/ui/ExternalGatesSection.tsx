/**
 * ExternalGatesSection — конфигурации внешних адаптеров гейтов (jenkins@…).
 * Секрет вводится masked-полем и никогда не возвращается сервером; ID
 * формируется как type@name; Test connection не запускает job.
 */

import { useCallback, useEffect, useMemo, useState } from 'react';
import { Alert, App, Button, Form, Input, Modal, Popconfirm, Select, Space, Switch, Table, Tag } from 'antd';
import { useTranslation } from 'react-i18next';

import { TESTIDS } from '@shared/testids/testids';
import {
  createExternalAdapter,
  deleteExternalAdapter,
  fetchManageableTeams,
  listExternalAdapters,
  testExternalAdapterConnection,
  updateExternalAdapter,
  type ExternalAdapterConfig,
  type ManageableTeam,
  type TestConnectionResult,
} from '../api/externalGatesApi';
import { SettingSection } from './SettingSection';

const PROVIDER_TYPE_OPTIONS = [{ value: 'jenkins', label: 'Jenkins' }];

const CONFIG_TEMPLATE = `connection:
  baseUrl: https://jenkins.example.internal
  username: svc-hgsdlc
job:
  path: folder/job-name
  parameters:
    ENVIRONMENT: preview
completion:
  mode: polling
  timeout: 45m
  polling:
    interval: 10s
`;

interface AdapterFormValues {
  providerType: string;
  displayName: string;
  uniqueName: string;
  configYaml: string;
  secretInput: string;
  activate: boolean;
}

function statusTone(status: string): string {
  if (status === 'active') {
    return 'success';
  }
  if (status === 'disabled') {
    return 'default';
  }
  return 'warning';
}

interface ExternalGatesSectionProps {
  readOnly: boolean;
}

/**
 * Секция внешних гейтов на странице настроек. Команда выбирается автоматически:
 * ADMIN видит фильтр по командам (все команды), FLOW_CONFIGURATOR работает со
 * своей командой без фильтра — бэкенд сам отдаёт только доступные команды.
 */
export function ExternalGatesSection({ readOnly }: ExternalGatesSectionProps): JSX.Element {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const [form] = Form.useForm<AdapterFormValues>();
  // Превью ID: useWatch — хук, вызывается строго на верхнем уровне компонента.
  // Внутри extra у Form.Item он рендерился бы только при открытой модалке —
  // и её закрытие меняло число хуков (React #310, fewer hooks than expected).
  const watchedProviderType = Form.useWatch('providerType', form);
  const watchedUniqueName = Form.useWatch('uniqueName', form);
  const [adapters, setAdapters] = useState<ExternalAdapterConfig[]>([]);
  const [loading, setLoading] = useState(false);
  const [modalOpen, setModalOpen] = useState(false);
  const [editing, setEditing] = useState<ExternalAdapterConfig | null>(null);
  const [testing, setTesting] = useState<string | null>(null);
  const [teams, setTeams] = useState<ManageableTeam[]>([]);
  const [selectedTeamId, setSelectedTeamId] = useState<string | null>(null);
  const teamId = selectedTeamId;

  useEffect(() => {
    let cancelled = false;
    void fetchManageableTeams()
      .then((list) => {
        if (cancelled) return;
        const safe = Array.isArray(list) ? list : [];
        setTeams(safe);
        setSelectedTeamId(safe[0]?.id ?? null);
      })
      .catch(() => {
        if (!cancelled) setTeams([]);
      });
    return () => {
      cancelled = true;
    };
  }, []);

  const reload = useCallback(async (): Promise<void> => {
    if (!teamId) {
      setAdapters([]);
      return;
    }
    setLoading(true);
    try {
      setAdapters(await listExternalAdapters(teamId));
    } catch {
      setAdapters([]);
    } finally {
      setLoading(false);
    }
  }, [teamId]);

  useEffect(() => {
    void reload();
  }, [reload]);

  const openCreate = (): void => {
    setEditing(null);
    form.resetFields();
    form.setFieldsValue({
      providerType: 'jenkins',
      displayName: '',
      uniqueName: '',
      configYaml: CONFIG_TEMPLATE,
      secretInput: '',
      activate: true,
    });
    setModalOpen(true);
  };

  const openEdit = (adapter: ExternalAdapterConfig): void => {
    setEditing(adapter);
    form.resetFields();
    form.setFieldsValue({
      providerType: adapter.provider_type,
      displayName: adapter.display_name,
      uniqueName: adapter.id.includes('@') ? adapter.id.split('@')[1] : adapter.id,
      configYaml: adapter.config_yaml,
      secretInput: '',
      activate: adapter.status === 'active',
    });
    setModalOpen(true);
  };

  const submit = async (): Promise<void> => {
    let values: AdapterFormValues;
    try {
      values = await form.validateFields();
    } catch {
      return; // ошибки полей уже показаны формой
    }
    const id = `${values.providerType}@${values.uniqueName.trim().toLowerCase()}`;
    try {
      if (editing) {
        await updateExternalAdapter(teamId!, editing.id, {
          displayName: values.displayName,
          configYaml: values.configYaml,
          secretInput: values.secretInput ? values.secretInput : undefined,
        });
        message.success(t('settingsPage.externalGatesSaved'));
      } else {
        await createExternalAdapter(teamId!, {
          id,
          providerType: values.providerType,
          displayName: values.displayName,
          configYaml: values.configYaml,
          secretInput: values.secretInput,
          activate: values.activate,
        });
        message.success(t('settingsPage.externalGatesCreated', { id }));
      }
      setModalOpen(false);
      await reload();
    } catch (error) {
      message.error(error instanceof Error ? error.message : String(error));
    }
  };

  const runTest = async (adapter: ExternalAdapterConfig): Promise<void> => {
    setTesting(adapter.id);
    try {
      const result: TestConnectionResult = await testExternalAdapterConnection(teamId!, adapter.id);
      if (result.ok) {
        message.success(t('settingsPage.externalGatesTestOk', { job: result.jobInfo ?? adapter.id }));
      } else {
        message.warning(t('settingsPage.externalGatesTestFail', {
          code: result.code,
          message: result.message,
        }));
      }
    } catch (error) {
      message.error(error instanceof Error ? error.message : String(error));
    } finally {
      setTesting(null);
    }
  };

  const toggleStatus = async (adapter: ExternalAdapterConfig, next: boolean): Promise<void> => {
    try {
      await updateExternalAdapter(teamId!, adapter.id, { status: next ? 'ACTIVE' : 'DISABLED' });
      await reload();
    } catch (error) {
      message.error(error instanceof Error ? error.message : String(error));
    }
  };

  const remove = async (adapter: ExternalAdapterConfig): Promise<void> => {
    try {
      await deleteExternalAdapter(teamId!, adapter.id);
      message.success(t('settingsPage.externalGatesDeleted'));
      await reload();
    } catch (error) {
      message.error(error instanceof Error ? error.message : String(error));
    }
  };

  const columns = useMemo(() => [
    {
      title: t('settingsPage.externalGatesColId'),
      dataIndex: 'id',
      key: 'id',
      render: (id: string) => <code>{id}</code>,
    },
    {
      title: t('settingsPage.externalGatesColName'),
      dataIndex: 'display_name',
      key: 'display_name',
    },
    {
      title: t('settingsPage.externalGatesColStatus'),
      dataIndex: 'status',
      key: 'status',
      render: (status: string) => <Tag color={statusTone(status)}>{status}</Tag>,
    },
    {
      title: t('settingsPage.externalGatesColSecret'),
      dataIndex: 'secret_configured',
      key: 'secret_configured',
      render: (configured: boolean) => (configured
        ? <Tag>{t('settingsPage.externalGatesSecretSet')}</Tag>
        : <Tag color="error">{t('settingsPage.externalGatesSecretMissing')}</Tag>),
    },
    {
      title: t('common.actions'),
      key: 'actions',
      render: (_: unknown, adapter: ExternalAdapterConfig) => (
        <Space size={4} wrap>
          <Button
            size="small"
            loading={testing === adapter.id}
            disabled={readOnly}
            onClick={() => void runTest(adapter)}
            data-testid={TESTIDS.settings.externalGateTestConnection(adapter.id)}
          >
            {t('settingsPage.externalGatesTest')}
          </Button>
          <Button
            size="small"
            disabled={readOnly}
            onClick={() => openEdit(adapter)}
            data-testid={TESTIDS.settings.externalGateEdit(adapter.id)}
          >
            {t('common.edit')}
          </Button>
          <Switch
            size="small"
            checked={adapter.status === 'active'}
            disabled={readOnly}
            onChange={(next) => void toggleStatus(adapter, next)}
          />
          <Popconfirm
            title={t('settingsPage.externalGatesDeleteConfirm')}
            onConfirm={() => void remove(adapter)}
            disabled={readOnly}
          >
            <Button size="small" danger disabled={readOnly}>
              {t('common.delete')}
            </Button>
          </Popconfirm>
        </Space>
      ),
    },
  ], [t, readOnly, testing, teamId]);

  if (!teamId) {
    return (
      <SettingSection title={t('settingsPage.sectionExternalGates')} last>
        <Alert type="warning" showIcon message={t('settingsPage.externalGatesNoTeam')} />
      </SettingSection>
    );
  }

  return (
    <SettingSection
      title={t('settingsPage.sectionExternalGates')}
      desc={t('settingsPage.sectionExternalGatesDesc')}
      extra={(
        <Space size={8} wrap>
          {teams.length > 1 && (
            <Select
              value={selectedTeamId ?? undefined}
              style={{ minWidth: 200 }}
              options={teams.map((team) => ({ value: team.id, label: team.name }))}
              onChange={(value: string) => setSelectedTeamId(value)}
              data-testid={TESTIDS.settings.externalGateTeamSelect}
            />
          )}
          {!readOnly && teamId && (
            <Button
              type="primary"
              size="small"
              onClick={openCreate}
              data-testid={TESTIDS.settings.externalGateCreate}
            >
              {t('settingsPage.externalGatesAdd')}
            </Button>
          )}
        </Space>
      )}
      last
    >
      {adapters.length === 0 && !loading ? (
        <div className="card-muted">{t('settingsPage.externalGatesEmpty')}</div>
      ) : (
        <Table
          size="small"
          rowKey="id"
          loading={loading}
          columns={columns}
          dataSource={adapters}
          pagination={false}
          data-testid={TESTIDS.settings.externalGatesTable}
        />
      )}
      <Modal
        title={editing
          ? t('settingsPage.externalGatesEditTitle', { id: editing.id })
          : t('settingsPage.externalGatesCreateTitle')}
        open={modalOpen}
        onOk={() => void submit()}
        onCancel={() => setModalOpen(false)}
        okText={editing ? t('common.save') : t('common.create')}
        destroyOnClose
      >
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 12 }}
          message={t('settingsPage.externalGatesSecretHint')}
        />
        <Form form={form} layout="vertical">
          <Form.Item
            name="providerType"
            label={t('settingsPage.externalGatesProviderType')}
            rules={[{ required: true }]}
          >
            <Select options={PROVIDER_TYPE_OPTIONS} disabled={!!editing} />
          </Form.Item>
          <Form.Item
            name="displayName"
            label={t('settingsPage.externalGatesDisplayName')}
            rules={[{ required: true }]}
          >
            <Input disabled={readOnly} />
          </Form.Item>
          <Form.Item
            name="uniqueName"
            label={t('settingsPage.externalGatesUniqueId')}
            rules={[
              { required: true },
              { pattern: /^[a-z0-9][a-z0-9_-]{1,127}$/, message: t('settingsPage.externalGatesIdPattern') },
            ]}
            extra={t('settingsPage.externalGatesIdPreview', {
              id: `${watchedProviderType ?? 'jenkins'}@${(watchedUniqueName ?? '').trim().toLowerCase() || '…'}`,
            })}
          >
            <Input disabled={!!editing} placeholder="payments_team" />
          </Form.Item>
          <Form.Item
            name="configYaml"
            label={t('settingsPage.externalGatesConfigYaml')}
            rules={[{ required: true }]}
          >
            <Input.TextArea rows={12} className="mono" disabled={readOnly} />
          </Form.Item>
          <Form.Item
            name="secretInput"
            label={t('settingsPage.externalGatesSecret')}
            rules={editing ? [] : [{ required: true }]}
            extra={editing ? t('settingsPage.externalGatesSecretKeep') : undefined}
          >
            <Input.Password autoComplete="new-password" disabled={readOnly} />
          </Form.Item>
          {!editing && (
            <Form.Item name="activate" label={t('settingsPage.externalGatesActivate')} valuePropName="checked">
              <Switch disabled={readOnly} />
            </Form.Item>
          )}
        </Form>
      </Modal>
    </SettingSection>
  );
}
