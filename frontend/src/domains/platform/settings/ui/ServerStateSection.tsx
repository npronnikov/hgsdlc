/**
 * Два серверных раздела в настройках: редактируемые параметры и мониторинг.
 * Форма параметров живёт отдельно от формы SettingsPage; метрики опрашиваются
 * только при открытом мониторинге.
 */

import { useEffect, useRef, useState } from 'react';
import { Button, DatePicker, Form, Input, InputNumber, Modal, Segmented, Table, Typography } from 'antd';
import { LeftOutlined, RightOutlined } from '@ant-design/icons';
import type { ColumnsType } from 'antd/es/table';
import { useTranslation } from 'react-i18next';
import dayjs from 'dayjs';
import type { Dayjs } from 'dayjs';
import { HeaderActionsPortal } from '@app/shell';
import { StatusTag, TESTIDS } from '@shared/index';
import { useServerStateMetrics, useWorkspaceCleanup } from '../hooks';
import { formatBytes } from '../lib';
import type {
  ServerStateSettings,
  ServerStateWindowMinutes,
  WorkspaceCleanupLogEntry,
} from '../model';
import { AppLogsSection } from './AppLogsSection';
import { ServerStateChart } from './ServerStateChart';
import { SettingRow, SettingSection } from './SettingSection';

const { Text } = Typography;

interface ServerStateSectionProps {
  mode: 'settings' | 'monitoring';
  readOnly: boolean;
  /** Показать «Журнал сервера» в мониторинге (ADMIN-only, бэкенд: requireLogsView) */
  showAppLogs?: boolean;
  monacoTheme?: string;
}

