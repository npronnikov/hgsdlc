/**
 * Настройки сервера и две панели мониторинга: память и очистка.
 * Форма параметров живёт отдельно от формы SettingsPage; метрики опрашиваются
 * только при открытом мониторинге.
 */

import { useEffect, useRef, useState } from 'react';
import { Alert, Button, Checkbox, DatePicker, Form, Input, InputNumber, Modal, Segmented, Table, Typography } from 'antd';
import { LeftOutlined, RightOutlined } from '@ant-design/icons';
import type { ColumnsType } from 'antd/es/table';
import { useTranslation } from 'react-i18next';
import { Link, useSearchParams } from 'react-router-dom';
import dayjs from 'dayjs';
import type { Dayjs } from 'dayjs';
import { HeaderActionsPortal } from '@app/shell';
import { StatusTag, TESTIDS } from '@shared/index';
import { useServerStateMetrics, useWorkspaceCleanup } from '../hooks';
import { useWorkspaceCleanupLog } from '../hooks/useWorkspaceCleanupLog';
import { useSystemJobSchedules } from '../hooks/useSystemJobSchedules';
import type { WorkerSelection } from '../hooks/useWorkerSelection';
import { formatBytes } from '../lib';
import type {
  ServerStateSettings,
  ServerStateWindowMinutes,
  WorkspaceCleanupLogEntry,
} from '../model';
import { ServerStateChart } from './ServerStateChart';
import { SettingRow, SettingSection } from './SettingSection';
import { WorkerTabs } from './WorkerTabs';
import { formatTiming } from './jobDisplay';

const { Text } = Typography;

interface ServerStateSectionProps {
  mode: 'settings' | 'memory' | 'cleanup';
  readOnly: boolean;
  workerSelection?: WorkerSelection;
}

