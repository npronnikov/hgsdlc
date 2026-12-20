import { useState } from 'react';
import { Alert, Button, Drawer, Select, Space, Table, Tag, Typography } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { useTranslation } from 'react-i18next';
import type { TFunction } from 'i18next';
import { useSchedulerDeliveries, useSchedulerHistory } from '../hooks/useSchedulerHistory';
import { retiredSchedulerJobs, systemJobCatalog } from '../model/systemJobs';
import { jobName, workerName } from './jobDisplay';
import type { SchedulerDeliveryAttempt, SchedulerDeliveryOutcome, SchedulerExecution, SchedulerExecutionState, SchedulerHistoryFilter, SchedulerSchedule, SchedulerScheduleStatus, SchedulerTarget } from '../model/systemJobs';

const pageSize = 25;
const executionStates: SchedulerExecutionState[] = ['PENDING', 'RUNNING', 'SUCCEEDED', 'DEFERRED', 'FAILED'];
const colors: Record<SchedulerExecutionState | SchedulerScheduleStatus | SchedulerDeliveryOutcome, string> = {
  SCHEDULED: 'default', PENDING: 'default', RUNNING: 'processing', ACCEPTED: 'processing',
  SUCCEEDED: 'success', DEFERRED: 'warning', FAILED: 'error', UNKNOWN: 'orange', OFFLINE: 'default',
};

export function SchedulerStateTag({ state }: { state: keyof typeof colors }) {
  const { t } = useTranslation();
  return <Tag color={colors[state]}>{t(`settingsPage.jobs.states.${state}`)}</Tag>;
}

export function formatJobTime(value: string | null | undefined, locale?: string): string {
  return value == null ? '—' : new Date(value).toLocaleString(locale);
}

export function formatJobDuration(start: string | null | undefined, end: string | null | undefined, locale: string | undefined, t: TFunction): string {
  if (!start || !end) return '—';
  const seconds = Math.max(0, new Date(end).getTime() - new Date(start).getTime()) / 1000;
  return t('settingsPage.jobs.durationSeconds', { seconds: new Intl.NumberFormat(locale, { maximumFractionDigits: 2 }).format(seconds) });
}

export function JobTarget({ target }: { target: SchedulerTarget }) {
  const { t } = useTranslation();
  if (target.kind === 'GLOBAL') return <>{t('settingsPage.jobs.controlPlane')}</>;
  return <>
    <Typography.Text>{target.workerId && workerName(target.workerId, t)}</Typography.Text>
    {target.incarnationId && <><br /><Typography.Text type="secondary" title={target.incarnationId}>{target.incarnationId.slice(0, 8)}</Typography.Text></>}
  </>;
}

function HistoryPagination({ offset, entries, hasMore, setOffset }: {
  offset: number; entries: number; hasMore: boolean; setOffset: (offset: number) => void;
}) {
  const { t } = useTranslation();
  return (
    <Space style={{ marginTop: 8 }}>
      <Button size="small" disabled={offset === 0} onClick={() => setOffset(Math.max(0, offset - pageSize))}>
        {t('settingsPage.jobs.previous')}
      </Button>
      <Typography.Text type="secondary">{t('settingsPage.jobs.pageRange', { first: entries === 0 ? 0 : offset + 1, last: offset + entries })}</Typography.Text>
      <Button size="small" disabled={!hasMore} onClick={() => setOffset(offset + pageSize)}>{t('settingsPage.jobs.next')}</Button>
    </Space>
  );
}

export function DeliveryHistory({ invocationId, onClose }: { invocationId: string; onClose: () => void }) {
  const { t, i18n } = useTranslation();
  const [offset, setOffset] = useState(0);
  const { page, loading, failed } = useSchedulerDeliveries(invocationId, offset, pageSize);
  const locale = i18n.resolvedLanguage;
  const columns: ColumnsType<SchedulerDeliveryAttempt> = [
    { title: t('settingsPage.jobs.deliveryAction'), dataIndex: 'action', render: (action: string) => t(`settingsPage.jobs.deliveryActions.${action}`) },
    { title: t('settingsPage.jobs.target'), key: 'target', render: (_, row) => <JobTarget target={row.target} /> },
    { title: t('settingsPage.jobs.deliveryState'), key: 'state', render: (_, row) => <>
      <SchedulerStateTag state={row.outcome} />
      {row.httpStatus != null && <Typography.Text>HTTP {row.httpStatus}</Typography.Text>}
      {row.errorCode && <div><Typography.Text type="secondary">{row.errorCode}</Typography.Text></div>}
    </> },
    { title: t('settingsPage.jobs.sentAt'), dataIndex: 'sentAt', render: (value: string) => formatJobTime(value, locale) },
    { title: t('settingsPage.jobs.responseAt'), dataIndex: 'responseAt', render: (value: string | null) => formatJobTime(value, locale) },
    { title: t('settingsPage.jobs.duration'), key: 'duration', render: (_, row) => formatJobDuration(row.sentAt, row.responseAt, locale, t) },
  ];
  return (
    <Drawer open onClose={onClose} title={t('settingsPage.jobs.deliveryHistory')} width="min(900px, 100vw)">
      <Typography.Paragraph copyable>{invocationId}</Typography.Paragraph>
      {failed && <Alert type="error" message={t('settingsPage.jobs.historyFailed')} />}
      {page?.enabled === false && <Alert type="info" message={t('settingsPage.jobs.historyDisabled')} />}
      <Table rowKey="id" size="small" columns={columns} dataSource={page?.entries ?? []} loading={loading} pagination={false} scroll={{ x: 700 }} />
      <HistoryPagination offset={offset} entries={page?.entries.length ?? 0} hasMore={page?.hasMore ?? false} setOffset={setOffset} />
    </Drawer>
  );
}