export function ServerStateSection({
  mode,
  readOnly,
  showAppLogs = false,
  monacoTheme = 'vs',
}: ServerStateSectionProps): JSX.Element {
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
    triggerPurge,
  } = useWorkspaceCleanup(readOnly);
  const {
    windowMinutes,
    setWindowMinutes,
    stepsBack,
    stepBack,
    stepForward,
    canGoForward,
    bounds,
    samples,
    latest,
    intervalSeconds,
    stale,
  } = useServerStateMetrics(readOnly || mode !== 'monitoring');
  const [form] = Form.useForm<ServerStateSettings>();
  const settingsApplied = useRef(false);
  const [purgeOpen, setPurgeOpen] = useState(false);
  const [purgeDate, setPurgeDate] = useState<Dayjs | null>(null);

  const handlePurge = async (): Promise<void> => {
    if (!purgeDate || purgeDate.isAfter(dayjs().subtract(1, 'day'), 'day')) return;
    const deleted = await triggerPurge(purgeDate.add(1, 'day').startOf('day').toISOString());
    if (deleted) {
      setPurgeOpen(false);
      setPurgeDate(null);
    }
  };

  useEffect(() => {
    // серверские значения применяем ровно один раз — повторное setFieldsValue затёрло бы правки пользователя
    if (mode !== 'settings' || !settingsLoaded || settingsApplied.current) {
      return;
    }
    settingsApplied.current = true;
    form.setFieldsValue(settings);
  }, [form, mode, settings, settingsLoaded]);

  const handleSave = async (): Promise<void> => {
    try {
      const values = await form.validateFields();
      await saveSettings(values);
      // при открытии мониторинга poll прочитает сохранённый интервал
    } catch {
      // validation error
    }
  };

  // Дата добавляется к подписи диапазона только на историческом окне, перешедшем полночь
  const rangeFormat =
    stepsBack > 0 && dayjs(bounds.from).format('YYYY-MM-DD') !== dayjs(bounds.to).format('YYYY-MM-DD')
      ? 'MMM D HH:mm'
      : 'HH:mm';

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
      {mode === 'settings' && <HeaderActionsPortal>
        <Button
          type="primary"
          loading={saving}
          disabled={readOnly || !settingsLoaded}
          onClick={() => void handleSave()}
        >
          {t('common.save')}
        </Button>
      </HeaderActionsPortal>}
      {mode === 'monitoring' && <SettingSection title={t('settingsPage.serverState.chartTitle')}>
      {readOnly ? (
        <div
          style={{
            height: 220,
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'center',
            border: '1px solid var(--border)',
            borderRadius: 6,
            color: 'var(--text-muted)',
            fontSize: 12.5,
          }}
        >
          {t('settingsPage.serverState.readOnlyHint')}
        </div>
      ) : (
        <>
          <div
            style={{
              display: 'flex',
              alignItems: 'center',
              gap: 8,
              marginBottom: 8,
              flexWrap: 'wrap',
            }}
          >
            <Segmented
              data-testid={TESTIDS.serverState.windowSize}
              value={windowMinutes}
              onChange={(value) => setWindowMinutes(value as ServerStateWindowMinutes)}
              options={[
                { label: t('settingsPage.serverState.windowMinutes', { n: 60 }), value: 60 },
                { label: t('settingsPage.serverState.windowMinutes', { n: 15 }), value: 15 },
              ]}
            />
            <Button
              data-testid={TESTIDS.serverState.windowPrev}
              aria-label={t('settingsPage.serverState.prevPeriod')}
              icon={<LeftOutlined />}
              onClick={stepBack}
            />
            <Button
              data-testid={TESTIDS.serverState.windowNext}
              aria-label={t('settingsPage.serverState.nextPeriod')}
              icon={<RightOutlined />}
              onClick={stepForward}
              disabled={!canGoForward}
            />
            <span style={{ fontSize: 12, color: 'var(--text-muted)', fontVariantNumeric: 'tabular-nums' }}>
              {dayjs(bounds.from).format(rangeFormat)}–{dayjs(bounds.to).format(rangeFormat)}
            </span>
            {stale && stepsBack === 0 && (
              <span style={{ fontSize: 12, color: 'var(--warning)' }}>
                {t('settingsPage.serverState.staleData')}
              </span>
            )}
          </div>
          <ServerStateChart
            samples={samples}
            bounds={bounds}
            latest={latest}
            byteUnits={byteUnits}
            intervalSeconds={intervalSeconds}
          />
        </>
      )}
      </SettingSection>}
      {mode === 'settings' && <Form form={form} component={false} disabled={readOnly || !settingsLoaded}>
      <SettingSection
        title={t('settingsPage.workspaceCleanup')}
        desc={t('settingsPage.workspaceCleanupDesc')}
        extra={(
          <Button
            danger
            onClick={() => { setPurgeDate(null); setPurgeOpen(true); }}
            loading={running}
            disabled={readOnly}
          >
            {t('settingsPage.cleanupNow')}
          </Button>
        )}
      >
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
      </SettingSection>
      <SettingSection title={t('settingsPage.serverState.collectionTitle')} last>
        <SettingRow
          label={t('settingsPage.serverState.samplingIntervalSeconds')}
          hint={t('settingsPage.serverState.samplingIntervalSecondsHint')}
        >
          <Form.Item
            name="server_metric_interval_seconds"
            noStyle
            rules={[{ required: true, message: t('settingsPage.fieldRequired') }]}
          >
            <InputNumber min={5} max={3600} precision={0} style={{ width: 120 }} placeholder="10" />
          </Form.Item>
        </SettingRow>
        <SettingRow
          label={t('settingsPage.serverState.retentionDays')}
          hint={t('settingsPage.serverState.retentionDaysHint')}
        >
          <Form.Item
            name="server_metric_retention_days"
            noStyle
            rules={[{ required: true, message: t('settingsPage.fieldRequired') }]}
          >
            <InputNumber min={1} max={90} precision={0} style={{ width: 120 }} placeholder="7" />
          </Form.Item>
        </SettingRow>
      </SettingSection>
      </Form>}
      {mode === 'settings' && <Modal
        title={t('settingsPage.purgeRunsTitle')}
        open={purgeOpen}
        onCancel={() => {
          if (!running) {
            setPurgeOpen(false);
            setPurgeDate(null);
          }
        }}
        onOk={() => void handlePurge()}
        okText={t('settingsPage.purgeRunsConfirm')}
        okButtonProps={{ danger: true, disabled: !purgeDate || purgeDate.isAfter(dayjs().subtract(1, 'day'), 'day') }}
        confirmLoading={running}
        cancelButtonProps={{ disabled: running }}
        closable={!running}
        maskClosable={!running}
        destroyOnHidden
      >
        <p>{t('settingsPage.purgeRunsWarning')}</p>
        <label htmlFor="purge-runs-date" style={{ display: 'block', marginBottom: 8 }}>
          {t('settingsPage.purgeRunsDate')}
        </label>
        <DatePicker
          id="purge-runs-date"
          aria-label={t('settingsPage.purgeRunsDate')}
          value={purgeDate}
          defaultPickerValue={dayjs().subtract(1, 'day')}
          onChange={setPurgeDate}
          disabled={running}
          disabledDate={(date) => date.isAfter(dayjs().subtract(1, 'day'), 'day')}
        />
      </Modal>}
      {mode === 'monitoring' && <SettingSection
        title={t('settingsPage.workspaceCleanup')}
        last={!showAppLogs}
      >
      {status && (
        <Text style={{ fontSize: 12.5, color: 'var(--text-muted)' }}>
          {t('settingsPage.diskFreeSpace', {
            free: formatBytes(status.disk.free_bytes, byteUnits),
            total: formatBytes(status.disk.total_bytes, byteUnits),
          })}
        </Text>
      )}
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
      </SettingSection>}
      {mode === 'monitoring' && showAppLogs && <AppLogsSection monacoTheme={monacoTheme} />}
    </>
  );
}