export function ServerStateSection({
  mode,
  readOnly,
  workerSelection,
}: ServerStateSectionProps): JSX.Element {
  const { t, i18n } = useTranslation();
  const [searchParams] = useSearchParams();
  const focus = searchParams.get('focus');
  const isMaintenance = mode === 'settings';
  const [cleanupScope, setCleanupScope] = useState<'worker' | 'all'>('worker');
  const scopedCleanup = mode === 'cleanup' && workerSelection != null;
  const canFilterCleanup = scopedCleanup && workerSelection.workerSelectionRequired;
  const filterCleanup = canFilterCleanup && cleanupScope === 'worker';
  const cleanupWorkerId = filterCleanup ? workerSelection.selectedWorker?.worker_id : undefined;
  const cleanupLog = useWorkspaceCleanupLog(
    isMaintenance || (scopedCleanup && workerSelection.workerDirectoryLoaded && (!filterCleanup || cleanupWorkerId != null)),
    cleanupWorkerId,
  );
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
  } = useWorkspaceCleanup(mode !== 'cleanup' || scopedCleanup, !isMaintenance);
  const { schedules } = useSystemJobSchedules(undefined, isMaintenance);
  const metrics = useServerStateMetrics(mode !== 'memory', workerSelection);
  const {
    selectedWorker,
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
  } = metrics;
  const disk = scopedCleanup ? null : status?.disk;
  const [form] = Form.useForm<ServerStateSettings>();
  const settingsApplied = useRef(false);
  const [purgeOpen, setPurgeOpen] = useState(false);
  const [purgeDate, setPurgeDate] = useState<Dayjs | null>(null);
  const [includeBenchmarkRuns, setIncludeBenchmarkRuns] = useState(false);

  useEffect(() => {
    if (!isMaintenance || !focus || !['workspace', 'metrics', 'history', 'assistant'].includes(focus)) return;
    const section = document.getElementById(`maintenance-${focus}`);
    section?.focus({ preventScroll: true });
    section?.scrollIntoView?.({ block: 'start' });
  }, [focus, isMaintenance]);

  const jobLink = (job: string, label: string) => {
    const next = new URLSearchParams(searchParams);
    for (const param of ['focus', 'job', 'worker', 'view']) next.delete(param);
    next.set('section', 'background-jobs');
    next.set('job', job);
    return <Link to={{ pathname: '/settings', search: next.toString() }}>{label}</Link>;
  };

  const observedSchedule = (job: string) => {
    const scheduler = schedules?.scheduler;
    const schedulerTiming = scheduler?.running && scheduler.databaseAvailable
      ? scheduler.entries.find((entry) => entry.jobName === job && entry.targetKind === 'GLOBAL')?.timing
      : undefined;
    const timing = job === 'workspace-cleanup-queue'
      ? schedules?.local.find((entry) => entry.name === job)?.timing
      : schedulerTiming;
    return <Text type="secondary">{t('settingsPage.maintenance.observedSchedule', {
      schedule: formatTiming(timing, new Intl.NumberFormat(i18n.resolvedLanguage), t),
    })}</Text>;
  };

  const handlePurge = async (): Promise<void> => {
    if (readOnly || !purgeDate || purgeDate.isAfter(dayjs().subtract(1, 'day'), 'day')) return;
    const deleted = await triggerPurge(purgeDate.add(1, 'day').startOf('day').toISOString(), includeBenchmarkRuns);
    if (deleted) {
      setPurgeOpen(false);
      setPurgeDate(null);
      setIncludeBenchmarkRuns(false);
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
    if (readOnly || !settingsLoaded) return;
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
      render: (value: string, entry) => (
        <>
          <Typography.Text code>{value.length > 8 ? `${value.slice(0, 8)}…` : value}</Typography.Text>
          {canFilterCleanup && !filterCleanup && (
            <div className="worker-cleanup-owner">
              {entry.worker_id === 'worker_solo' ? t('settingsPage.serverState.workerSolo')
                : entry.worker_id ?? t('settingsPage.cleanupUnknownWorker')}
            </div>
          )}
        </>
      ),
    },
    ...(isMaintenance ? [{
      title: t('settingsPage.serverState.workerColumn'),
      dataIndex: 'worker_id',
      render: (value: WorkspaceCleanupLogEntry['worker_id']) => (
        <Text style={{ overflowWrap: 'anywhere' }}>
          {value === 'worker_solo' ? t('settingsPage.serverState.workerSolo') : value ?? t('settingsPage.cleanupUnknownWorker')}
        </Text>
      ),
    }] : []),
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
      {mode === 'memory' && <SettingSection title={t('settingsPage.serverState.chartTitle')} last>
          {workerSelection == null && <WorkerTabs selection={metrics} />}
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
            {selectedWorker && !selectedWorker.online && (
              <Text type="warning">{t('settingsPage.serverState.workerOffline')}</Text>
            )}
            {stale && stepsBack === 0 && (
              <span style={{ fontSize: 12, color: 'var(--warning)' }}>
                {t('settingsPage.serverState.staleData')}
              </span>
            )}
          </div>
          <ServerStateChart
            key={selectedWorker?.worker_id}
            samples={samples}
            bounds={bounds}
            latest={latest}
            byteUnits={byteUnits}
            intervalSeconds={intervalSeconds}
          />
      </SettingSection>}
      {mode === 'settings' && <Form form={form} component={false} disabled={readOnly || !settingsLoaded}>
      <SettingSection
        id="maintenance-workspace"
        title={t('settingsPage.maintenance.workspaceTitle')}
        desc={t('settingsPage.workspaceCleanupDesc')}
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
            <Input aria-label={t('settingsPage.workspaceCleanupCron')} style={{ width: 200 }} placeholder="0 0 3 * * *" />
          </Form.Item>
        </SettingRow>
        {observedSchedule('workspace-cleanup-queue')}
        {jobLink('workspace-cleanup-queue', t('settingsPage.maintenance.scheduleAndState'))}
      </SettingSection>
      <SettingSection id="maintenance-metrics" title={t('settingsPage.maintenance.metricsTitle')} desc={t('settingsPage.maintenance.metricsDesc')}>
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
        {jobLink('server-metric-sample', t('settingsPage.maintenance.metricSampleJob'))}
        {jobLink('worker-metric-prune', t('settingsPage.maintenance.metricPruneJob'))}
      </SettingSection>
      <SettingSection id="maintenance-history" title={t('settingsPage.maintenance.historyTitle')} desc={t('settingsPage.maintenance.historyDesc')}>
        <SettingRow label={t('settingsPage.maintenance.historyRetention')}>
          <Form.Item name="scheduler_history_retention_days" noStyle rules={[
            { required: true, type: 'integer', min: 1, max: 2147483647, message: t('settingsPage.maintenance.historyValidation') },
          ]}>
            <InputNumber aria-label={t('settingsPage.maintenance.historyRetention')} min={1} max={2147483647} precision={0} style={{ width: 120 }} />
          </Form.Item>
        </SettingRow>
        {observedSchedule('scheduler-history-prune')}
        {jobLink('scheduler-history-prune', t('settingsPage.maintenance.scheduleAndState'))}
      </SettingSection>
      <SettingSection id="maintenance-assistant" title={t('settingsPage.maintenance.assistantTitle')} desc={t('settingsPage.maintenance.assistantDesc')}>
        <SettingRow label={t('settingsPage.maintenance.assistantRetention')}>
          <Form.Item name="assistant_chat_retention_days" noStyle rules={[
            { required: true, type: 'integer', min: 0, max: 2147483647, message: t('settingsPage.maintenance.assistantValidation') },
          ]}>
            <InputNumber aria-label={t('settingsPage.maintenance.assistantRetention')} min={0} max={2147483647} precision={0} style={{ width: 120 }} />
          </Form.Item>
        </SettingRow>
        {observedSchedule('assistant-chat-expiry')}
        {jobLink('assistant-chat-expiry', t('settingsPage.maintenance.scheduleAndState'))}
      </SettingSection>
      </Form>}
      {mode === 'settings' && <Modal
        title={t('settingsPage.purgeRunsTitle')}
        open={purgeOpen}
        onCancel={() => {
          if (!running) {
            setPurgeOpen(false);
            setPurgeDate(null);
            setIncludeBenchmarkRuns(false);
          }
        }}
        onOk={() => void handlePurge()}
        okText={t('settingsPage.purgeRunsConfirm')}
        okButtonProps={{ danger: true, disabled: readOnly || !purgeDate || purgeDate.isAfter(dayjs().subtract(1, 'day'), 'day') }}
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
        <div style={{ marginTop: 16 }}>
          <Checkbox checked={includeBenchmarkRuns} onChange={(event) => setIncludeBenchmarkRuns(event.target.checked)} disabled={running}>
            {t('settingsPage.includeBenchmarkRuns')}
          </Checkbox>
        </div>
      </Modal>}
      {(mode === 'cleanup' || isMaintenance) && <SettingSection
        title={t(isMaintenance ? 'settingsPage.maintenance.logTitle' : 'settingsPage.workspaceCleanup')}
        desc={isMaintenance ? t('settingsPage.maintenance.logDesc') : undefined}
        last={!isMaintenance}
      >
      {!isMaintenance && disk && (
        <Text style={{ fontSize: 12.5, color: 'var(--text-muted)' }}>
          {t('settingsPage.diskFreeSpace', {
            free: formatBytes(disk.free_bytes, byteUnits),
            total: formatBytes(disk.total_bytes, byteUnits),
          })}
        </Text>
      )}
      <div>
        <div className="worker-cleanup-header">
          {!isMaintenance && <div style={{ fontSize: 13, fontWeight: 600 }}>{t('settingsPage.cleanupLog')}</div>}
          {canFilterCleanup && (
            <Segmented
              aria-label={t('settingsPage.cleanupLog')}
              value={cleanupScope}
              onChange={setCleanupScope}
              options={[
                { label: t('settingsPage.cleanupSelectedWorker'), value: 'worker' },
                { label: t('settingsPage.cleanupAllEntries'), value: 'all' },
              ]}
            />
          )}
        </div>
        {cleanupLog.failed && <Alert type="error" showIcon message={t('settingsPage.failedLoadWorkspaceCleanup')} />}
        <Table<WorkspaceCleanupLogEntry>
          key={cleanupScope}
          rowKey={(record) => `${record.cleaned_at}|${record.run_id}`}
          size="small"
          scroll={{ x: isMaintenance ? 760 : 620 }}
          loading={scopedCleanup || isMaintenance ? cleanupLog.loading : loading}
          pagination={{ pageSize: 10 }}
          dataSource={scopedCleanup || isMaintenance ? cleanupLog.entries : status?.log ?? []}
          columns={columns}
          locale={{ emptyText: t('settingsPage.noCleanupEntries') }}
        />
      </div>
      </SettingSection>}
      {isMaintenance && <SettingSection
        title={t('settingsPage.maintenance.manualTitle')}
        desc={t('settingsPage.maintenance.manualDesc')}
        last
      >
        <div>
          <Button danger loading={running} disabled={readOnly} onClick={() => { setPurgeDate(null); setPurgeOpen(true); }}>
            {t('settingsPage.cleanupNow')}
          </Button>
        </div>
      </SettingSection>}
    </>
  );
}
