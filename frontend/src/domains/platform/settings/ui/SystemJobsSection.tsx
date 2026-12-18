import { Alert, Space, Table, Tag, Typography } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { useTranslation } from 'react-i18next';
import type { TFunction } from 'i18next';
import { useSystemJobSchedules } from '../hooks/useSystemJobSchedules';
import { useWorkerSelection } from '../hooks/useWorkerSelection';
import { backgroundJobs, cleanupAndMetricJobs, type SchedulerSchedule, type SystemJobTiming } from '../model/systemJobs';
import { formatJobDuration, formatJobTime, JobTarget, SchedulerHistorySection, SchedulerStateTag } from './SchedulerHistorySection';
import { WorkerTabs } from './WorkerTabs';

type Job = (typeof backgroundJobs)[number] | (typeof cleanupAndMetricJobs)[number];

export function SystemJobsSection({ cleanupAndMetrics = false }: { cleanupAndMetrics?: boolean }): JSX.Element {
  const { t, i18n } = useTranslation();
  const selection = useWorkerSelection(true);
  const { schedules, loading, failed } = useSystemJobSchedules(selection);
  const jobs: readonly Job[] = cleanupAndMetrics ? cleanupAndMetricJobs : backgroundJobs;
  const scheduler = schedules?.scheduler;
  const localTimings = new Map(schedules?.local.map(({ name, timing }) => [name, timing]));
  const workerTimings = new Map(schedules?.worker?.value.map(({ name, timing }) => [name, timing]));
  const workerUnavailable = !loading && selection.workerSelectionRequired && !schedules?.worker;
  const locale = i18n.resolvedLanguage;
  const numbers = new Intl.NumberFormat(locale);
  const localJobs = scheduler ? jobs.filter(({ id }) => localTimings.has(id) || workerTimings.has(id)) : jobs;
  const cleanupIds = new Set<string>([...cleanupAndMetricJobs.map(({ id }) => id), 'scheduler-history-prune']);
  const schedulerJobs = scheduler?.entries.filter((entry) => cleanupIds.has(entry.jobName) === cleanupAndMetrics
    && (!selection.workerSelectionRequired || entry.workerId == null || entry.workerId === selection.selectedWorker?.worker_id)) ?? [];

  const columns: ColumnsType<Job> = [
    {
      title: t('settingsPage.jobs.timer'),
      key: 'name',
      render: (_, { id }) => (
        <>
          <Typography.Text strong>{t(`settingsPage.jobs.entries.${id}.name`)}</Typography.Text>
          <br />
          <Typography.Text type="secondary">{id}</Typography.Text>
        </>
      ),
    },
    {
      title: t('settingsPage.jobs.behavior'),
      key: 'description',
      render: (_, { id }) => t(`settingsPage.jobs.entries.${id}.description`),
    },
    {
      title: t('settingsPage.jobs.frequency'),
      key: 'schedule',
      render: (_, { id }) => {
        const local = localTimings.get(id);
        const worker = workerTimings.get(id);
        const interval = formatTiming(worker ?? local, numbers, t);
        if (worker && local) {
          const apiInterval = formatTiming(local, numbers, t);
          if (apiInterval !== interval) {
            return <>
              {t('settingsPage.jobs.apiInterval', { interval: apiInterval })}
              <br />
              {t('settingsPage.jobs.workerInterval', { interval })}
            </>;
          }
        }
        return interval;
      },
    },
    {
      title: t('settingsPage.jobs.execution'),
      key: 'execution',
      render: (_, { id, location }) => {
        if (!scheduler) return t(`settingsPage.jobs.locations.${location}`);
        if (workerTimings.has(id) || location === 'worker') return t('settingsPage.jobs.workerTimer');
        return t('settingsPage.jobs.controlPlaneTimer');
      },
    },
  ];

  const schedulerColumns: ColumnsType<SchedulerSchedule> = [
    {
      title: t('settingsPage.jobs.timer'),
      key: 'name',
      render: (_, entry) => <>
        <Typography.Text strong>{t(`settingsPage.jobs.schedulerEntries.${entry.jobName}.name`, { defaultValue: t(`settingsPage.jobs.entries.${entry.jobName}.name`, { defaultValue: entry.jobName }) })}</Typography.Text>
        <div><Typography.Text type="secondary" title={t(`settingsPage.jobs.schedulerEntries.${entry.jobName}.description`, { defaultValue: t(`settingsPage.jobs.entries.${entry.jobName}.description`, { defaultValue: entry.jobName }) })}>{entry.jobName}</Typography.Text></div>
      </>,
    },
    {
      title: t('settingsPage.jobs.frequency'),
      key: 'frequency',
      render: (_, entry) => formatTiming(entry.timing, numbers, t),
    },
    {
      title: t('settingsPage.jobs.target'),
      key: 'target',
      render: (_, entry) => <JobTarget target={{ kind: entry.targetKind, workerId: entry.workerId, incarnationId: entry.incarnationId }} />,
    },
    {
      title: t('settingsPage.jobs.jobState'),
      key: 'state',
      render: (_, entry) => <>
        <SchedulerStateTag state={entry.status} />
        {entry.pickedBy && <div><Typography.Text type="secondary" title={entry.pickedBy}>{t('settingsPage.jobs.pickedBy', { instance: entry.pickedBy.slice(0, 15) })}</Typography.Text></div>}
      </>,
    },
    {
      title: t('settingsPage.jobs.nextDue'),
      key: 'next',
      render: (_, entry) => <>
        {formatJobTime(entry.nextExecution, locale)}
        {entry.overdueMillis > 0 && <div><Typography.Text type="warning">{t('settingsPage.jobs.overdue', { seconds: numbers.format(Math.ceil(entry.overdueMillis / 1000)) })}</Typography.Text></div>}
      </>,
    },
    {
      title: t('settingsPage.jobs.lastResult'),
      key: 'last',
      render: (_, entry) => {
        const last = entry.lastExecution;
        if (!last) return '—';
        return <>
          <SchedulerStateTag state={last.state} />
          <div>{formatJobTime(last.finishedAt, locale)}</div>
          <Typography.Text type="secondary">{formatJobDuration(last.startedAt, last.finishedAt, locale, t)} · {last.result?.code}</Typography.Text>
        </>;
      },
    },
    {
      title: t('settingsPage.jobs.deliveryState'),
      key: 'delivery',
      render: (_, entry) => entry.latestDelivery ? <>
        <SchedulerStateTag state={entry.latestDelivery.outcome} />
        {entry.latestDelivery.httpStatus && <Typography.Text>HTTP {entry.latestDelivery.httpStatus}</Typography.Text>}
        <div><Typography.Text type="secondary">{entry.latestDelivery.errorCode || formatJobTime(entry.latestDelivery.sentAt, locale)}</Typography.Text></div>
      </> : '—',
    },
  ];

  return (
    <section>
      {cleanupAndMetrics && <Typography.Title level={3}>{t('settingsPage.jobs.activeSchedules')}</Typography.Title>}
      {selection.workerSelectionRequired && <WorkerTabs selection={selection} showOverview={false} />}
      {failed && <Alert type="error" message={t('settingsPage.jobs.loadFailed')} />}
      {!failed && workerUnavailable && selection.selectedWorker && (
        <Alert type="warning" message={t('settingsPage.jobs.workerUnavailable')} />
      )}
      {!selection.workerSelectionRequired && selection.workerDiscoveryFailed && (
        <Alert type="warning" message={t('settingsPage.serverState.workersFailed')} />
      )}
      {scheduler && (
        <>
          <Space align="center" wrap style={{ marginBottom: 8 }}>
            <Typography.Title level={3} style={{ margin: 0 }}>{t('settingsPage.jobs.schedulerPlanner')}</Typography.Title>
            <Tag color={scheduler.running && scheduler.databaseAvailable ? 'success' : 'error'}>
              {t(scheduler.running && scheduler.databaseAvailable ? 'settingsPage.jobs.schedulerRunning' : 'settingsPage.jobs.schedulerUnavailable')}
            </Tag>
            <Typography.Text type="secondary">{t('settingsPage.jobs.lastStoreAccess', { time: formatJobTime(scheduler.lastSuccessfulReadAt, locale) })}</Typography.Text>
          </Space>
          {!scheduler.databaseAvailable && <Alert type="error" message={t('settingsPage.jobs.schedulerStoreUnavailable')} />}
          <Table rowKey={(entry) => `${entry.jobName}/${entry.instanceId}`} size="small" columns={schedulerColumns}
            dataSource={schedulerJobs} pagination={false} scroll={{ x: 960 }} />
          {localJobs.length > 0 && <Typography.Title level={3}>{t('settingsPage.jobs.localTimers')}</Typography.Title>}
        </>
      )}
      {(!scheduler || localJobs.length > 0) && <Table<Job>
        size="small"
        rowKey="id"
        columns={columns}
        dataSource={localJobs}
        loading={loading}
        pagination={false}
        scroll={{ x: 760 }}
      />}
      {scheduler && !cleanupAndMetrics && <SchedulerHistorySection schedules={scheduler.entries} />}
    </section>
  );
}

function formatTiming(timing: SystemJobTiming | null | undefined, numbers: Intl.NumberFormat, t: TFunction): string {
  if (timing?.cron) {
    const [, minute, hour] = /^0 (\d{1,2}) (\d{1,2}|\*) \* \* \*$/.exec(timing.cron) ?? [];
    let schedule = timing.cron;
    if (minute && hour) {
      const paddedMinute = minute.padStart(2, '0');
      schedule = hour === '*'
        ? t('settingsPage.jobs.hourly', { minute: paddedMinute })
        : t('settingsPage.jobs.daily', { time: `${hour.padStart(2, '0')}:${paddedMinute}` });
    }
    return timing.zone ? `${schedule} (${timing.zone})` : schedule;
  }
  if (timing?.intervalMillis == null) return t('settingsPage.jobs.scheduleUnavailable');
  const interval = numbers.format(timing.intervalMillis / 1000);
  return t(timing.fixedRate ? 'settingsPage.jobs.fixedRate' : 'settingsPage.jobs.fixedDelay', { interval });
}