export function SchedulerHistorySection({ schedules, workerIds, initialJob, initialWorker, fixedWorker = false }: {
  schedules: SchedulerSchedule[];
  workerIds: string[];
  initialJob?: string;
  initialWorker?: string;
  fixedWorker?: boolean;
}) {
  const { t, i18n } = useTranslation();
  const locale = i18n.resolvedLanguage;
  const localJob = systemJobCatalog.some((job) => job.id === initialJob && job.mechanism === 'local')
    && !schedules.some((entry) => entry.jobName === initialJob);
  const [filter, setFilter] = useState<SchedulerHistoryFilter>({
    offset: 0, limit: pageSize,
    ...(initialJob && !localJob ? { jobName: initialJob } : {}),
    ...(initialWorker ? { workerId: initialWorker } : {}),
  });
  const [invocationId, setInvocationId] = useState<string>();
  const { page, loading, failed } = useSchedulerHistory(filter);
  const jobs = [...new Set([
    ...systemJobCatalog.filter((job) => job.mechanism === 'scheduler').map((job) => job.id),
    ...retiredSchedulerJobs,
    ...schedules.map((row) => row.jobName),
    ...(page?.entries.map((row) => row.task.jobName) ?? []),
    ...(filter.jobName ? [filter.jobName] : []),
  ])].sort();
  const targets = [...new Set([
    ...workerIds,
    ...schedules.flatMap((row) => row.workerId ? [row.workerId] : []),
    ...(page?.entries.flatMap((row) => row.target.workerId ? [row.target.workerId] : []) ?? []),
    ...(filter.workerId ? [filter.workerId] : []),
  ])].sort();
  const update = (patch: Partial<SchedulerHistoryFilter>) => {
    setFilter({ ...filter, ...patch, offset: 0 });
    setInvocationId(undefined);
  };
  const columns: ColumnsType<SchedulerExecution> = [
    { title: t('settingsPage.jobs.timer'), key: 'jobName', render: (_, row) => <>
      <Typography.Text strong>{jobName(row.task.jobName, t)}</Typography.Text>
      <div><Typography.Text type="secondary" title={row.task.invocationId}>{row.task.invocationId.slice(0, 8)}</Typography.Text></div>
    </> },
    { title: t('settingsPage.jobs.target'), key: 'target', render: (_, row) => <JobTarget target={row.target} /> },
    { title: t('settingsPage.jobs.result'), key: 'state', render: (_, row) => <>
      <SchedulerStateTag state={row.state} />
      {row.result && <div><Typography.Text type="secondary">{row.result.code}</Typography.Text></div>}
    </> },
    { title: t('settingsPage.jobs.scheduledFor'), key: 'scheduledFor', render: (_, row) => formatJobTime(row.task.scheduledFor, locale) },
    { title: t('settingsPage.jobs.startedAt'), dataIndex: 'startedAt', render: (value: string | null) => formatJobTime(value, locale) },
    { title: t('settingsPage.jobs.duration'), key: 'duration', render: (_, row) => formatJobDuration(row.startedAt, row.finishedAt, locale, t) },
    { title: t('settingsPage.jobs.processed'), key: 'processed', render: (_, row) => {
      const summary = row.result?.summary;
      if (!summary) return '—';
      return <Typography.Text title={t('settingsPage.jobs.counters', summary)}>{summary.processed}</Typography.Text>;
    } },
    { title: t('settingsPage.jobs.deliveryHistory'), key: 'deliveries', render: (_, row) => <Button size="small" onClick={() => setInvocationId(row.task.invocationId)}>{t('settingsPage.jobs.viewAttempts')}</Button> },
  ];
  return (
    <section aria-label={t('settingsPage.jobs.history')} style={{ marginTop: 20 }}>
      {localJob && <Alert type="info" message={t('settingsPage.jobs.noLocalHistory')} />}
      <div className="system-jobs-filters">
        <Select allowClear aria-label={t('settingsPage.jobs.timer')} placeholder={t('settingsPage.jobs.allJobs')} value={filter.jobName}
          options={jobs.map((job) => ({ value: job, label: jobName(job, t) }))} onChange={(jobName) => update({ jobName })} />
        {!fixedWorker && <Select allowClear aria-label={t('settingsPage.jobs.target')} placeholder={t('settingsPage.jobs.allTargets')} value={filter.workerId}
          options={targets.map((workerId) => ({ value: workerId, label: workerName(workerId, t) }))} onChange={(workerId) => update({ workerId })} />}
        <Select allowClear aria-label={t('settingsPage.jobs.result')} placeholder={t('settingsPage.jobs.allStates')} value={filter.state}
          options={executionStates.map((state) => ({ value: state, label: t(`settingsPage.jobs.states.${state}`) }))} onChange={(state) => update({ state })} />
      </div>
      {failed && <Alert type="error" message={t('settingsPage.jobs.historyFailed')} />}
      {page?.enabled === false && <Alert type="info" message={t('settingsPage.jobs.historyDisabled')} />}
      <Table rowKey={(row) => row.task.invocationId} size="small" columns={columns} dataSource={page?.entries ?? []} loading={loading} pagination={false} scroll={{ x: 960 }} />
      <HistoryPagination offset={filter.offset} entries={page?.entries.length ?? 0} hasMore={page?.hasMore ?? false} setOffset={(offset) => setFilter({ ...filter, offset })} />
      {invocationId && <DeliveryHistory key={invocationId} invocationId={invocationId} onClose={() => setInvocationId(undefined)} />}
    </section>
  );
}
