/**
 * WorkspaceCleanupSection — блок авто-очистки воркспейсов ранов: свободное место,
 * 4 настройки (Save — в хедере через HeaderActionsPortal, локальная Form вне
 * родительской Form SettingsPage, паттерн webhooks), лог очисток и ручной запуск.
 */

import { useEffect, useRef } from 'react';
import { Button, Form, Input, InputNumber, Table, Typography } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { useTranslation } from 'react-i18next';
import { HeaderActionsPortal } from '@app/shell';
import { StatusTag } from '@shared/index';
import { useWorkspaceCleanup } from '../hooks';
import { formatBytes } from '../lib';
import type { WorkspaceCleanupLogEntry, WorkspaceCleanupSettings } from '../model';
import { SettingRow, SettingSection } from './SettingSection';

const { Text } = Typography;

interface WorkspaceCleanupSectionProps {
  readOnly: boolean;
}

export function WorkspaceCleanupSection({ readOnly }: WorkspaceCleanupSectionProps): JSX.Element {
  const { t } = useTranslation();
  const {
    status,
    settings,
    settingsLoaded,
    loading,
    saving,
    running,
    byteUnits,
    saveSettings,
    triggerCleanup,
  } = useWorkspaceCleanup(readOnly);
  const [form] = Form.useForm<WorkspaceCleanupSettings>();
  const settingsApplied = useRef(false);

  useEffect(() => {
    // серверские значения применяем ровно один раз — повторное setFieldsValue затёрло бы правки пользователя
    if (!settingsLoaded || settingsApplied.current) {
      return;
    }
    settingsApplied.current = true;
    form.setFieldsValue(settings);
  }, [form, settings, settingsLoaded]);

  const handleSave = async (): Promise<void> => {
    try {
      const values = await form.validateFields();
      await saveSettings(values);
    } catch {
      // validation error
    }
  };

  const columns: ColumnsType<WorkspaceCleanupLogEntry> = [
    {
      title: t('settingsPage.colWhen'),
      dataIndex: 'cleaned_at',
      width: 180,
      render: (value: string) => new Date(value).toLocaleString(),
    },
    {
      title: t('settingsPage.colRun'),
      dataIndex: 'run_id',
      render: (value: string) => (
        <span style={{ fontFamily: 'monospace', fontSize: 11.5, color: 'var(--text-muted)' }}>
          {value.length > 8 ? `${value.slice(0, 8)}…` : value}
        </span>
      ),
    },
    {
      title: t('settingsPage.status'),
      dataIndex: 'run_status',
      width: 120,
      render: (value: string) => <StatusTag value={value} />,
    },
    {
      title: t('settingsPage.colSize'),
      dataIndex: 'size_bytes',
      width: 100,
      render: (value: number) => formatBytes(value, byteUnits),
    },
    {
      title: t('settingsPage.colReason'),
      dataIndex: 'reason',
      render: (value: WorkspaceCleanupLogEntry['reason']) =>
        value === 'low_space'
          ? t('settingsPage.cleanupReasonLowSpace')
          : t('settingsPage.cleanupReasonAge'),
    },
  ];

  return (
    <>
      <HeaderActionsPortal>
        <Button
          type="primary"
          loading={saving}
          disabled={readOnly || !settingsLoaded}
          onClick={() => void handleSave()}
        >
          {t('common.save')}
        </Button>
      </HeaderActionsPortal>
      <SettingSection
        title={t('settingsPage.workspaceCleanup')}
        desc={t('settingsPage.workspaceCleanupDesc')}
      >
      {status && (
        <Text style={{ fontSize: 12.5, color: 'var(--text-muted)' }}>
          {t('settingsPage.diskFreeSpace', {
            free: formatBytes(status.disk.free_bytes, byteUnits),
            total: formatBytes(status.disk.total_bytes, byteUnits),
          })}
        </Text>
      )}

      <Form form={form} component={false} disabled={readOnly || !settingsLoaded}>
        <SettingRow label={t('settingsPage.diskMinFree')} hint={t('settingsPage.diskMinFreeHint')}>
          <Form.Item
            name="disk_min_free_gb"
            noStyle
            rules={[{ required: true, message: t('settingsPage.fieldRequired') }]}
          >
            <InputNumber
              min={0}
              max={1024}
              precision={0}
              style={{ width: 140 }}
              suffix={t('settingsPage.gigabytesShort')}
              placeholder="10"
            />
          </Form.Item>
        </SettingRow>
        <SettingRow
          label={t('settingsPage.workspaceRetentionTerminal')}
          hint={t('settingsPage.workspaceRetentionTerminalHint')}
        >
          <Form.Item
            name="workspace_retention_days_terminal"
            noStyle
            rules={[{ required: true, message: t('settingsPage.fieldRequired') }]}
          >
            <InputNumber min={1} max={3650} precision={0} style={{ width: 120 }} placeholder="3" />
          </Form.Item>
        </SettingRow>
        <SettingRow
          label={t('settingsPage.workspaceRetentionActive')}
          hint={t('settingsPage.workspaceRetentionActiveHint')}
        >
          <Form.Item
            name="workspace_retention_days_active"
            noStyle
            rules={[{ required: true, message: t('settingsPage.fieldRequired') }]}
          >
            <InputNumber min={1} max={3650} precision={0} style={{ width: 120 }} placeholder="10" />
          </Form.Item>
        </SettingRow>
        <SettingRow
          label={t('settingsPage.workspaceCleanupCron')}
          hint={t('settingsPage.workspaceCleanupCronHint')}
        >
          <Form.Item
            name="workspace_cleanup_cron"
            noStyle
            rules={[{ required: true, message: t('settingsPage.workspaceCleanupCronRequired') }]}
          >
            <Input style={{ width: 200 }} placeholder="0 0 * * * *" />
          </Form.Item>
        </SettingRow>
      </Form>

      <div>
        <div
          style={{
            display: 'flex',
            justifyContent: 'space-between',
            alignItems: 'center',
            gap: 12,
            marginBottom: 10,
          }}
        >
          <div style={{ fontSize: 13, fontWeight: 600 }}>{t('settingsPage.cleanupLog')}</div>
          <Button
            onClick={() => void triggerCleanup()}
            loading={running}
            disabled={readOnly}
          >
            {t('settingsPage.cleanupNow')}
          </Button>
        </div>
        <Table<WorkspaceCleanupLogEntry>
          rowKey={(record) => `${record.cleaned_at}|${record.run_id}`}
          size="small"
          loading={loading}
          pagination={{ pageSize: 10 }}
          dataSource={status?.log ?? []}
          columns={columns}
          locale={{ emptyText: t('settingsPage.noCleanupEntries') }}
        />
      </div>
      </SettingSection>
    </>
  );
}
